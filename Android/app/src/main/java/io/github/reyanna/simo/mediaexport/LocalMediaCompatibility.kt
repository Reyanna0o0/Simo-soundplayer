package io.github.reyanna.simo.mediaexport

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.Keep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.coroutineContext

@Keep
internal object MediaNative {
    val available = runCatching {
        System.loadLibrary("avutil"); System.loadLibrary("swresample"); System.loadLibrary("avcodec")
        System.loadLibrary("avformat"); System.loadLibrary("simo_media")
    }.isSuccess
    external fun open(path: String, startMs: Long, endMs: Long): Long
    external fun info(handle: Long): IntArray
    external fun duration(handle: Long): Long
    external fun read(handle: Long, cancellation: NativeCancellation): ByteArray?
    external fun close(handle: Long)
    external fun createResampler(inputRate: Int, inputChannels: Int, inputEncoding: Int, outputRate: Int, outputChannels: Int, outputEncoding: Int): Long
    external fun resample(handle: Long, bytes: ByteArray?): ByteArray
    external fun closeResampler(handle: Long)
    external fun remuxAvi(input: String, output: String, cancellation: NativeCancellation)
}

@Keep
internal class NativeCancellation(private val job: Job?) {
    @Keep fun isCancelled(): Boolean = job?.isActive == false
}

enum class CompatibilityStage { READING_SOURCE, CONVERTING_AUDIO, REMUXING_VIDEO, READY }
data class CompatibilityProgress(val stage: CompatibilityStage, val completedBytes: Long = 0, val totalBytes: Long? = null)

/** Local-only compatibility preparation. The returned URI never replaces a track's database identity.
 * Content hashes are recomputed before reuse, including for unchanged names/length/mtime.
 * All incomplete writes use private part files, and cancellation deletes those files.
 */
class LocalMediaCompatibility(context: Context) {
    private val app = context.applicationContext
    private val cache get() = File(app.cacheDir, "LocalMediaCompatibility-v1").apply { mkdirs() }

    suspend fun resolvePlayable(uri: Uri, progress: (CompatibilityProgress) -> Unit = {}): Uri = withContext(Dispatchers.IO) {
        if (uri.scheme != null && uri.scheme !in setOf("file", "content")) return@withContext uri
        val extension = displayName(uri).substringAfterLast('.', "").lowercase()
        val mime = if (uri.scheme == "content") app.contentResolver.getType(uri) else null
        val avi = extension == "avi" || mime in setOf("video/x-msvideo", "video/avi")
        val audio = extension in setOf("caf", "aiff", "aif", "aifc") || mime in setOf("audio/x-caf", "audio/x-aiff", "audio/aiff")
        if (!avi && !audio) return@withContext uri
        requireNative()
        conversionLock.withLock {
            val input = materialize(uri, progress)
            val output = File(cache, input.digest + if (avi) "-avi-v1.mov" else "-pcm16-play-v1.wav")
            if (output.isFile && output.length() > 0) {
                progress(CompatibilityProgress(CompatibilityStage.READY, output.length(), output.length()))
                return@withLock Uri.fromFile(output)
            }
            val part = File(cache, ".${output.name}.part-${UUID.randomUUID()}")
            try {
                if (avi) {
                    progress(CompatibilityProgress(CompatibilityStage.REMUXING_VIDEO))
                    MediaNative.remuxAvi(input.file.path, part.path, NativeCancellation(coroutineContext[Job]))
                } else {
                    progress(CompatibilityProgress(CompatibilityStage.CONVERTING_AUDIO))
                    var writer: WavWriter? = null
                    try {
                        decodeNative(input.file, 0, null) { format, bytes, _ ->
                            val pcm16 = PcmConversion.toPcm16(java.nio.ByteBuffer.wrap(bytes), format.encoding)
                            if (writer == null) writer = WavWriter(part, format.copy(encoding = PcmEncoding.SIGNED_16))
                            writer!!.write(pcm16)
                        }
                        val actual = writer ?: throw AudioExportException("文件中没有可播放音频。")
                        actual.finish()
                    } finally { writer?.close() }
                }
                coroutineContext.ensureActive()
                if (!part.isFile || part.length() == 0L || !part.renameTo(output)) throw AudioExportException("无法保存兼容播放文件。")
                progress(CompatibilityProgress(CompatibilityStage.READY, output.length(), output.length()))
                Uri.fromFile(output)
            } finally { if (part.exists()) part.delete() }
        }
    }

