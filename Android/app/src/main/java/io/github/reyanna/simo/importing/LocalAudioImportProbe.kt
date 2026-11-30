package io.github.reyanna.simo.importing

import io.github.reyanna.simo.mediaexport.MediaNative
import io.github.reyanna.simo.mediaexport.NativeCancellation
import io.github.reyanna.simo.mediaexport.PcmEncoding
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads real audio frames before a copied file enters the library. No whole-file decoding or new cache. */
internal object LocalAudioImportProbe {
    suspend fun durationMs(file: File): Long {
        currentCoroutineContext().ensureActive()
        require(file.isFile && file.length() > 0) { "「${file.name}」不是当前可以读取的音频文件。" }
        pcmWaveDuration(file)?.let { return it }
        require(MediaNative.available) { "当前安装包无法解码「${file.name}」，请检查设备架构与音频格式。" }
        val handle = MediaNative.open(file.absolutePath, 0, -1)
        require(handle != 0L) { "无法读取音频：${file.name}" }
        try {
            val info = MediaNative.info(handle)
            require(info.size >= 3 && info[0] > 0 && info[1] > 0 && info[2] in PcmEncoding.entries.indices) { "音频格式无效：${file.name}" }
            val frameBytes = info[1] * PcmEncoding.entries[info[2]].bytesPerSample
            val duration = MediaNative.duration(handle)
            require(duration > 0 && frameBytes > 0) { "音频时长无效：${file.name}" }
            val cancellation = NativeCancellation(currentCoroutineContext()[Job])
            var decoded = false
            while (!decoded) {
                currentCoroutineContext().ensureActive()
                val bytes = MediaNative.read(handle, cancellation) ?: break
                if (bytes.isNotEmpty()) { require(bytes.size >= frameBytes && bytes.size % frameBytes == 0) { "音频没有完整采样帧：${file.name}" }; decoded = true }
            }
            require(decoded) { "音频无法解码：${file.name}" }
            currentCoroutineContext().ensureActive()
            return duration
        } finally { MediaNative.close(handle) }
    }

    /** PCM is already decoded audio. Validate RIFF bounds and read complete sample frames, not just its extension. */
    internal fun pcmWaveDuration(file: File): Long? = RandomAccessFile(file, "r").use { input ->
        if (input.length() < 12) return@use null
        val header = ByteArray(12).also(input::readFully)
        if (String(header, 0, 4, Charsets.US_ASCII) != "RIFF" || String(header, 8, 4, Charsets.US_ASCII) != "WAVE") return@use null
        fun unsigned(bytes: ByteArray, at: Int) = ByteBuffer.wrap(bytes, at, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
        val limit = unsigned(header, 4) + 8
        require(limit in 12..input.length()) { "WAV 文件不完整：${file.name}" }
        var frameBytes = 0; var sampleRate = 0L; var dataStart = -1L; var dataSize = 0L; var count = 0
        while (input.filePointer + 8 <= limit) {
            require(++count <= 100_000) { "WAV 文件块过多。" }
            val chunk = ByteArray(8).also(input::readFully); val size = unsigned(chunk, 4); val start = input.filePointer
            require(size <= limit - start) { "WAV 文件不完整：${file.name}" }
            when (String(chunk, 0, 4, Charsets.US_ASCII)) {
                "fmt " -> {
                    require(size >= 16) { "WAV 格式块无效。" }
                    val format = ByteArray(16).also(input::readFully); val values = ByteBuffer.wrap(format).order(ByteOrder.LITTLE_ENDIAN)
                    val code = values.short.toInt() and 0xffff; val channels = values.short.toInt() and 0xffff
                    sampleRate = values.int.toLong() and 0xffffffffL
                    val byteRate = values.int.toLong() and 0xffffffffL; frameBytes = values.short.toInt() and 0xffff; val bits = values.short.toInt() and 0xffff
                    if (code !in setOf(1, 3)) return@use null
                    require(channels in 1..64 && sampleRate in 1..768_000 && (if (code == 1) bits in setOf(8, 16, 24, 32) else bits in setOf(32, 64)) &&
                        frameBytes == channels * (bits / 8) && byteRate == sampleRate * frameBytes) { "WAV 采样格式无效。" }
                }
                "data" -> if (dataStart < 0) { dataStart = start; dataSize = size }
            }
            val next = start + size + size % 2
            if (next > limit) break
            input.seek(next)
        }
        require(frameBytes > 0 && sampleRate > 0 && dataStart >= 0 && dataSize >= frameBytes && dataSize % frameBytes == 0L) { "WAV 没有完整采样帧：${file.name}" }
        input.seek(dataStart); input.readFully(ByteArray(minOf(dataSize, frameBytes * 1024L).toInt()))
        ((dataSize / frameBytes) * 1000 / sampleRate).coerceAtLeast(1)
    }
}
