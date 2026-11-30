package io.github.reyanna.simo.ui

import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.util.Base64

/** Only self-contained PNG/JPEG bytes become image elements. OLE and Windows drawing commands never execute. */
internal object RtfPictures {
    data class Result(val next: Int, val html: String?, val unsupported: Boolean)
    private const val maxBytes = 4 * 1024 * 1024
    fun read(input: String, from: Int, render: Boolean = true): Result {
        var index = from; var depth = 0; var format: String? = null; var half: Int? = null; var valid = true
        var widthTwips: Int? = null; var heightTwips: Int? = null
        val bytes = ByteArrayOutputStream()
        fun append(value: Int) { if (bytes.size() < maxBytes) bytes.write(value) else valid = false }
        while (index < input.length) {
            when (val c = input[index++]) {
                '{' -> { depth++; require(depth <= 256) { "RTF 嵌套层次过多。" } }
                '}' -> if (depth == 0) { index--; break } else depth--
                '\\' -> {
                    if (index >= input.length) break
                    if (!input[index].isLetter()) { index++; continue }
                    val start = index; while (index < input.length && input[index].isLetter()) index++
                    val word = input.substring(start, index); val numberStart = index
                    if (index < input.length && input[index] == '-') index++
                    while (index < input.length && input[index].isDigit()) index++
                    val number = input.substring(numberStart, index).toIntOrNull()
                    if (index < input.length && input[index] == ' ') index++
                    if (word == "bin") {
                        require(number != null && number >= 0 && number <= input.length - index) { "RTF 二进制内容无效。" }
                        if (depth == 0) { if (half != null) valid = false; repeat(number) { append(input[index + it].code and 0xff) } }
                        index += number
                    } else if (depth == 0) when (word) {
                        "pngblip" -> format = "png"
                        "jpegblip" -> format = "jpeg"
                        "picwgoal" -> widthTwips = number
                        "pichgoal" -> heightTwips = number
                    }
                }
                else -> if (depth == 0 && !c.isWhitespace()) {
                    val nibble = c.digitToIntOrNull(16)
                    if (nibble == null) valid = false
                    else if (half == null) half = nibble
                    else { append(half!! * 16 + nibble); half = null }
                }
            }
        }
        require(index < input.length && depth == 0) { "RTF 图片分组不完整。" }
        if (!render) return Result(index, null, false)
        if (format == null) return Result(index, null, true)
        val data = bytes.toByteArray()
        val signature = if (format == "png") data.size >= 8 && data.take(8) == listOf(137, 80, 78, 71, 13, 10, 26, 10).map(Int::toByte)
            else data.size >= 4 && data[0] == 0xff.toByte() && data[1] == 0xd8.toByte() && data[2] == 0xff.toByte()
        if (!valid || half != null || !signature) return Result(index, null, false)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192 || bounds.outWidth.toLong() * bounds.outHeight > 32_000_000L || bounds.outMimeType != "image/$format") return Result(index, null, false)
        val probe = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = (maxOf(bounds.outWidth, bounds.outHeight) / 1024).coerceAtLeast(1) })
            ?: return Result(index, null, false)
        probe.recycle()
        val width = widthTwips?.takeIf { it > 0 }?.let { (it / 15).coerceIn(1, 8192) } ?: bounds.outWidth
        val height = heightTwips?.takeIf { it > 0 }?.let { (it / 15).coerceIn(1, 8192) } ?: bounds.outHeight
        return Result(index, "<img alt=\"\" width=\"$width\" height=\"$height\" style=\"object-fit:contain;max-width:100%;height:auto\" src=\"data:image/$format;base64,${Base64.getEncoder().encodeToString(data)}\">", false)
    }
}