    internal suspend fun nativeInput(uri: Uri): File = withContext(Dispatchers.IO) {
        require(uri.scheme == null || uri.scheme in setOf("file", "content")) { "兼容解码需要完整本地文件。" }
        if (uri.scheme != "content") {
            val file = File(uri.path ?: uri.toString()); require(file.isFile) { "找不到本地音频文件。" }; file
        } else conversionLock.withLock { (materialize(uri) {}).file }
    }

    private data class Materialized(val file: File, val digest: String)
    private suspend fun materialize(uri: Uri, progress: (CompatibilityProgress) -> Unit): Materialized {
        val digest = MessageDigest.getInstance("SHA-256")
        val local = if (uri.scheme != "content") File(uri.path ?: uri.toString()) else null
        if (local != null && !local.isFile) throw AudioExportException("找不到本地媒体文件。")
        val temporary = if (local == null) File(cache, ".source.part-${UUID.randomUUID()}") else null
        var bytes = 0L
        val total = local?.length()
        progress(CompatibilityProgress(CompatibilityStage.READING_SOURCE, 0, total))
        try {
            val input = local?.inputStream() ?: app.contentResolver.openInputStream(uri) ?: throw AudioExportException("无法读取本地媒体文件。")
            input.use { source ->
                val target = temporary?.let(::FileOutputStream)
                try {
                    val buffer = ByteArray(256 * 1024)
                    var last = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = source.read(buffer); if (count < 0) break
                        if (temporary != null && cache.usableSpace < 32 * 1024 * 1024) throw AudioExportException("设备空间不足，无法准备兼容播放。")
                        digest.update(buffer, 0, count); target?.write(buffer, 0, count); bytes += count
                        if (bytes - last >= 1024 * 1024) { progress(CompatibilityProgress(CompatibilityStage.READING_SOURCE, bytes, total)); last = bytes }
                    }
                    target?.fd?.sync()
                } finally { target?.close() }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (local != null) return Materialized(local, hash)
            val retained = File(cache, "$hash.source")
            if (retained.isFile && retained.length() == bytes) temporary!!.delete()
            else if (!temporary!!.renameTo(retained)) throw AudioExportException("无法保存本地兼容副本。")
            return Materialized(retained, hash)
        } finally { if (temporary?.exists() == true) temporary.delete() }
    }

    private fun displayName(uri: Uri): String {
        if (uri.scheme != "content") return uri.lastPathSegment.orEmpty()
        return app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment.orEmpty()
    }
    companion object { private val conversionLock = Mutex() }
}

internal fun requireNative() { if (!MediaNative.available) throw AudioExportException("当前安装包未包含此设备架构的媒体兼容库。") }

internal suspend fun decodeNative(file: File, startMs: Long, endMs: Long?, consume: (PcmFormat, ByteArray, Long) -> Unit) {
    requireNative()
    val handle = MediaNative.open(file.path, startMs, endMs ?: -1)
    if (handle == 0L) throw AudioExportException("无法打开本地音频解码器。")
    try {
        val info = MediaNative.info(handle)
        val format = PcmFormat(info[0], info[1], PcmEncoding.entries[info[2]])
        val cancellation = NativeCancellation(coroutineContext[Job])
        var frames = 0L
        while (true) {
            coroutineContext.ensureActive()
            val bytes = try { MediaNative.read(handle, cancellation) } catch (error: Exception) { coroutineContext.ensureActive(); throw error } ?: break
            if (bytes.isEmpty()) continue
            consume(format, bytes, startMs * 1000 + frames * 1_000_000 / format.sampleRate)
            frames += bytes.size / format.frameBytes
        }
        if (endMs != null && kotlin.math.abs(frames - kotlin.math.round((endMs - startMs) * format.sampleRate / 1000.0).toLong()) > 2)
            throw AudioExportException("没有读完整个片段，请检查结束时间和原音频。")
    } finally { MediaNative.close(handle) }
}
