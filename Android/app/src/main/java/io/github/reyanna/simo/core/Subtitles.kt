package io.github.reyanna.simo.core

import io.github.reyanna.simo.data.CueStatus
import io.github.reyanna.simo.data.SubtitleCue
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

enum class SubtitleFormat(val extension: String) { SRT("srt"), VTT("vtt"), LRC("lrc"), ASS("ass"), SSA("ssa"), SMI("smi"), TEXT("txt");
    val exportable get() = this != SMI
    companion object { fun fromExtension(extension: String): SubtitleFormat = when (extension.lowercase().removePrefix(".")) {
        "srt" -> SRT; "vtt", "webvtt" -> VTT; "lrc" -> LRC; "ass" -> ASS; "ssa" -> SSA; "smi", "sami" -> SMI; else -> TEXT
    } }
}
data class SubtitleParseResult(val cues: List<SubtitleCue>, val format: SubtitleFormat,
    val warnings: List<String> = emptyList(), val metadata: Map<String, String> = emptyMap())

object SubtitleTime {
    /** Accepts hh:mm:ss.f, mm:ss.f and seconds.f; decimal precision scales to ms. */
    fun parseMilliseconds(raw: String): Long? {
        val value = raw.trim().replace(',', '.')
        if (value.isEmpty() || value.startsWith('-')) return null
        val parts = value.split(':'); if (parts.size !in 1..3) return null
        if (parts.any { !it.matches(Regex("\\d+(?:\\.\\d+)?")) } || parts.dropLast(1).any { '.' in it }) return null
        return try {
            val secondsParts = parts.last().split('.')
            val wholeSeconds = secondsParts[0].toLong()
            if (parts.size > 1 && wholeSeconds >= 60) return null
            val minutes = if (parts.size >= 2) parts[parts.lastIndex - 1].toLong() else 0
            if (parts.size == 3 && minutes >= 60) return null
            val hours = if (parts.size == 3) parts[0].toLong() else 0
            val fractional = secondsParts.getOrNull(1)?.padEnd(3, '0')?.take(3)?.toLong() ?: 0
            Math.addExact(Math.multiplyExact(Math.addExact(Math.addExact(Math.multiplyExact(hours, 3600), Math.multiplyExact(minutes, 60)), wholeSeconds), 1000), fractional)
        } catch (_: ArithmeticException) { null } catch (_: NumberFormatException) { null }
    }
    fun srt(ms: Long): String { val time = ms.coerceAtLeast(0); return String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", time / 3_600_000, time / 60_000 % 60, time / 1000 % 60, time % 1000) }
    fun vtt(ms: Long) = srt(ms).replace(',', '.')
    fun lrc(ms: Long): String { val time = ms.coerceAtLeast(0); return String.format(Locale.ROOT, "%02d:%02d.%03d", time / 60_000, time / 1000 % 60, time % 1000) }
    fun ass(ms: Long): String { val time = ms.coerceAtLeast(0); return String.format(Locale.ROOT, "%d:%02d:%02d.%02d", time / 3_600_000, time / 60_000 % 60, time / 1000 % 60, time % 1000 / 10) }
}

object SubtitleTextDecoder {
    fun decode(bytes: ByteArray, forcedCharset: String? = null): String? {
        if (bytes.isEmpty()) return null
        fun strict(name: String, offset: Int = 0) = runCatching { Charset.forName(name).newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString() }.getOrNull()
        if (forcedCharset != null) return strict(forcedCharset)
        val prefix = bytes.take(3).map { it.toInt() and 255 }
        if (prefix == listOf(239, 187, 191)) return strict("UTF-8", 3)
        if (prefix.take(2) == listOf(255, 254)) return strict("UTF-16LE", 2)
        if (prefix.take(2) == listOf(254, 255)) return strict("UTF-16BE", 2)
        strict("UTF-8")?.let { return it }
        for (name in listOf("Shift_JIS", "GB18030", "EUC-JP", "UTF-16LE", "UTF-16BE")) {
            strict(name)?.takeIf(::reasonable)?.let { return it }
        }
        return String(bytes, Charsets.ISO_8859_1)
    }
    private fun reasonable(text: String): Boolean {
        val sample = text.take(4000); if (sample.isEmpty()) return false
        return sample.count { it == '\uFFFD' || (it.code < 32 && it !in "\n\r\t") }.toDouble() / sample.length < 0.02
    }
}

internal object SubtitleText {
    fun normalized(raw: String) = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
    fun clean(raw: String): String = normalized(raw).replace(Regex("(?i)<br\\s*/?>"), "\n").split('\n').map { line ->
        entities(stripBraces(line).replace(Regex("<[^>]*>"), "")).trim()
    }.filter { it.isNotEmpty() }.joinToString("\n")
    private fun stripBraces(raw: String): String = buildString {
        var depth = 0
        raw.forEach { when (it) { '{' -> depth++; '}' -> { if (depth > 0) depth-- }; else -> { if (depth == 0) append(it) } } }
    }
    fun entities(raw: String): String {
        var value = raw
        for ((from, to) in listOf("&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&apos;" to "'", "&#39;" to "'", "&nbsp;" to "\u00A0", "&lrm;" to "", "&rlm;" to "")) value = value.replace(from, to)
        return Regex("&#(x[0-9a-fA-F]+|X[0-9a-fA-F]+|\\d+);").replace(value) { match ->
            val body = match.groupValues[1]
            val code = if (body.startsWith('x', true)) body.drop(1).toIntOrNull(16) else body.toIntOrNull()
            if (code != null && Character.isValidCodePoint(code) && code !in 0xD800..0xDFFF) String(Character.toChars(code)) else match.value
        }
    }
}

object SubtitleParser {
    fun parse(bytes: ByteArray, extension: String): SubtitleParseResult = parse(SubtitleTextDecoder.decode(bytes).orEmpty(), extension)
    fun parse(text: String, extension: String): SubtitleParseResult = parse(text, SubtitleFormat.fromExtension(extension))
    fun parse(text: String, format: SubtitleFormat): SubtitleParseResult = when (format) {
        SubtitleFormat.SRT, SubtitleFormat.VTT -> timedBlocks(text, format)
        SubtitleFormat.LRC -> lrc(text)
        SubtitleFormat.ASS, SubtitleFormat.SSA -> ass(text, format)
        SubtitleFormat.SMI -> sami(text)
        SubtitleFormat.TEXT -> SubtitleParseResult(SubtitleText.normalized(text).lines().map { it.trim() }.filter { it.isNotEmpty() }
            .mapIndexed { index, line -> SubtitleCue(index = index, text = line, status = CueStatus.UNTIMED) }, format)
    }
    private fun timedBlocks(text: String, format: SubtitleFormat): SubtitleParseResult {
        val lines = SubtitleText.normalized(text).lines(); val cues = mutableListOf<SubtitleCue>(); val warnings = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (format == SubtitleFormat.VTT && (line.startsWith("NOTE") || line == "STYLE" || line == "REGION")) {
                i++; while (i < lines.size && lines[i].isNotBlank()) i++; continue
            }
            if (!line.contains("-->")) { i++; continue }
            val halves = line.split("-->", limit = 2)
            val start = SubtitleTime.parseMilliseconds(halves[0].trim())
            val end = SubtitleTime.parseMilliseconds(halves[1].trim().substringBefore(' ').substringBefore('\t'))
            val number = i + 1; i++
            val body = mutableListOf<String>()
            while (i < lines.size && lines[i].isNotBlank() && !lines[i].contains("-->")) { body += lines[i]; i++ }
            if (start == null || end == null) { warnings += "第 $number 行时间无法解析，已跳过。"; continue }
            val raw = body.joinToString("\n")
            val cleaned = SubtitleText.clean(raw); if (cleaned.isEmpty()) continue
            val adjusted = if (end <= start) { warnings += "第 $number 行时间区间非法，已修正为一秒。"; safePlus(start, 1000) } else end
            val speaker = Regex("<v(?:\\.[^ >]+)?\\s+([^>]+)>", RegexOption.IGNORE_CASE).find(raw)?.groupValues?.get(1)?.trim()
            cues += SubtitleCue(cues.size, start, adjusted, cleaned, speaker = speaker)
        }
        return SubtitleParseResult(cues, format, warnings)
    }
    private fun lrc(text: String): SubtitleParseResult {
        val entries = mutableListOf<Pair<Long, String>>(); val metadata = mutableMapOf<String, String>(); var offset = 0L
        for (raw in SubtitleText.normalized(text).lines()) {
            val line = raw.trim(); if (!line.startsWith('[')) continue
            val meta = Regex("^\\[([A-Za-z]+):(.*?)]").find(line)
            if (meta != null) {
                val key = meta.groupValues[1].lowercase(); val value = meta.groupValues[2].trim()
                if (key == "offset") offset = value.toLongOrNull() ?: offset else metadata[key] = value
                if (meta.range.last == line.lastIndex) continue
            }
            var cursor = 0; val stamps = mutableListOf<Long>()
            while (cursor < line.length && line[cursor] == '[') {
                val end = line.indexOf(']', cursor + 1); if (end < 0) break
                val rawStamp = line.substring(cursor + 1, end)
                if (!rawStamp.contains(':')) break
                val stamp = SubtitleTime.parseMilliseconds(rawStamp) ?: break
                stamps += stamp; cursor = end + 1
            }
            val body = SubtitleText.entities(line.substring(cursor).replace(Regex("<[^>]*>"), "")).trim()
            stamps.forEach { entries += safePlus(it, offset).coerceAtLeast(0) to body }
        }
        val sorted = entries.withIndex().sortedWith(compareBy<IndexedValue<Pair<Long, String>>> { it.value.first }.thenBy { it.index }).map { it.value }
        val cues = sorted.mapIndexed { index, (start, body) -> SubtitleCue(index, start,
            maxOf(safePlus(start, 100), sorted.getOrNull(index + 1)?.first ?: safePlus(start, 3000)), body) }
        return SubtitleParseResult(cues, SubtitleFormat.LRC, if (cues.isEmpty()) listOf("没有解析到带时间的歌词行。") else emptyList(), metadata)
    }
    private fun ass(text: String, format: SubtitleFormat): SubtitleParseResult {
        var section = ""; var fields = listOf("layer", "start", "end", "style", "name", "marginl", "marginr", "marginv", "effect", "text")
        val cues = mutableListOf<SubtitleCue>(); val warnings = mutableListOf<String>(); val metadata = mutableMapOf<String, String>()
        for ((number, raw) in SubtitleText.normalized(text).lines().withIndex()) {
            val line = raw.trim()
            if (line.startsWith('[') && line.endsWith(']')) { section = line.lowercase(); continue }
            if (section == "[script info]" && ':' in line) { metadata[line.substringBefore(':').trim()] = line.substringAfter(':').trim(); continue }
            if (section != "[events]") continue
            if (line.startsWith("Format:", true)) { fields = line.substringAfter(':').split(',').map { it.trim().lowercase() }; continue }
            if (!line.startsWith("Dialogue:", true)) continue
            val values = line.substringAfter(':').split(',', limit = maxOf(1, fields.size))
            fun field(name: String) = values.getOrNull(fields.indexOf(name))?.trim().orEmpty()
            val start = SubtitleTime.parseMilliseconds(field("start")); val end = SubtitleTime.parseMilliseconds(field("end"))
            if (start == null || end == null) { warnings += "第 ${number + 1} 行 Dialogue 时间无法解析。"; continue }
            val body = SubtitleText.clean(field("text").replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " "))
            if (body.isEmpty()) continue
            val speaker = field("name").ifEmpty { field("style") }.takeUnless { it.isBlank() || it.equals("default", true) }
            if (end <= start) warnings += "第 ${number + 1} 行区间非法，已修正为一秒。"
            cues += SubtitleCue(cues.size, start, if (end > start) end else safePlus(start, 1000), body, speaker = speaker)
        }
        return SubtitleParseResult(cues, format, warnings, metadata)
    }
    private fun sami(text: String): SubtitleParseResult {
        val normalized = SubtitleText.normalized(text)
        val markers = Regex("<sync\\s+start\\s*=\\s*[\"']?(\\d+)[\"']?\\s*>", RegexOption.IGNORE_CASE).findAll(normalized).toList()
        val cues = mutableListOf<SubtitleCue>()
        for ((index, marker) in markers.withIndex()) {
            val start = marker.groupValues[1].toLongOrNull() ?: continue
            val next = markers.getOrNull(index + 1)
            val body = SubtitleText.clean(normalized.substring(marker.range.last + 1, next?.range?.first ?: normalized.length)
                .replace(Regex("(?i)</p>"), "\n")).replace('\u00A0', ' ').trim()
            if (body.isEmpty()) continue
            val end = next?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > start } ?: safePlus(start, 2000)
            cues += SubtitleCue(cues.size, start, end, body)
        }
        return SubtitleParseResult(cues, SubtitleFormat.SMI, if (markers.isEmpty()) listOf("没有找到 SYNC 标记。") else emptyList())
    }
    private fun safePlus(a: Long, b: Long) = try { Math.addExact(a, b) } catch (_: ArithmeticException) { if (b > 0) Long.MAX_VALUE else Long.MIN_VALUE }
}

