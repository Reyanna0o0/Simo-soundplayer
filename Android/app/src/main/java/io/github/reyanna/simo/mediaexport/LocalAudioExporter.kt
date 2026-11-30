@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package io.github.reyanna.simo.mediaexport

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import io.github.reyanna.simo.core.CueEditor
import io.github.reyanna.simo.data.ClipSubtitleSnapshot
import io.github.reyanna.simo.data.SubtitleCue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil

enum class ExportFormat(val extension: String, val mimeType: String) { WAV("wav", "audio/wav"), MP3("mp3", "audio/mpeg"), CAF("caf", "audio/x-caf") }
data class AudioSegment(val uri: Uri, val startMs: Long = 0, val endMs: Long? = null, val subtitles: List<SubtitleCue>? = null)
data class ExportProgress(val segmentIndex: Int, val segmentCount: Int, val completedMs: Long, val totalMs: Long?)
data class AudioExportResult(val file: File, val format: ExportFormat, val sampleRate: Int, val channelCount: Int,
    val durationMs: Long, val byteCount: Long, val subtitleSnapshot: ClipSubtitleSnapshot?)
data class WaveformResult(val peaks: List<Float>, val durationMs: Long, val sampleRate: Int, val channelCount: Int)
class AudioExportException(message: String, cause: Throwable? = null) : java.io.IOException(message, cause)

/** Local-only, cancellable streaming decode. No database mutation and no whole-file PCM allocation.
 * Progress callbacks run on the worker context. The caller commits its playlist entry only after success.
 * Outputs use a private sibling .part file and become visible only after a successful finish.
 */
class LocalAudioExporter(context: Context) {
    private val app = context.applicationContext

    suspend fun exportClip(uri: Uri, startMs: Long, endMs: Long, outputFile: File,
                           format: ExportFormat = ExportFormat.WAV,
                           progress: (ExportProgress) -> Unit = {},
                           subtitles: List<SubtitleCue>? = null): AudioExportResult =
        mergeClips(listOf(AudioSegment(uri, startMs, endMs, subtitles)), outputFile, format, progress)

