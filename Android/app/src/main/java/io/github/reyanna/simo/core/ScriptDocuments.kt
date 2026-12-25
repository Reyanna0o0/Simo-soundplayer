package io.github.reyanna.simo.core

import io.github.reyanna.simo.data.CueStatus
import io.github.reyanna.simo.data.SubtitleCue
import io.github.reyanna.simo.data.TrackRecord
import java.io.File
import java.text.Normalizer

/** All offsets are UTF-16 positions in the extractor's original per-page text. */
data class ScriptSourceRange(val start: Int, val length: Int)
data class ScriptLineLayout(val pageIndex: Int, val left: Double, val top: Double, val width: Double, val height: Double,
    val pageWidth: Double, val pageHeight: Double, val fontName: String? = null, val fontSize: Double? = null, val isReliable: Boolean) {
    val isUsable get() = isReliable && pageIndex >= 0 && listOf(left, top, width, height, pageWidth, pageHeight).all { it.isFinite() } &&
        left >= 0 && top >= 0 && width > 0 && height > 0 && pageWidth > 0 && pageHeight > 0 && left + width <= pageWidth + 1 && top + height <= pageHeight + 1
}
data class ScriptTextLine(val text: String, val layout: ScriptLineLayout? = null, val sourceLineIndex: Int? = null, val sourceRanges: List<ScriptSourceRange> = emptyList())
data class ScriptDocument(val lines: List<ScriptTextLine>, val excludedLines: List<ScriptTextLine> = emptyList()) {
    constructor(text: String) : this(text.replace("\r\n", "\n").replace('\r', '\n').split('\n').mapIndexed { index, line -> ScriptTextLine(line, sourceLineIndex = index) })
    val text get() = lines.joinToString("\n") { it.text }
}
enum class BilingualMethod { TEXT, LOCAL_LAYOUT, UNRESOLVED }
enum class BilingualReason { INCOMPLETE_TIMING, MISSING_RELIABLE_LAYOUT, CROSS_PAGE, UNCERTAIN_LANGUAGE, INDISTINGUISHABLE_ROLES, INSUFFICIENT_ANCHORS, CONFLICTING_PATTERN, AMBIGUOUS_BOUNDARY }
enum class BilingualFeature { FONT_NAME, FONT_SIZE, INDENTATION }
data class ScriptBilingualDecision(val method: BilingualMethod, val reason: BilingualReason? = null, val anchorIndices: List<Int> = emptyList(), val features: List<BilingualFeature> = emptyList())
data class ScriptLine(val index: Int = 0, val text: String, val rawLine: String = text, val speaker: String? = null,
    val translatedText: String? = null, val printedStartMs: Long? = null, val printedEndMs: Long? = null,
    val sourceLines: List<ScriptTextLine> = emptyList(), val bilingualDecision: ScriptBilingualDecision? = null)
data class ScriptSection(val index: Int, val trackNumber: Int? = null, val title: String = "", val lines: List<ScriptLine>) {
    val displayName get() = if (trackNumber != null) "第 $trackNumber 轨" + if (title.isNotEmpty()) " · $title" else "" else title.ifEmpty { "整份台本" }
}
data class ScriptImportAssignment(val id: Int, val section: ScriptSection, val trackId: Long?, val explanation: String)

object ScriptSectioner {
    fun normalizeDigits(text: String) = text.map { if (it in '０'..'９') (it.code - '０'.code + '0'.code).toChar() else it }.joinToString("")
    fun parseMarker(line: String): Pair<Int?, String>? {
        val body = line.trim().trimStart { it in "■●◆★☆◎▶►※▽▼-—– " }
        val patterns = listOf("^(?i:track|tr)\\s*[.．]?\\s*([0-9０-９]{1,3})(?![0-9０-９])\\s*[:：]?\\s*(.*)$",
            "^(?:トラック|とらっく)\\s*([0-9０-９]{1,3})(?![0-9０-９])\\s*[:：]?\\s*(.*)$", "^第\\s*([0-9０-９]{1,3})\\s*[話话章節节]\\s*[:：]?\\s*(.*)$")
        return patterns.firstNotNullOfOrNull { Regex(it).matchEntire(body)?.let { match -> normalizeDigits(match.groupValues[1]).toIntOrNull() to match.groupValues[2].trim() } }
    }
    fun trackNumber(fileName: String): Int? {
        val base = normalizeDigits(fileName.substringBeforeLast('.', fileName)).trim()
        return listOf("^(?i:track|tr|トラック)\\s*[.．]?\\s*([0-9]{1,3})(?![0-9])", "^([0-9]{1,3})[\\s._\\-]", "^([0-9]{1,3})$", "^第([0-9]{1,3})[話话章節节]")
            .firstNotNullOfOrNull { Regex(it).find(base)?.groupValues?.get(1)?.toIntOrNull() }
    }
    fun split(document: ScriptDocument, classifier: ScriptLanguageClassifier? = null): List<ScriptSection> {
        val result = mutableListOf<ScriptSection>(); val buffer = mutableListOf<ScriptTextLine>()
        var number: Int? = null; var title = ""
        fun flush() { val lines = ScriptParser.parseSection(buffer.toList(), classifier); if (lines.isNotEmpty()) result += ScriptSection(result.size, number, title, lines); buffer.clear() }
        document.lines.forEach { line -> val marker = parseMarker(line.text); if (marker != null) { flush(); number = marker.first; title = marker.second } else buffer += line }
        flush(); return result
    }
}