object SubtitleExporter {
    fun export(cues: List<SubtitleCue>, format: SubtitleFormat, includeTranslation: Boolean = true): String {
        require(format.exportable) { "SMI 为只读格式。" }
        fun body(c: SubtitleCue) = if (includeTranslation) c.displayText else c.text
        val timed = cues.filter { it.hasTiming }
        return when (format) {
            SubtitleFormat.SRT -> timed.mapIndexed { i, c -> "${i + 1}\n${SubtitleTime.srt(c.startMs)} --> ${SubtitleTime.srt(c.endMs)}\n${escapeHtml(body(c))}\n" }.joinToString("\n")
            SubtitleFormat.VTT -> "WEBVTT\n\n" + timed.joinToString("\n\n") { "${SubtitleTime.vtt(it.startMs)} --> ${SubtitleTime.vtt(it.endMs)}\n${escapeHtml(body(it))}" } + "\n"
            SubtitleFormat.LRC -> timed.joinToString("\n") { "[${SubtitleTime.lrc(it.startMs)}]${body(it).replace('\n', ' ')}" } + "\n"
            SubtitleFormat.ASS, SubtitleFormat.SSA -> "[Script Info]\nScriptType: v4.00+\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n" + timed.joinToString("\n") {
                "Dialogue: 0,${SubtitleTime.ass(it.startMs)},${SubtitleTime.ass(it.endMs)},Default,${it.speaker.orEmpty().replace(',', ' ')},0,0,0,,${body(it).replace("{", "｛").replace("}", "｝").replace("\n", "\\N")}" } + "\n"
            SubtitleFormat.TEXT -> cues.joinToString("\n\n", postfix = "\n") { body(it) }
            SubtitleFormat.SMI -> error("SMI export is unsupported")
        }
    }
    private fun escapeHtml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}

