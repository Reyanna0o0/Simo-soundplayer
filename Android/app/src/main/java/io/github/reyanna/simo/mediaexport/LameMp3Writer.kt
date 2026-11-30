package io.github.reyanna.simo.mediaexport

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

internal object LameNative {
    val available: Boolean = runCatching { System.loadLibrary("simo_lame") }.isSuccess
    external fun create(sampleRate: Int, channels: Int): Long
    external fun encode(handle: Long, pcm16: ByteArray): ByteArray
    external fun encodeFloat(handle: Long, pcmFloat32: ByteArray): ByteArray
    external fun flush(handle: Long): ByteArray
    external fun tag(handle: Long): ByteArray
    external fun outputSampleRate(handle: Long): Int
    external fun close(handle: Long)
}

/** Same LAME 4.0 VBR quality settings and final seek/delay/padding tag as iOS build 38. */
internal class LameMp3Writer(file: File, val inputFormat: PcmFormat) : Closeable {
    private var handle: Long = 0
    private var finished = false
    private val output: RandomAccessFile
    var frames: Long = 0; private set
    val outputSampleRate: Int
    init {
        if (!LameNative.available) throw AudioExportException("当前安装包未包含此设备架构的 MP3 编码器。")
        require(inputFormat.channelCount in 1..2) { "MP3 导出只支持单声道或立体声。" }
        require(inputFormat.encoding in setOf(PcmEncoding.SIGNED_16, PcmEncoding.FLOAT_32))
        handle = LameNative.create(inputFormat.sampleRate, inputFormat.channelCount)
        if (handle == 0L) throw AudioExportException("无法初始化 MP3 编码器。")
        try { output = RandomAccessFile(file, "rw"); output.setLength(0); outputSampleRate = LameNative.outputSampleRate(handle) }
        catch (error: Throwable) { LameNative.close(handle); handle = 0; throw error }
    }
    fun write(pcm16: ByteArray) {
        check(handle != 0L && !finished); require(pcm16.size % inputFormat.frameBytes == 0)
        if (pcm16.isEmpty()) return
        output.write(if (inputFormat.encoding == PcmEncoding.FLOAT_32) LameNative.encodeFloat(handle, pcm16) else LameNative.encode(handle, pcm16))
        frames += pcm16.size / inputFormat.frameBytes
    }
    fun finish() {
        if (finished) return
        check(handle != 0L)
        output.write(LameNative.flush(handle))
        val tag = LameNative.tag(handle)
        output.seek(0); output.write(tag); output.fd.sync(); finished = true
    }
    override fun close() {
        try { if (!finished && handle != 0L) finish() }
        finally { try { output.close() } finally { if (handle != 0L) { LameNative.close(handle); handle = 0 } } }
    }
}