object ScriptImportPlan {
    fun bodySections(sections: List<ScriptSection>) = sections.filter { it.trackNumber != null }.ifEmpty { sections }
    fun make(sections: List<ScriptSection>, tracks: List<TrackRecord>): List<ScriptImportAssignment> {
        val grouped = tracks.groupBy { ScriptSectioner.trackNumber(it.fileName) }; val frequencies = sections.mapNotNull { it.trackNumber }.groupingBy { it }.eachCount()
        val rows = mutableListOf<ScriptImportAssignment>()
        for (section in sections) {
            val sameNumber = section.trackNumber?.let { grouped[it].orEmpty() } ?: tracks
            val candidates = if (section.trackNumber != null && sameNumber.size > 1 && section.title.isNotBlank()) {
                sameNumber.filter { ScriptRecordings.audioTitle(it) == ScriptRecordings.normal(section.title) }.ifEmpty { sameNumber }
            } else sameNumber
            val match = if (section.trackNumber != null) frequencies[section.trackNumber] == 1 && sameRecording(candidates) else sections.size == 1 && sameRecording(tracks)
            val reason = if (match) section.trackNumber?.let { "已按轨道号 $it 匹配" } ?: "整份台本对应唯一录音"
                else if (section.trackNumber == null) "没有轨道标记，请选择曲目" else if (candidates.isEmpty()) "没有找到同轨道号的音频，请选择曲目" else "存在重复轨道号，请选择对应曲目"
            if (!match) rows += ScriptImportAssignment(rows.size, section, null, reason)
            else candidates.forEach { rows += ScriptImportAssignment(rows.size, section, it.id, reason + if (candidates.size > 1) " · ${it.fileType.uppercase()}" else "") }
        }
        return rows
    }
    internal fun sameRecording(tracks: List<TrackRecord>): Boolean {
        if (tracks.size <= 1) return tracks.size == 1
        if (tracks.map { it.fileType.lowercase() }.toSet().size != tracks.size) return false
        val known = tracks.mapNotNull { it.durationMs?.takeIf { ms -> ms > 0 } }
        if (known.isNotEmpty() && known.max() - known.min() > 1000L) return false
        return tracks.all { ScriptRecordings.valid(it) } && tracks.map { it.workId to recordingPath(it) }.distinct().size == 1
    }
    internal fun recordingPath(track: TrackRecord) = ScriptRecordings.key(track, false)
    fun cues(section: ScriptSection, durationMs: Long? = null): List<SubtitleCue> {
        val duration = durationMs?.takeIf { it > 0 } ?: Long.MAX_VALUE
        val frequencies = section.lines.mapNotNull { it.printedStartMs }.groupingBy { it }.eachCount(); var latest = -1L
        val starts = section.lines.map { line -> line.printedStartMs?.takeIf { stamp ->
            (frequencies[stamp] == 1 && stamp > latest && stamp < duration && (line.printedEndMs == null || line.printedEndMs > stamp && line.printedEndMs <= duration))
                .also { if (it) latest = stamp }
        } }
        var next = duration
        val cues = section.lines.mapIndexed { index, line -> SubtitleCue(index = index, text = line.text, translatedText = line.translatedText, speaker = line.speaker, status = CueStatus.UNTIMED) }.toMutableList()
        for (index in cues.indices.reversed()) {
            val line = section.lines[index]; val start = starts[index]
            val end = if (start == null) null else line.printedEndMs ?: minOf(start + 5000, next, duration).takeIf { it > start }
            if (start != null && end != null) { cues[index] = cues[index].copy(startMs = start, endMs = end, status = if (line.printedEndMs != null) CueStatus.OK else CueStatus.PROVISIONAL); next = start }
            else if (line.printedStartMs != null) cues[index] = cues[index].copy(text = "[${printedTime(line)}] ${cues[index].text}")
        }
        return cues
    }
    internal fun printedTime(line: ScriptLine) = SubtitleTime.vtt(line.printedStartMs ?: 0) + (line.printedEndMs?.let { " --> ${SubtitleTime.vtt(it)}" } ?: "")
}

