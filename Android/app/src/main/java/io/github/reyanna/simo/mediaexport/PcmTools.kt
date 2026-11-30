package io.github.reyanna.simo.mediaexport

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

data class PcmFormat(val sampleRate: Int, val channelCount: Int, val encoding: PcmEncoding = PcmEncoding.SIGNED_16) {
    init { require(sampleRate in 1..384000 && channelCount in 1..32) }
    val frameBytes get() = channelCount * encoding.bytesPerSample
}
enum class PcmEncoding(val bytesPerSample: Int) { UNSIGNED_8(1), SIGNED_16(2), SIGNED_24(3), SIGNED_32(4), FLOAT_32(4), FLOAT_64(8) }

/** Pure byte conversion. Input and output are interleaved, little-endian PCM. */
object PcmConversion {
    fun toPcm16(input: ByteBuffer, encoding: PcmEncoding): ByteArray {
        val source = input.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        require(source.remaining() % encoding.bytesPerSample == 0)
        val output = ByteBuffer.allocate(source.remaining() / encoding.bytesPerSample * 2).order(ByteOrder.LITTLE_ENDIAN)
        while (source.hasRemaining()) {
            val sample = when (encoding) {
                PcmEncoding.UNSIGNED_8 -> ((source.get().toInt() and 255) - 128) shl 8
                PcmEncoding.SIGNED_16 -> source.short.toInt()
                PcmEncoding.SIGNED_24 -> { val a = source.get().toInt() and 255; val b = source.get().toInt() and 255; val c = source.get().toInt()
                    ((c shl 16) or (b shl 8) or a) shr 8 }
                PcmEncoding.SIGNED_32 -> source.int shr 16
                PcmEncoding.FLOAT_32 -> { val value = source.float; if (!value.isFinite()) 0 else (value.coerceIn(-1f, 1f) * 32768f).roundToInt().coerceIn(-32768, 32767) }
                PcmEncoding.FLOAT_64 -> { val value = source.double; if (!value.isFinite()) 0 else (value.coerceIn(-1.0, 1.0) * 32768.0).roundToInt().coerceIn(-32768, 32767) }
            }
            output.putShort(sample.toShort())
        }
        return output.array()
    }
    /** Preserve channels when equal; conventional mono/stereo conversion when necessary. */
    fun channels(pcm: ByteArray, inputChannels: Int, outputChannels: Int): ByteArray {
        require(inputChannels > 0 && outputChannels > 0 && pcm.size % (inputChannels * 2) == 0)
        if (inputChannels == outputChannels) return pcm
        require(inputChannels in 1..2 && outputChannels in 1..2) { "不同声道布局的多声道片段暂不能拼接，请先统一声道。" }
        val source = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        val output = ByteBuffer.allocate(pcm.size / inputChannels * outputChannels).order(ByteOrder.LITTLE_ENDIAN)
        while (source.hasRemaining()) {
            val left = source.short
            if (inputChannels == 1) { output.putShort(left); output.putShort(left) }
            else { val right = source.short; output.putShort(((left.toInt() + right.toInt()) / 2).toShort()) }
        }
        return output.array()
    }
}

/** Bounded-memory peak envelope. Bucket resolution doubles rather than storing the whole file. */
class WaveformAccumulator(private val targetBins: Int) {
    init { require(targetBins in 1..16384) }
    private val peaks = ArrayList<Float>(targetBins * 2)
    private var framesPerBucket = 256L
    private var framesInBucket = 0L
    private var currentPeak = 0f
    var frames: Long = 0; private set
    fun add(pcm16: ByteArray, channels: Int) {
        require(channels > 0 && pcm16.size % (channels * 2) == 0)
        val buffer = ByteBuffer.wrap(pcm16).order(ByteOrder.LITTLE_ENDIAN)
        while (buffer.hasRemaining()) {
            var peak = 0f
            repeat(channels) { peak = maxOf(peak, abs(buffer.short.toInt()) / 32768f) }
            currentPeak = maxOf(currentPeak, peak); frames++; framesInBucket++
            if (framesInBucket == framesPerBucket) { peaks += currentPeak; currentPeak = 0f; framesInBucket = 0; compact() }
        }
    }
    private fun compact() {
        if (peaks.size < targetBins * 2) return
        for (index in 0 until targetBins) peaks[index] = maxOf(peaks[index * 2], peaks[index * 2 + 1])
        while (peaks.size > targetBins) peaks.removeAt(peaks.lastIndex)
        framesPerBucket *= 2
    }
    fun finish(): List<Float> {
        if (frames == 0L) return emptyList()
        val all = peaks.toMutableList(); if (framesInBucket > 0) all += currentPeak
        if (all.size <= targetBins) return all
        return List(targetBins) { bin ->
            val start = bin * all.size / targetBins; val end = maxOf(start + 1, (bin + 1) * all.size / targetBins)
            (start until minOf(end, all.size)).maxOf { all[it] }
        }
    }
}

