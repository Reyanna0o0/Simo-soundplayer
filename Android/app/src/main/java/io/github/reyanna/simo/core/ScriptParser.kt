package io.github.reyanna.simo.core

/** Parses only printed timing. Text without a complete time boundary stays untimed. */
object ScriptParser {
    data class Timeline(val startMs: Long, val endMs: Long)
    private const val CLOCK = "[0-9]{1,3}:[0-5][0-9](?::[0-5][0-9])?(?:[.,][0-9]{1,3})?"
    private val timelinePattern = Regex("($CLOCK)\\s*(?:-->|->|—>|–>)\\s*($CLOCK)")
    private val stampPattern = Regex("^([0-9]{1,3}[:：][0-5][0-9](?:[:：][0-5][0-9])?(?:[.,][0-9]{1,3})?)\\s+(.+)$")
    private val explicitSpeaker = Regex("^[^\\s:：「」『』（()）]{1,12}[:：]")
    fun timeline(text: String): Timeline? = timelinePattern.find(text)?.let { match ->
        val start = SubtitleTime.parseMilliseconds(match.groupValues[1]) ?: return null
        val end = SubtitleTime.parseMilliseconds(match.groupValues[2]) ?: return null
        Timeline(start, end)
    }
    private fun completeTimeline(text: String) = timelinePattern.matchEntire(text.trim())?.let { timeline(it.value) }
    private fun reliableOrder(source: List<ScriptTextLine>) = source.none { it.text.isNotBlank() && it.layout != null && !it.layout.isUsable }
    fun parse(text: String, classifier: ScriptLanguageClassifier? = null): List<ScriptLine> = parse(text, true, classifier)
    private fun parse(text: String, allowUnlabelled: Boolean, classifier: ScriptLanguageClassifier?): List<ScriptLine> {
        val result = mutableListOf<ScriptLine>(); val paragraph = mutableListOf<String>()
        fun flush() {
            if (paragraph.isEmpty()) return
            val raw = paragraph.joinToString("\n"); val pairs = BilingualText.labelledPairs(raw)
            val pair = if (pairs == null && allowUnlabelled) BilingualText.split(raw, classifier) else null
            when { pairs != null -> result += pairs.map { pairedLine(it, raw) }; pair != null -> result += pairedLine(pair, raw); else -> result += parseUnpaired(raw) }
            paragraph.clear()
        }
        text.replace("\r\n", "\n").replace('\r', '\n').lines().forEach { if (it.isBlank()) flush() else paragraph += it }
        flush(); return result.mapIndexed { index, line -> line.copy(index = index) }
    }
    private fun parseUnpaired(text: String): List<ScriptLine> = text.lines().mapNotNull { raw ->
        val trimmed = raw.trim(); if (trimmed.isEmpty() || isNoise(trimmed)) return@mapNotNull null
        val (speaker, body) = splitSpeaker(trimmed); val clean = cleanBody(body)
        if (clean.none(Char::isLetterOrDigit)) null else ScriptLine(text = clean, rawLine = trimmed, speaker = speaker)
    }
    fun parseSection(source: List<ScriptTextLine>, classifier: ScriptLanguageClassifier? = null): List<ScriptLine> {
        if (source.any { timeline(it.text) != null }) return parseTimedBlocks(source, classifier)
        val parsed = parseLegacySection(source.map { it.text }, reliableOrder(source), classifier)
        return separate(attachSources(parsed, source), classifier, source.none { it.layout != null })
    }
    private fun parseLegacySection(raw: List<String>, allowUnlabelled: Boolean, classifier: ScriptLanguageClassifier?): List<ScriptLine> {
        val lines = raw.map(String::trim)
        if (lines.none { printedStamp(it) != null }) return parse(raw.joinToString("\n"), allowUnlabelled, classifier)
        val result = mutableListOf<ScriptLine>(); var paragraph: Int? = null
        for (line in lines) {
            if (Regex("(?i)^(?:[总總][时時][长長]|total (?:run\\s?time|duration)|총 재생시간)\\s*[:：]\\s*[0-9０-９]").containsMatchIn(line)) break
            if (Regex("(?i)^CV\\s*[:：]").containsMatchIn(line)) continue
            val stamp = printedStamp(line); val body = stamp?.second ?: line
            if (body.isEmpty()) { paragraph = null; continue }
            if (isNoise(body)) continue
            val (speaker, spoken) = if (body.startsWith("【") || explicitSpeaker.containsMatchIn(body)) splitSpeaker(body) else null to body
            val clean = spoken.trim(); if (clean.none(Char::isLetterOrDigit)) continue
            val previous = paragraph
            if (stamp == null && previous != null && speaker == null) {
                val old = result[previous]; result[previous] = old.copy(text = old.text + "\n" + clean, rawLine = old.rawLine + "\n" + line)
            } else {
                paragraph = if (stamp != null) result.size else null
                result += ScriptLine(text = clean, rawLine = line, speaker = speaker, printedStartMs = stamp?.first)
            }
        }
        val stamps = result.mapNotNull { it.printedStartMs }
        val ordered = if (stamps.size == result.size && stamps.toSet().size == result.size) result.sortedBy { it.printedStartMs } else result
        return ordered.mapIndexed { index, line -> line.copy(index = index) }
    }
    private fun parseTimedBlocks(source: List<ScriptTextLine>, classifier: ScriptLanguageClassifier?): List<ScriptLine> {
        val result = mutableListOf<ScriptLine>(); val body = mutableListOf<ScriptTextLine>()
        var timing: Timeline? = null; var timelineText = ""; var lastSequence: Int? = null
        fun nextNonempty(index: Int) = source.drop(index + 1).firstOrNull { it.text.isNotBlank() }?.text
        val numbered = source.indices.count { source[it].text.trim().toIntOrNull() != null && nextNonempty(it)?.let(::completeTimeline) != null } >= 2
        fun flush() {
            while (body.lastOrNull()?.text?.isBlank() == true) body.removeAt(body.lastIndex)
            val rows = body.toList(); val text = rows.joinToString("\n") { it.text }.trim(); body.clear()
            if (text.isEmpty()) return
            val clock = timing
            if (clock != null) result += ScriptLine(text = text, rawLine = "$timelineText\n$text", sourceLines = rows, printedStartMs = clock.startMs, printedEndMs = clock.endMs)
            else if (text.lines().any { timeline(it) != null }) result += ScriptLine(text = text, rawLine = text, sourceLines = rows)
            else result += attachSources(parse(text, reliableOrder(rows), classifier), rows)
        }
        source.forEachIndexed { index, row ->
            val trimmed = row.text.trim(); val sequence = trimmed.toIntOrNull(); val complete = completeTimeline(row.text)
            when {
                numbered && sequence != null && sequence > 0 && (nextNonempty(index)?.let(::completeTimeline) != null ||
                    sequence == lastSequence?.plus(1) && (index == 0 || source[index - 1].text.isBlank())) -> { flush(); timing = null; lastSequence = sequence }
                complete != null -> { flush(); timing = complete; timelineText = row.text }
                timeline(row.text) != null -> { flush(); timing = null; body += row }
                trimmed.isEmpty() -> { flush(); timing = null }
                else -> body += row
            }
        }
        flush(); return separate(result.mapIndexed { index, line -> line.copy(index = index) }, classifier, source.none { it.layout != null })
    }
    private fun separate(lines: List<ScriptLine>, classifier: ScriptLanguageClassifier?, allowUnattributed: Boolean) = ScriptLayoutBilingual.separating(BilingualText.separate(lines, classifier, allowUnattributed), classifier)
    private fun attachSources(lines: List<ScriptLine>, source: List<ScriptTextLine>): List<ScriptLine> {
        val used = mutableSetOf<Int>()
        return lines.map { line ->
            val raw = line.rawLine.lines().map(String::trim)
            val first = if (lines.count { it.rawLine == line.rawLine } > 1) null else source.indices.firstOrNull { start ->
                start + raw.size <= source.size && (start until start + raw.size).none { it in used } && source.subList(start, start + raw.size).map { it.text.trim() } == raw }
            if (first != null) { used += first until first + raw.size; line.copy(sourceLines = source.subList(first, first + raw.size).toList()) }
            else {
                val selected = mutableListOf<Int>()
                val texts = (line.text + (line.translatedText?.let { "\n$it" } ?: "")).lines().filter(String::isNotEmpty)
                for (text in texts) {
                    val match = source.indices.firstOrNull { it !in used && it !in selected && BilingualText.withoutSpeaker(BilingualText.withoutLanguageLabel(source[it].text.trim())).trim() == text.trim() } ?: break
                    selected += match
                }
                if (selected.size == texts.size && selected.isNotEmpty() && selected.max() - selected.min() + 1 == selected.size) {
                    used += selected; line.copy(sourceLines = source.subList(selected.min(), selected.max() + 1).toList())
                } else line
            }
        }
    }
    fun pairedLine(pair: BilingualText.Pair, raw: String): ScriptLine {
        fun clean(text: String): Pair<String?, String> {
            val lines = text.lines().toMutableList(); val first = lines.first()
            val (speaker, spoken) = if (first.startsWith("【") || explicitSpeaker.containsMatchIn(first)) splitSpeaker(first) else null to first
            lines[0] = spoken.trim(); return speaker to lines.joinToString("\n")
        }
        val (speaker, original) = clean(pair.original); val (_, translated) = clean(pair.translation)
        return ScriptLine(text = original, rawLine = raw, speaker = speaker, translatedText = translated)
    }
    private fun printedStamp(line: String): Pair<Long, String>? = stampPattern.matchEntire(line)?.let {
        val time = SubtitleTime.parseMilliseconds(it.groupValues[1].replace('：', ':')) ?: return null
        time to it.groupValues[2]
    }
    internal fun isNoise(line: String): Boolean {
        if (Regex("^(?:[-—–\\s]*[0-9]{1,4}[-—–\\s]*|[Pp]age\\s*[0-9]{1,4}|[-=_*—–]{3,})$").matches(line)) return true
        if (line.none(Char::isLetterOrDigit) || BilingualText.isStandaloneNote(line)) return true
        if (line.length <= 40 && line.firstOrNull()?.let { it in "■●◆★☆◎▶►※▽▼" } == true) return true
        val value = line.trim().lowercase()
        return value in setOf("end", "fin", "完", "終", "终", "おわり", "おしまい", "以上", "完结", "全文完") || value.startsWith("end") && value.length <= 6
    }
    internal fun looksLikeSpeakerName(candidate: String): Boolean {
        val name = candidate.trim()
        return name.isNotEmpty() && name.length <= 20 && name.none { it in "「」『』\"“”（）()【】:：" } &&
            name.last() !in "…。、！？!?，," && !(name.length > 12 && ' ' in name)
    }
    internal fun splitSpeaker(line: String): Pair<String?, String> {
        if (line.startsWith("【") && '】' in line) {
            val name = line.substringAfter('【').substringBefore('】'); val rest = line.substringAfter('】')
            if (looksLikeSpeakerName(name) && rest.isNotBlank()) return name.trim() to rest
        }
        Regex("^[^:：]{1,20}[:：]").find(line)?.let {
            val name = it.value.dropLast(1); val rest = line.substring(it.range.last + 1)
            if (looksLikeSpeakerName(name) && !name.equals("http", true) && !name.equals("https", true) && !name.contains("//") && rest.isNotBlank()) return name.trim() to rest
        }
        line.indexOf('「').takeIf { it >= 0 }?.let { index -> val name = line.take(index).trim(); if (looksLikeSpeakerName(name)) return name to line.drop(index) }
        line.indexOfFirst { it in "（(" }.takeIf { it >= 0 }?.let { index ->
            val name = line.take(index).trim(); if (looksLikeSpeakerName(name) && name.length <= 12 && name.none { it in " 　" }) return name to line.drop(index + 1)
        }
        return null to line
    }
    private fun cleanBody(body: String): String {
        var text = body.trim()
        val pairs = listOf('「' to '」', '『' to '』', '"' to '"', '“' to '”', '（' to '）', '(' to ')')
        repeat(4) { for ((open, close) in pairs) if (text.length >= 2 && text.first() == open && text.last() == close) text = text.drop(1).dropLast(1).trim() }
        return text.trimStart { it.isWhitespace() || it in "「『（(\"“" }.trimEnd { it.isWhitespace() || it in "」』）)\"”" }
    }
}