    suspend fun mergeClips(segments: List<AudioSegment>, outputFile: File,
                           format: ExportFormat = ExportFormat.WAV,
                           progress: (ExportProgress) -> Unit = {}): AudioExportResult = withContext(Dispatchers.IO) {
        require(segments.isNotEmpty() && segments.size <= 1000) { "请选择需要导出的片段。" }
        segments.forEach(::validateSegment)
        if (format == ExportFormat.MP3 && !LameNative.available) throw AudioExportException("当前安装包未包含此设备架构的 MP3 编码器。")
        require(outputFile.extension.equals(format.extension, true)) { "文件扩展名必须与实际编码一致。" }
        if (outputFile.exists()) throw AudioExportException("目标文件已经存在，请使用另一个文件名。")
        val parent = outputFile.absoluteFile.parentFile ?: throw AudioExportException("目标文件夹无效。")
        if (!parent.exists() && !parent.mkdirs()) throw AudioExportException("无法创建导出文件夹。")
        val temporary = File(parent, ".${outputFile.name}.part-${UUID.randomUUID()}")
        var writer: ExportWriter? = null
        val snapshots = mutableListOf<Pair<Long, List<SubtitleCue>>>()
        var completedMs = 0L
        val requestedTotal = if (segments.all { it.endMs != null }) segments.sumOf { it.endMs!! - it.startMs } else null
        try {
            if (format == ExportFormat.CAF && segments.size == 1 && segments[0].startMs == 0L && segments[0].endMs == null && MediaNative.available)
                copyOriginalCaf(segments[0], outputFile, temporary, progress)?.let { return@withContext it }
            // iOS merger uses the maximum source rate/channel count and Float32 PCM.
            val mergedFormat = if (segments.size > 1 && MediaNative.available) {
                val formats = segments.map { probeNative(LocalMediaCompatibility(app).nativeInput(it.uri)).first }
                PcmFormat(formats.maxOf { it.sampleRate }, formats.maxOf { it.channelCount }, PcmEncoding.FLOAT_32)
            } else null
            segments.forEachIndexed { index, segment ->
                coroutineContext.ensureActive()
                var normalization: PcmNormalization? = null
                var sourceFormat: PcmFormat? = null
                val beforeFrames = writer?.frames ?: 0L
                var lastProgressAt = 0L
                try { decode(segment) { formatOfChunk, pcm, presentationUs ->
                    val targetFormat = mergedFormat ?: formatOfChunk
                    if (writer == null) writer = when (format) {
                        ExportFormat.WAV -> WaveOutput(WavWriter(temporary, targetFormat))
                        ExportFormat.MP3 -> Mp3Output(LameMp3Writer(temporary, targetFormat.copy(encoding = if (MediaNative.available) PcmEncoding.FLOAT_32 else PcmEncoding.SIGNED_16)))
                        ExportFormat.CAF -> CafOutput(CafWriter(temporary, if (targetFormat.encoding == PcmEncoding.UNSIGNED_8) targetFormat.copy(encoding = PcmEncoding.SIGNED_16) else targetFormat))
                    }
                    if (sourceFormat != null && sourceFormat != formatOfChunk) throw AudioExportException("片段中途改变音频格式，无法安全拼接。")
                    sourceFormat = formatOfChunk
                    if (normalization == null) normalization = PcmNormalization(formatOfChunk, writer!!.format) { writer!!.write(it) }
                    normalization!!.write(pcm)
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastProgressAt >= 100) {
                        progress(ExportProgress(index, segments.size, completedMs + ((presentationUs / 1000) - segment.startMs).coerceAtLeast(0), requestedTotal))
                        lastProgressAt = now
                    }
                }
                normalization?.finish()
                } finally { normalization?.close() }
                val current = writer ?: throw AudioExportException("该片段没有可解码音频。")
                val frames = current.frames - beforeFrames
                if (frames <= 0) throw AudioExportException("所选时间范围没有音频。")
                val durationMs = Math.round(current.frames * 1000.0 / current.format.sampleRate) - Math.round(beforeFrames * 1000.0 / current.format.sampleRate)
                segment.subtitles?.let { cues ->
                    val desiredEnd = segment.endMs ?: (segment.startMs + durationMs)
                    val cropped = CueEditor.clip(cues, segment.startMs, desiredEnd).mapNotNull { cue ->
                        val end = minOf(cue.endMs, durationMs)
                        if (end <= cue.startMs) null else cue.copy(endMs = end)
                    }
                    snapshots += durationMs to cropped
                } ?: run { snapshots += durationMs to emptyList() }
                completedMs += durationMs
                progress(ExportProgress(index + 1, segments.size, completedMs, requestedTotal))
            }
            coroutineContext.ensureActive()
            val finalWriter = writer ?: throw AudioExportException("没有可导出的音频。")
            finalWriter.finish(); finalWriter.close(); writer = null
            val snapshot = if (segments.any { it.subtitles != null }) ClipSubtitleSnapshot(CueEditor.concatenate(snapshots), durationMs = completedMs) else null
            val finalBytes = temporary.length()
            coroutineContext.ensureActive()
            if (outputFile.exists() || !temporary.renameTo(outputFile)) throw AudioExportException("导出完成但无法保存目标文件。")
            AudioExportResult(outputFile, format, finalWriter.outputSampleRate, finalWriter.format.channelCount,
                Math.round(finalWriter.frames * 1000.0 / finalWriter.format.sampleRate), finalBytes, snapshot)
        } finally {
            runCatching { writer?.close() }
            if (temporary.exists()) temporary.delete()
        }
    }

    /** Saved CAF's original bytes, metadata and precision remain unchanged during a CAF share. */
    private suspend fun copyOriginalCaf(segment: AudioSegment, destination: File, temporary: File,
                                        progress: (ExportProgress) -> Unit): AudioExportResult? {
        val source = LocalMediaCompatibility(app).nativeInput(segment.uri)
        val magic = ByteArray(4).also { bytes -> source.inputStream().use { it.read(bytes) } }
        if (!magic.contentEquals("caff".toByteArray(Charsets.US_ASCII))) return null
        val (format, duration) = probeNative(source)
        if (duration <= 0) return null
        var copied = 0L
        source.inputStream().use { input -> java.io.FileOutputStream(temporary).use { output ->
            val bytes = ByteArray(256 * 1024)
            while (true) { coroutineContext.ensureActive(); val count = input.read(bytes); if (count < 0) break
                output.write(bytes, 0, count); copied += count
                progress(ExportProgress(0, 1, (duration * (copied.toDouble() / source.length())).toLong(), duration))
            }
            output.fd.sync()
        } }
        val snapshot = segment.subtitles?.let { ClipSubtitleSnapshot(it, durationMs = duration) }
        progress(ExportProgress(1, 1, duration, duration))
        coroutineContext.ensureActive()
        if (destination.exists() || !temporary.renameTo(destination)) throw AudioExportException("无法保存原样 CAF 文件。")
        return AudioExportResult(destination, ExportFormat.CAF, format.sampleRate, format.channelCount, duration, copied, snapshot)
    }

    private fun probeNative(file: File): Pair<PcmFormat, Long> {
        val handle = MediaNative.open(file.path, 0, -1)
        try { val info = MediaNative.info(handle); return PcmFormat(info[0], info[1], PcmEncoding.entries[info[2]]) to MediaNative.duration(handle) }
        finally { MediaNative.close(handle) }
    }

    suspend fun waveform(uri: Uri, bins: Int = 1000, progress: (Long) -> Unit = {}): WaveformResult = withContext(Dispatchers.IO) {
        val segment = AudioSegment(uri); validateSegment(segment)
        val accumulator = WaveformAccumulator(bins)
        var format: PcmFormat? = null
        var lastProgressAt = 0L
        decode(segment) { current, bytes, presentationUs ->
            if (format != null && format != current) throw AudioExportException("音频格式中途发生变化。")
            format = current; accumulator.add(PcmConversion.toPcm16(ByteBuffer.wrap(bytes), current.encoding), current.channelCount)
            val now = SystemClock.elapsedRealtime()
            if (now - lastProgressAt >= 100) { progress(presentationUs / 1000); lastProgressAt = now }
        }
        val actual = format ?: throw AudioExportException("没有可解码的音频。")
        WaveformResult(accumulator.finish(), accumulator.frames * 1000 / actual.sampleRate, actual.sampleRate, actual.channelCount)
    }

    private fun validateSegment(segment: AudioSegment) {
        require(segment.startMs >= 0 && (segment.endMs == null || segment.endMs > segment.startMs)) { "片段时间范围无效。" }
        require(segment.uri.scheme == null || segment.uri.scheme in setOf("content", "file")) { "需要完整的本地音频文件才能摘选或导出。" }
        require(segment.startMs <= Long.MAX_VALUE / 1000 && (segment.endMs == null || segment.endMs <= Long.MAX_VALUE / 1000))
    }

    private suspend fun decode(segment: AudioSegment, consume: (PcmFormat, ByteArray, Long) -> Unit) {
        if (MediaNative.available) {
            val file = LocalMediaCompatibility(app).nativeInput(segment.uri)
            decodeNative(file, segment.startMs, segment.endMs, consume)
            return
        }
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(app, segment.uri, null)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: throw AudioExportException("文件中没有音频轨道。")
            val inputFormat = extractor.getTrackFormat(trackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: throw AudioExportException("无法读取音频格式。")
            extractor.selectTrack(trackIndex)
            val startUs = segment.startMs * 1000; val endUs = segment.endMs?.times(1000)
            if (startUs > 0) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            if (mime == "audio/raw") {
                decodeRaw(extractor, inputFormat, startUs, endUs, consume); return
            }
            val decoder = MediaCodec.createDecoderByType(mime); codec = decoder
            // Request PCM16, but inspect output format because a codec may choose float PCM.
            inputFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            decoder.configure(inputFormat, null, null, 0); decoder.start()
            var outputFormat = inputFormat; var inputEnded = false; var outputEnded = false
            var lastMovement = SystemClock.elapsedRealtime()
            val info = MediaCodec.BufferInfo()
            while (!outputEnded) {
                coroutineContext.ensureActive()
                if (!inputEnded) {
                    val inputIndex = decoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val input = decoder.getInputBuffer(inputIndex) ?: throw AudioExportException("解码器输入缓冲区不可用。")
                        input.clear()
                        val sampleTime = extractor.sampleTime
                        val size = if (sampleTime < 0 || (endUs != null && sampleTime > endUs + 2_000_000)) -1 else extractor.readSampleData(input, 0)
                        if (size < 0) { decoder.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputEnded = true }
                        else { decoder.queueInputBuffer(inputIndex, 0, size, sampleTime, 0); extractor.advance() }
                        lastMovement = SystemClock.elapsedRealtime()
                    }
                }
                when (val outputIndex = decoder.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { outputFormat = decoder.outputFormat; lastMovement = SystemClock.elapsedRealtime() }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (outputIndex >= 0) {
                        try {
                            val output = decoder.getOutputBuffer(outputIndex)
                            if (output != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                emitTrimmed(output, info.offset, info.size, info.presentationTimeUs, outputFormat, startUs, endUs, consume)
                                if (endUs != null && info.presentationTimeUs >= endUs) outputEnded = true
                            }
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputEnded = true
                        } finally { decoder.releaseOutputBuffer(outputIndex, false) }
                        lastMovement = SystemClock.elapsedRealtime()
                    }
                }
                if (SystemClock.elapsedRealtime() - lastMovement > 30_000) throw AudioExportException("音频解码长时间没有进展。")
            }
        } finally {
            codec?.let { runCatching { it.stop() }; it.release() }
            extractor.release()
        }
    }

    private suspend fun decodeRaw(extractor: MediaExtractor, format: MediaFormat, startUs: Long, endUs: Long?, consume: (PcmFormat, ByteArray, Long) -> Unit) {
        val maximum = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 256 * 1024
        val buffer = ByteBuffer.allocateDirect(maxOf(256 * 1024, maximum).coerceAtMost(4 * 1024 * 1024))
        while (true) {
            coroutineContext.ensureActive()
            val time = extractor.sampleTime
            if (time < 0 || (endUs != null && time >= endUs)) break
            if (extractor.sampleSize > buffer.capacity()) throw AudioExportException("原始音频块过大，无法安全读取。")
            buffer.clear(); val size = extractor.readSampleData(buffer, 0); if (size < 0) break
            emitTrimmed(buffer, 0, size, time, format, startUs, endUs, consume)
            extractor.advance()
        }
    }

    private fun emitTrimmed(buffer: ByteBuffer, offset: Int, size: Int, timeUs: Long, format: MediaFormat,
                            startUs: Long, endUs: Long?, consume: (PcmFormat, ByteArray, Long) -> Unit) {
        val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE); val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val output = PcmFormat(sampleRate, channels)
        val encoding = when (if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT) {
            AudioFormat.ENCODING_PCM_8BIT -> PcmEncoding.UNSIGNED_8
            AudioFormat.ENCODING_PCM_16BIT -> PcmEncoding.SIGNED_16
            AudioFormat.ENCODING_PCM_FLOAT -> PcmEncoding.FLOAT_32
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> PcmEncoding.SIGNED_24
            AudioFormat.ENCODING_PCM_32BIT -> PcmEncoding.SIGNED_32
            else -> throw AudioExportException("解码器返回了尚未支持的 PCM 格式。")
        }
        val frameBytes = channels * encoding.bytesPerSample
        if (size % frameBytes != 0) throw AudioExportException("解码音频块没有完整声道采样帧。")
        val frameCount = size / frameBytes
        val first = if (startUs <= timeUs) 0 else ceil((startUs - timeUs).toDouble() * sampleRate / 1_000_000).toLong().coerceIn(0, frameCount.toLong()).toInt()
        val last = if (endUs == null) frameCount else ceil((endUs - timeUs).toDouble() * sampleRate / 1_000_000).toLong().coerceIn(0, frameCount.toLong()).toInt()
        if (last <= first) return
        val selected = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        selected.position(offset + first * frameBytes); selected.limit(offset + last * frameBytes)
        consume(output, PcmConversion.toPcm16(selected.slice().order(ByteOrder.LITTLE_ENDIAN), encoding), timeUs + first.toLong() * 1_000_000 / sampleRate)
    }
}

