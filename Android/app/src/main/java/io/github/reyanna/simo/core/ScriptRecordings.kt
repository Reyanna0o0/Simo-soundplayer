package io.github.reyanna.simo.core

import io.github.reyanna.simo.data.TrackRecord
import java.text.Normalizer

/** Strict format copies can share timing. Other editions require explicit, text-only confirmation. */
object ScriptRecordings {
    private val marker = Regex("""(?<![a-z])(?:(?:se|効果音|效果音)[\s_-]*(?:なし|無し|無|ナシ|off|无|あり|有り|有|アリ|入り|on)|(?:无|無|no|without|有|with)[\s_-]*(?:se|効果音|效果音))(?![a-z])""")
    private val disc = Regex("""(?:disc|disk|cd)[\s._-]*([0-9]{1,3})""")
    private val trimChars = "【】[]() -_.".toCharArray()
    fun normal(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase().trim()
    private fun discs(path: String) = path.split('/').dropLast(1).mapNotNull { disc.matchEntire(normal(it).trim(*trimChars))?.groupValues?.get(1)?.toInt() }.toSet()
    private fun effect(path: String): Boolean? {
        val s = marker.find(normal(path))?.value ?: return null
        return listOf("なし","無し","無","ナシ","off","无","no","without").none { it in s }
    }
    fun valid(track: TrackRecord) = !track.isVideo && track.fileType.isNotBlank() &&
        track.fileType.equals(track.fileName.substringAfterLast('.', ""), true) &&
        !(track.relativePath ?: track.filePath).startsWith("network-track:")
    fun key(track: TrackRecord, loose: Boolean): String {
        val directories = (track.relativePath ?: track.filePath).split('/').dropLast(1).map(::normal)
            .filterNot { it.trim(*trimChars) == track.fileType.lowercase() }
        val stem = normal(track.fileName.substringBeforeLast('.'))
        val components = directories + stem
        if (!loose) return components.joinToString("/")
        val reduced = components.map { if (marker.containsMatchIn(it)) marker.replace(it, "").trim(*trimChars) else it }
        return if (reduced.last().isEmpty()) "" else reduced.filter(String::isNotBlank).joinToString("/")
    }
    fun audioTitle(track: TrackRecord): String {
        val stem = normal(track.fileName.substringBeforeLast('.'))
        return (ScriptSectioner.parseMarker(stem)?.second ?: stem.replace(Regex("""^[0-9]{1,3}[\s._-]+"""), "")).trim(*trimChars)
    }
    fun scope(tracks: List<TrackRecord>, path: String): List<TrackRecord> {
        val version = effect(path)
        val numbers = discs(path)
        val bonus = listOf("特典", "おまけ", "bonus", "omake", "附赠", "附贈")
        val bonusOnly = bonus.any { it in normal(path) }
        if (version == null && numbers.isEmpty() && !bonusOnly) return tracks
        return tracks.filter { track ->
            val location = track.relativePath ?: track.filePath
            (version == null || effect(location) == version) && (numbers.isEmpty() || discs(location) == numbers) &&
                (!bonusOnly || track.category == "bonus" || bonus.any { it in normal(location) })
        }
    }

    fun suggestions(rows: List<ScriptImportAssignment>, tracks: List<TrackRecord>): List<ScriptImportAssignment> {
        val selected = rows.mapNotNull { it.trackId }.toSet()
        val sources = rows.filter { it.trackId != null }.associateBy { it.trackId }
        val groups = tracks.filter(::valid).groupBy { it.workId to key(it, true) }
        val result = mutableListOf<ScriptImportAssignment>()
        val next = (rows.maxOfOrNull { it.id } ?: -1) + 1
        for ((key, variants) in groups) {
            if (key.second.isEmpty() || variants.size < 2) continue
            val text = variants.mapNotNull { sources[it.id]?.section }.map { section ->
                section.copy(lines = section.lines.map { it.copy(printedStartMs = null, printedEndMs = null) })
            }.distinct().singleOrNull() ?: continue
            variants.filterNot { it.id in selected }.forEach { track ->
                result += ScriptImportAssignment(next + result.size, text, track.id, "共用台本文字")
            }
        }
        return result
    }
}

/** Each paragraph is asked once, even when a format pair was suggested in advance. */
class BatchScriptOrder(val files: List<List<ScriptImportAssignment>>) {
    data class Step(val file: Int, val row: ScriptImportAssignment)
    val steps = files.flatMapIndexed { i, rows ->
        rows.distinctBy { Triple(it.section.index, it.section.title, it.section.trackNumber) }.map { Step(i, it) }
    }
    fun accepts(selected: List<Long?>, id: Long): Boolean {
        val next = steps.getOrNull(selected.size) ?: return false
        return selected.indices.none { selected[it] == id && steps[it].file == next.file }
    }
    fun apply(selected: List<Long?>): List<List<ScriptImportAssignment>> {
        require(selected.size <= steps.size && selected.any { it != null })
        val updated = List(files.size) { mutableListOf<ScriptImportAssignment>() }
        steps.forEachIndexed { i, step ->
            val id = selected.getOrNull(i)
            require(id == null || updated[step.file].none { it.trackId == id })
            updated[step.file] += step.row.copy(trackId = id, explanation = if (id == null) "未选音轨" else "按点选顺序配对")
        }
        return updated
    }
}