object CueEditor {
    const val minimumDurationMs = 100L
    fun automaticEndMs(startMs: Long, nextStartMs: Long?, durationMs: Long?): Long? {
        if (startMs < 0 || startMs == Long.MAX_VALUE) return null
        var end = startMs + minOf(5000L, Long.MAX_VALUE - startMs)
        if (nextStartMs != null && nextStartMs > startMs) end = minOf(end, nextStartMs)
        if (durationMs != null && durationMs > 0) end = minOf(end, durationMs)
        return end.takeIf { it > startMs }
    }
    fun settingEditableRange(cues: List<SubtitleCue>, index: Int, startMs: Long, endMs: Long?, durationMs: Long?): List<SubtitleCue>? {
        if (index !in cues.indices || startMs < 0) return null
        val next = cues.withIndex().filter { it.index != index && it.value.hasTiming && it.value.startMs > startMs }.minOfOrNull { it.value.startMs }
        val end = endMs ?: automaticEndMs(startMs, next, durationMs) ?: return null
        if (end <= startMs || (durationMs != null && durationMs > 0 && end > durationMs)) return null
        return cues.mapIndexed { i, c -> if (i == index) c.copy(startMs = startMs, endMs = end, status = if (endMs == null) CueStatus.PROVISIONAL else CueStatus.OK) else c }
    }
    fun resolvingAutomaticEnds(cues: List<SubtitleCue>, durationMs: Long?): List<SubtitleCue> {
        val starts = cues.filter { it.hasTiming }.map { it.startMs }.distinct().sorted()
        return cues.map { c -> if (c.status != CueStatus.PROVISIONAL) c else {
            val end = automaticEndMs(c.startMs, starts.firstOrNull { it > c.startMs }, durationMs)
            if (end == null) c.copy(endMs = 0, status = CueStatus.UNTIMED) else c.copy(endMs = end)
        } }
    }
    fun shift(cues: List<SubtitleCue>, deltaMs: Long, indices: Set<Int>? = null): List<SubtitleCue> = cues.mapIndexed { i, c ->
        if (!c.hasTiming || indices?.contains(i) == false) c else {
            val start = saturatedAdd(c.startMs, deltaMs).coerceIn(0, Long.MAX_VALUE - minimumDurationMs)
            c.copy(startMs = start, endMs = maxOf(start + minimumDurationMs, saturatedAdd(c.endMs, deltaMs)))
        }
    }
    fun insert(cues: List<SubtitleCue>, afterIndex: Int, cue: SubtitleCue): List<SubtitleCue> {
        require(afterIndex in -1..cues.lastIndex)
        return cues.toMutableList().apply { add(afterIndex + 1, cue) }.mapIndexed { index, item -> item.copy(index = index) }
    }
    fun remove(cues: List<SubtitleCue>, indices: Set<Int>): List<SubtitleCue> = cues.filterIndexed { index, _ -> index !in indices }.mapIndexed { i, c -> c.copy(index = i) }
    fun clip(cues: List<SubtitleCue>, startMs: Long, endMs: Long): List<SubtitleCue> {
        require(startMs >= 0 && endMs > startMs)
        return cues.filter { it.hasTiming && it.endMs > startMs && it.startMs < endMs }.mapIndexed { index, c ->
            c.copy(index = index, startMs = maxOf(startMs, c.startMs) - startMs, endMs = minOf(endMs, c.endMs) - startMs) }
    }
    fun concatenate(parts: List<Pair<Long, List<SubtitleCue>>>): List<SubtitleCue> {
        var offset = 0L; val output = mutableListOf<SubtitleCue>()
        parts.forEach { (duration, cues) -> require(duration >= 0); output += cues.filter { it.hasTiming }.map { c ->
            require(c.endMs <= duration); c.copy(index = output.size, startMs = Math.addExact(offset, c.startMs), endMs = Math.addExact(offset, c.endMs), identity = java.util.UUID.randomUUID().toString()) }
            offset = Math.addExact(offset, duration) }
        return output.mapIndexed { index, cue -> cue.copy(index = index) }
    }
    private fun saturatedAdd(a: Long, b: Long) = try { Math.addExact(a, b) } catch (_: ArithmeticException) { if (b > 0) Long.MAX_VALUE else Long.MIN_VALUE }
}

