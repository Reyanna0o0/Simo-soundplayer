package io.github.reyanna.simo.ui

import java.nio.charset.Charset

/** A bounded, non-executing RTF reader. Pictures are limited to PNG/JPEG; objects stay inert. */
internal object RtfDocument {
    data class Result(val html: String, val warnings: List<String>)
    const val specialContentWarning = "此 RTF 含有 Office 对象或 Windows 图元，App 内无法完整显示。可用本机兼容应用查看完整原文件。"
    const val unreadablePictureWarning = "此 RTF 的部分插图损坏或过大，App 内无法显示。可用本机兼容应用查看完整原文件。"
    private data class Style(var ignored: Boolean = false, var bold: Boolean = false, var italic: Boolean = false,
        var underline: Boolean = false, var uc: Int = 1, var charset: String = "windows-1252")
    fun html(bytes: ByteArray): String = read(bytes).html
    fun read(bytes: ByteArray): Result {
        require(bytes.size <= AttachmentDocuments.maxEntryBytes) { "RTF 文件超过 8 MB。" }
        val input = bytes.toString(Charsets.ISO_8859_1)
        require(input.trimStart().startsWith("{\\rtf")) { "无法读取 RTF 文件。" }
        val out = StringBuilder(); val text = StringBuilder(); val stack = ArrayDeque<Style>()
        var style = Style(); var index = 0; var fallback = 0; val warnings = linkedSetOf<String>()
        fun flush() {
            if (text.isEmpty()) return
            if (!style.ignored) {
                val safe = text.toString().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                val css = buildString { if (style.bold) append("font-weight:bold;"); if (style.italic) append("font-style:italic;"); if (style.underline) append("text-decoration:underline;") }
                if (css.isEmpty()) out.append(safe) else out.append("<span style=\"").append(css).append("\">").append(safe).append("</span>")
            }
            text.clear()
            require(out.length <= 32 * 1024 * 1024) { "RTF 内容过大。" }
        }
        fun emit(value: String) { if (fallback > 0) fallback-- else if (!style.ignored) text.append(value) }
        while (index < input.length) {
            val c = input[index++]
            when (c) {
                '{' -> { flush(); require(stack.size < 256) { "RTF 嵌套层次过多。" }; stack.addLast(style.copy()) }
                '}' -> { flush(); require(stack.isNotEmpty()) { "RTF 文件不完整。" }; style = stack.removeLast() }
                '\r', '\n' -> Unit
                '\\' -> {
                    if (index >= input.length) break
                    val next = input[index++]
                    when {
                        next == '\\' || next == '{' || next == '}' -> emit(next.toString())
                        next == '*' -> { flush(); style.ignored = true }
                        next == '~' -> emit("\u00a0")
                        next == '_' -> emit("‑")
                        next == '-' -> Unit
                        next == '\'' -> {
                            val hex = java.io.ByteArrayOutputStream()
                            while (true) {
                                require(index + 2 <= input.length) { "RTF 转义不完整。" }
                                hex.write(input.substring(index, index + 2).toIntOrNull(16) ?: error("RTF 转义无效。")); index += 2
                                if (index + 2 <= input.length && input.substring(index, index + 2) == "\\'") index += 2 else break
                            }
                            val decoded = hex.toByteArray().toString(Charset.forName(style.charset))
                            decoded.forEach { emit(it.toString()) }
                        }
                        next.isLetter() -> {
                            val start = index - 1; while (index < input.length && input[index].isLetter()) index++
                            val word = input.substring(start, index)
                            val numberStart = index; if (index < input.length && input[index] == '-') index++
                            while (index < input.length && input[index].isDigit()) index++
                            val number = input.substring(numberStart, index).toIntOrNull()
                            if (index < input.length && input[index] == ' ') index++
                            when (word) {
                                "fonttbl", "colortbl", "stylesheet", "info", "header", "footer", "listtable", "listoverridetable", "filetbl", "datastore", "themedata", "xmlnstbl", "fldinst" -> { flush(); style.ignored = true }
                                "object" -> { flush(); warnings += specialContentWarning; style.ignored = true }
                                "shppict", "nonshppict" -> { flush(); style.ignored = stack.lastOrNull()?.ignored ?: true }
                                "pict" -> {
                                    flush()
                                    val picture = RtfPictures.read(input, index, render = !style.ignored)
                                    if (!style.ignored) {
                                        if (picture.html != null) out.append(picture.html)
                                        else warnings += if (picture.unsupported) specialContentWarning else unreadablePictureWarning
                                    }
                                    index = picture.next; style.ignored = true
                                }
                                "b" -> { flush(); style.bold = number != 0 }
                                "i" -> { flush(); style.italic = number != 0 }
                                "ul" -> { flush(); style.underline = number != 0 }
                                "ulnone" -> { flush(); style.underline = false }
                                "plain" -> { flush(); style.bold = false; style.italic = false; style.underline = false }
                                "ansicpg" -> { flush(); val requested = when(number) { 65001 -> "UTF-8"; 932 -> "Shift_JIS"; 936 -> "GBK"; 950 -> "Big5"; else -> "windows-${number ?: 1252}" }; if (Charset.isSupported(requested)) style.charset = requested }
                                "uc" -> style.uc = (number ?: 1).coerceIn(0, 16)
                                "u" -> { if (!style.ignored && number != null) text.append((number and 0xffff).toChar()); fallback = style.uc }
                                "par", "line" -> { flush(); if (!style.ignored) out.append("<br>") }
                                "tab" -> emit("\u2003")
                                "emdash" -> emit("—")
                                "endash" -> emit("–")
                                "lquote" -> emit("‘")
                                "rquote" -> emit("’")
                                "ldblquote" -> emit("“")
                                "rdblquote" -> emit("”")
                                "bullet" -> emit("•")
                                "bin" -> { require(number != null && number >= 0 && number <= input.length - index) { "RTF 二进制内容无效。" }; index += number }
                            }
                        }
                    }
                }
                else -> emit(if (c.code > 127) byteArrayOf(c.code.toByte()).toString(Charset.forName(style.charset)) else c.toString())
            }
        }
        flush(); require(stack.isEmpty()) { "RTF 文件不完整。" }
        return Result("<div>$out</div>", warnings.toList())
    }
}