private interface ExportWriter : java.io.Closeable {
    val format: PcmFormat
    val outputSampleRate: Int
    val frames: Long
    fun write(bytes: ByteArray)
    fun finish()
}

private class WaveOutput(private val writer: WavWriter) : ExportWriter {
    override val format get() = writer.format
    override val outputSampleRate get() = writer.format.sampleRate
    override val frames get() = writer.frames
    override fun write(bytes: ByteArray) = writer.write(bytes)
    override fun finish() = writer.finish()
    override fun close() = writer.close()
}

private class Mp3Output(private val writer: LameMp3Writer) : ExportWriter {
    override val format get() = writer.inputFormat
    override val outputSampleRate get() = writer.outputSampleRate
    override val frames get() = writer.frames
    override fun write(bytes: ByteArray) = writer.write(bytes)
    override fun finish() = writer.finish()
    override fun close() = writer.close()
}

private class CafOutput(private val writer: CafWriter) : ExportWriter {
    override val format get() = writer.format
    override val outputSampleRate get() = writer.format.sampleRate
    override val frames get() = writer.frames
    override fun write(bytes: ByteArray) = writer.write(bytes)
    override fun finish() = writer.finish()
    override fun close() = writer.close()
}

/** Uses Media3 Sonic's tested PCM16 resampler; never changes pitch or playback speed. */
private class PcmNormalization(private val source: PcmFormat, private val target: PcmFormat, private val consume: (ByteArray) -> Unit) : java.io.Closeable {
    private var native = if (source != target && MediaNative.available) MediaNative.createResampler(source.sampleRate, source.channelCount, source.encoding.ordinal,
        target.sampleRate, target.channelCount, target.encoding.ordinal) else 0L
    private val sonic: SonicAudioProcessor? = if (native == 0L && source.sampleRate != target.sampleRate) SonicAudioProcessor().also {
        it.setSpeed(1f); it.setPitch(1f); it.setOutputSampleRateHz(target.sampleRate)
        it.configure(AudioProcessor.AudioFormat(source.sampleRate, target.channelCount, C.ENCODING_PCM_16BIT)); it.flush()
    } else null
    fun write(bytes: ByteArray) {
        if (source == target) { consume(bytes); return }
        if (native != 0L) { MediaNative.resample(native, bytes).takeIf { it.isNotEmpty() }?.let(consume); return }
        check(source.encoding == PcmEncoding.SIGNED_16 && target.encoding == PcmEncoding.SIGNED_16) { "高精度 PCM 转换需要本地媒体兼容库。" }
        val converted = PcmConversion.channels(bytes, source.channelCount, target.channelCount)
        val processor = sonic
        if (processor == null) consume(converted)
        else {
            val input = ByteBuffer.allocateDirect(converted.size).order(ByteOrder.nativeOrder()).put(converted); input.flip()
            processor.queueInput(input); drain(processor)
        }
    }
    fun finish() {
        if (native != 0L) while (true) { val bytes = MediaNative.resample(native, null); if (bytes.isEmpty()) break; consume(bytes) }
        sonic?.let { it.queueEndOfStream(); drain(it); check(it.isEnded) { "音频重采样未完整结束。" }; it.reset() }
    }
    override fun close() { if (native != 0L) { MediaNative.closeResampler(native); native = 0 }; sonic?.reset() }
    private fun drain(processor: SonicAudioProcessor) {
        while (true) { val out = processor.output; if (!out.hasRemaining()) return; consume(ByteArray(out.remaining()).also(out::get)) }
    }
}