data class TranslationPairing(val cues: List<SubtitleCue>, val unmatchedTranslations: List<SubtitleCue>, val warnings: List<String>)
object SubtitleTranslationMerger {
    /** Produces a reviewable pairing; it never translates or discards unmatched text. */
    fun pair(original: List<SubtitleCue>, translations: List<SubtitleCue>, maximumStartDifferenceMs: Long = 1000): TranslationPairing {
        val used = mutableSetOf<Int>(); val warnings = mutableListOf<String>()
        val paired = original.mapIndexed { index, cue ->
            val match = if (cue.hasTiming) translations.withIndex().filter { (i, t) -> i !in used && t.hasTiming &&
                kotlin.math.abs(t.startMs - cue.startMs) <= maximumStartDifferenceMs && t.endMs > cue.startMs && cue.endMs > t.startMs }
                .minByOrNull { kotlin.math.abs(it.value.startMs - cue.startMs) }?.index
            else if (original.size == translations.size && translations.none { it.hasTiming }) index else null
            if (match == null || match in used) cue else { used += match; cue.copy(translatedText = translations[match].displayText) }
        }
        val remaining = translations.filterIndexed { index, _ -> index !in used }
        if (remaining.isNotEmpty()) warnings += "${remaining.size} 条译文未能可靠配对，请手动核对。"
        return TranslationPairing(paired, remaining, warnings)
    }
}
