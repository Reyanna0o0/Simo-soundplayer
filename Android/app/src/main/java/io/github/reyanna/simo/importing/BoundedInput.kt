package io.github.reyanna.simo.importing

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Does not rely on Java 9 InputStream.readNBytes, which is unavailable on Android 10. */
fun InputStream.readBounded(limit: Int): ByteArray {
    require(limit in 0 until Int.MAX_VALUE)
    val output = ByteArrayOutputStream(minOf(limit, 64 * 1024))
    val buffer = ByteArray(16 * 1024)
    while (output.size() <= limit) {
        val count = read(buffer, 0, minOf(buffer.size, limit + 1 - output.size()))
        if (count < 0) return output.toByteArray()
        if (count == 0) { val one = read(); if (one < 0) return output.toByteArray(); output.write(one); continue }
        output.write(buffer, 0, count)
    }
    require(output.size() <= limit) { "文件内容超过大小上限。" }
    return output.toByteArray()
}