class OrderedScriptMapping(sections: List<ScriptSection>) {
    val sections = ScriptImportPlan.bodySections(sections); val lines = this.sections.flatMap { it.lines }
    fun usesHeadings(trackCount: Int) = sections.size == trackCount && sections.all { it.trackNumber != null }
    fun assignments(trackIds: List<Long>, starts: Map<Long, Int>): List<ScriptImportAssignment>? {
        if (trackIds.isEmpty() || lines.isEmpty() || trackIds.toSet().size != trackIds.size) return null
        if (usesHeadings(trackIds.size)) return sections.zip(trackIds).mapIndexed { i, pair -> ScriptImportAssignment(i, pair.first, pair.second, "按点选顺序配对") }
        val boundaries = listOf(0) + trackIds.drop(1).mapNotNull { starts[it] } + lines.size
        if (boundaries.size != trackIds.size + 1 || boundaries.zipWithNext().any { it.first >= it.second || it.first < 0 || it.second > lines.size }) return null
        var offset = 0; val original = sections.associateBy { section -> (offset until (offset + section.lines.size)).also { offset += section.lines.size } }
        return trackIds.mapIndexed { i, id -> val range = boundaries[i] until boundaries[i + 1]
            val exact = original[range]
            if (exact != null) ScriptImportAssignment(i, exact, id, "按原章节配对") else {
                val body = lines.slice(range).mapIndexed { index, line -> if (line.printedStartMs == null) line.copy(index = index) else line.copy(index = index,
                    text = "[${ScriptImportPlan.printedTime(line)}] ${line.text}", printedStartMs = null, printedEndMs = null) }
                ScriptImportAssignment(i, ScriptSection(i, title = "第 ${range.first + 1}–${range.last + 1} 行", lines = body), id, "按指定行配对")
            }
        }
    }
}

object WorkScriptMatching {
    fun interpret(document: ScriptDocument, fileName: String, tracks: List<TrackRecord>, classifier: ScriptLanguageClassifier? = null): Pair<List<ScriptSection>, List<TrackRecord>> {
        val sections = ScriptSectioner.split(document, classifier)
        if (io.github.reyanna.simo.importing.MediaImportRules.category(File(fileName).name) == "voiceMessage" && sections.none { it.trackNumber != null }) {
            val headings = mutableListOf<Int>()
            val marked = document.lines.map { line ->
                val value = ScriptSectioner.normalizeDigits(line.text.trim())
                if (Regex("^[0-9]{1,3}$").matches(value)) { val number = value.toInt(); headings += number; line.copy(text = "TRACK $number") } else line
            }
            if (headings.size >= 2 && headings == (1..headings.size).toList()) {
                val chapters = ScriptSectioner.split(ScriptDocument(marked), classifier).filter { it.trackNumber != null }
                if (chapters.size == headings.size) {
                    val expected = chapters.mapNotNull { it.trackNumber }.toSet()
                    val groups = tracks.filter { ScriptSectioner.trackNumber(it.fileName) != null }.groupBy { File(ScriptImportPlan.recordingPath(it)).parent.orEmpty() }
                    val matching = groups.values.filter { group -> group.mapNotNull { ScriptSectioner.trackNumber(it.fileName) }.toSet() == expected }
                    val group = matching.singleOrNull()?.takeIf { ScriptImportPlan.make(chapters, it).all { row -> row.trackId != null } }.orEmpty()
                    return (if (group.isEmpty()) sections else chapters) to group
                }
            }
        }
        return sections to candidates(fileName, ScriptImportPlan.bodySections(sections), tracks)
    }
    fun recordingStem(name: String, script: Boolean): String {
        val stem = Normalizer.normalize(File(name).nameWithoutExtension, Normalizer.Form.NFKC).lowercase().trim()
        return if (!script) stem else stem.replace(Regex("[\\s._\\-]*(?:(?:簡体中文|简体中文|繁体中文|繁體中文|簡体字?|简体字?|繁体字?|繁體字?|中文|日本語|英文)[\\s._\\-]*)?(?:台本|脚本|劇本|剧本|script|翻译|翻譯|翻訳|译文|譯文|translation)$", RegexOption.IGNORE_CASE), "").trim()
    }
    fun singleTrackNumber(fileName: String): Int? {
        val title = recordingStem(fileName, true); val n = "(?:track|tr|トラック)?\\s*\\.?\\s*[0-9]{1,3}"
        if (Regex("^$n\\s*(?:[-–—~～〜、,+&/至到]|and)\\s*$n", RegexOption.IGNORE_CASE).containsMatchIn(title)) return null
        return ScriptSectioner.parseMarker(title)?.first ?: title.takeIf { Regex("^[0-9]{1,3}$").matches(it) }?.toIntOrNull()
    }
    fun candidates(fileName: String, sections: List<ScriptSection>, tracks: List<TrackRecord>): List<TrackRecord> {
        if (sections.size != 1 || sections[0].trackNumber != null) return tracks
        val title = recordingStem(fileName, true)
        val named = tracks.filter { title.isNotEmpty() && recordingStem(it.fileName, false) == title }; if (named.isNotEmpty()) return named
        val bonus = tracks.filter { track -> val tag = Regex("^【([^】]+特典[^】]*)】").find(track.fileName)?.groupValues?.get(1)
            tag != null && (title == tag.lowercase() || title == "【${tag.lowercase()}】") }
        if (bonus.isNotEmpty()) return bonus
        return singleTrackNumber(fileName)?.let { number -> tracks.filter { ScriptSectioner.trackNumber(it.fileName) == number } } ?: tracks
    }
}