/** RIFF PCM/IEEE float WAV preserving decoded precision. Rejects 4 GiB overflow. */
class WavWriter(file: File, val format: PcmFormat) : Closeable {
    private val output = RandomAccessFile(file, "rw")
    var dataBytes: Long = 0; private set
    private var finished = false
    init { output.setLength(0); output.write(ByteArray(44)) }
    val frames get() = dataBytes / format.frameBytes
    fun write(pcm16: ByteArray) {
        check(!finished); require(pcm16.size % format.frameBytes == 0)
        require(dataBytes + pcm16.size <= 0xffffffffL - 36) { "WAV 文件超过标准 RIFF 的 4 GiB 限制。" }
        output.write(pcm16); dataBytes += pcm16.size
    }
    fun finish() {
        if (finished) return
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII)); header.putInt((36 + dataBytes).toInt()); header.put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16); header.putShort(if (format.encoding in setOf(PcmEncoding.FLOAT_32, PcmEncoding.FLOAT_64)) 3 else 1)
        header.putShort(format.channelCount.toShort()); header.putInt(format.sampleRate)
        header.putInt(format.sampleRate * format.frameBytes); header.putShort(format.frameBytes.toShort()); header.putShort((format.encoding.bytesPerSample * 8).toShort())
        header.put("data".toByteArray(Charsets.US_ASCII)); header.putInt(dataBytes.toInt())
        output.seek(0); output.write(header.array()); output.fd.sync(); finished = true
    }
    override fun close() { try { finish() } finally { output.close() } }
}

/** Core Audio Format, interleaved little-endian PCM, with a 64-bit data chunk length. */
class CafWriter(file: File, val format: PcmFormat) : Closeable {
    private val output = RandomAccessFile(file, "rw")
    var dataBytes: Long = 0; private set
    private var finished = false
    val frames get() = dataBytes / format.frameBytes
    init {
        require(format.encoding != PcmEncoding.UNSIGNED_8) { "CAF 输出需要有符号 PCM 或浮点采样。" }
        val header = ByteBuffer.allocate(68).order(ByteOrder.BIG_ENDIAN)
        header.put("caff".toByteArray(Charsets.US_ASCII)); header.putShort(1); header.putShort(0)
        header.put("desc".toByteArray(Charsets.US_ASCII)); header.putLong(32); header.putDouble(format.sampleRate.toDouble())
        header.put("lpcm".toByteArray(Charsets.US_ASCII))
        // CAF lpcm flags: float=1, little endian=2 (unlike AudioStreamBasicDescription flags).
        header.putInt(2 or if (format.encoding in setOf(PcmEncoding.FLOAT_32, PcmEncoding.FLOAT_64)) 1 else 0)
        header.putInt(format.frameBytes); header.putInt(1); header.putInt(format.channelCount); header.putInt(format.encoding.bytesPerSample * 8)
        header.put("data".toByteArray(Charsets.US_ASCII)); header.putLong(-1); header.putInt(0)
        output.setLength(0); output.write(header.array())
    }
    fun write(pcm: ByteArray) { check(!finished); require(pcm.size % format.frameBytes == 0); output.write(pcm); dataBytes += pcm.size }
    fun finish() { if (!finished) { output.seek(56); output.writeLong(dataBytes + 4); output.fd.sync(); finished = true } }
    override fun close() { try { finish() } finally { output.close() } }
}
