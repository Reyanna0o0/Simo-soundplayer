package io.github.reyanna.simo.importing

import io.github.reyanna.simo.data.SubtitleCue
import kotlin.math.abs

/** Pure counterpart of the original SubtitleSidecarFinder. Ambiguous ownership stays unassigned. */
object AutomaticSidecars {
    data class Match(val path: String, val language: String?, val confidence: Double)
    data class Pair(val primary: Match, val secondary: Match? = null)
    private fun parent(path: String) = path.substringBeforeLast('/', "")
    private fun name(path: String) = path.substringAfterLast('/')
    private fun extension(path: String) = path.substringAfterLast('.', "").lowercase()
    private fun stem(path: String) = path.substringBeforeLast('.', path)
    private fun subtitleName(path: String): kotlin.Pair<String, String?> {
        val base = stem(name(path)); val suffix = extension(base).replace('_', '-')
        return if (suffix in MediaImportRules.languages) stem(base) to suffix else base to null
    }
    private fun normalized(value: String) = buildString {
        value.forEach { source ->
            val c = (if (source.code in 0xFF01..0xFF5E) source.code - 0xFEE0 else source.code).toChar().lowercaseChar()
            if (c in 'a'..'z' || c in '0'..'9' || c.code in 0x3040..0x30FF || c.code in 0x4E00..0x9FFF) append(c)
        }
    }
    private fun withoutNumber(value: String): String = value.replaceFirst(Regex("^(?:[0-9]{1,3}|tr[0-9]{1,3}|track[0-9]{1,3}|第[0-9]{1,3}[話话章])"), "")
    private fun languageIdentity(value: String) = when (value.lowercase()) {
        "ja", "jp", "jpn", "ja-jp" -> "ja"; "zh", "cn", "chs", "cht", "zh-cn", "zh-tw", "zh-hans", "zh-hant", "zh-hk" -> "zh"
        "en", "eng", "en-us" -> "en"; "ko", "kor", "ko-kr" -> "ko"; else -> value.lowercase()
    }
    private val preference = Comparator<Match> { a, b ->
        b.confidence.compareTo(a.confidence).takeIf { it != 0 }
            ?: (b.language != null).compareTo(a.language != null).takeIf { it != 0 }
            ?: MediaImportRules.naturalCompare(a.path, b.path)
    }
    fun find(audioName: String, subtitlePaths: List<String>): List<Match> {
        val audio = normalized(stem(audioName)); val unnumbered = withoutNumber(audio)
        return subtitlePaths.filter { extension(it) in ImportCoordinator.subtitleTypes }.mapNotNull { path ->
            val (base, language) = subtitleName(path); val candidate = normalized(base)
            val confidence = when {
                base.equals(audioName, true) || audio.isNotEmpty() && candidate == audio -> 1.0
                unnumbered.isNotEmpty() && candidate == unnumbered -> .85
                unnumbered.isNotEmpty() && candidate.endsWith(unnumbered) && candidate.length > unnumbered.length -> .7
                else -> return@mapNotNull null
            }
            Match(path, language, confidence)
        }.sortedWith(preference)
    }
    fun matches(audioPaths: List<String>, subtitlePaths: List<String>, selectedAudioPaths: Set<String> = audioPaths.toSet()): Map<String, Match> {
        val audioDirectories = audioPaths.distinct().groupBy(::parent)
        val subtitles = subtitlePaths.distinct().filter { extension(it) in ImportCoordinator.subtitleTypes }
        val subtitleDirectories = subtitles.groupBy(::parent)
        val byName = mutableMapOf<String, MutableList<String>>(); val byNumber = mutableMapOf<Int, MutableList<String>>()
        val local = mutableMapOf<String, MutableList<kotlin.Pair<String, Match>>>()
        for ((directory, tracks) in audioDirectories) for (audio in tracks) {
            setOf(name(audio), stem(name(audio))).forEach { byName.getOrPut(it.lowercase()) { mutableListOf() } += audio }
            MediaImportRules.trackNumber(name(audio))?.let { byNumber.getOrPut(it) { mutableListOf() } += audio }
            find(name(audio), subtitleDirectories[directory].orEmpty()).forEach { match -> local.getOrPut(match.path) { mutableListOf() } += audio to match }
        }
        val subtitlesByNumber = subtitles.groupBy { MediaImportRules.trackNumber(name(it)) }
        val candidates = mutableMapOf<String, MutableList<Match>>(); val reserved = mutableSetOf<String>()
        for ((directory, paths) in subtitleDirectories) for (path in paths) {
            val (base, language) = subtitleName(path); val exact = byName[base.lowercase()].orEmpty()
            val localExact = exact.filter { parent(it) == directory }; val approximate = local[path].orEmpty()
            val owners: List<String>; val confidence: Double
            if (exact.isNotEmpty()) {
                val named = localExact.ifEmpty { exact }
                if (named.size > 1 && named.map(::parent).distinct().size == 1 && named.all { stem(name(it)).equals(base, true) && extension(it) in ImportCoordinator.audioTypes } && named.map(::extension).distinct().size == named.size) {
                    owners = named.filter { it in selectedAudioPaths }; confidence = if (localExact.isEmpty()) .95 else .96
                } else { owners = named.takeIf { it.size == 1 }.orEmpty(); confidence = if (localExact.isEmpty()) .98 else 1.0 }
            } else if (approximate.isNotEmpty()) {
                val best = approximate.maxOf { it.second.confidence }; val closest = approximate.filter { it.second.confidence == best }
                owners = closest.takeIf { it.size == 1 }?.map { it.first }.orEmpty(); confidence = minOf(best, .94)
            } else {
                val number = MediaImportRules.trackNumber(name(path)) ?: continue
                val tracks = byNumber[number] ?: continue
                reserved += path
                if (tracks.size != 1 || subtitlesByNumber[number]?.size != 1) continue
                if (extension(base) in ImportCoordinator.mediaTypes && extension(base) != extension(tracks.single())) continue
                owners = tracks; confidence = .6
            }
            reserved += path
            owners.forEach { owner -> candidates.getOrPut(owner) { mutableListOf() } += Match(path, language, confidence) }
        }
        val result = mutableMapOf<String, Match>()
        candidates.forEach { (audio, options) ->
            val sorted = options.sortedWith(preference); val first = sorted.first()
            if (parent(first.path) != parent(audio) && sorted.getOrNull(1)?.confidence == first.confidence) {
                val tied = sorted.filter { it.confidence == first.confidence }
                if (tied.size != 2 || pair(first, tied.map { it.path }).secondary == null) return@forEach
            }
            result[audio] = first
        }
        for ((directory, tracks) in audioDirectories) {
            val remaining = tracks.filter { it !in result }; val unused = subtitleDirectories[directory].orEmpty().filter { it !in reserved }
            if (remaining.size != 1 || unused.size != 1 || remaining.single() in candidates) continue
            val path = unused.single(); val (base, language) = subtitleName(path)
            if (extension(base) in ImportCoordinator.mediaTypes || MediaImportRules.trackNumber(name(path)) != null) continue
            result[remaining.single()] = Match(path, language, .5)
        }
        return result.filterKeys { it in selectedAudioPaths }
    }
    fun pair(selected: Match, subtitlePaths: List<String>): Pair {
        val selectedName = subtitleName(selected.path)
        if (selectedName.second == null) return Pair(selected)
        val siblings = subtitlePaths.mapNotNull { path ->
            val candidate = subtitleName(path)
            if (parent(path) == parent(selected.path) && extension(path) == extension(selected.path) && candidate.first == selectedName.first && candidate.second != null)
                Match(path, candidate.second, selected.confidence) else null
        }
        if (siblings.size != 2 || siblings.map { languageIdentity(it.language!!) }.distinct().size != 2) return Pair(selected)
        val sorted = siblings.sortedWith(preference)
        val primary = sorted.firstOrNull { languageIdentity(it.language!!) == "ja" } ?: sorted.first()
        return Pair(primary, sorted.first { it.path != primary.path })
    }
    /** Mirrors the original: equal counts pair by order; otherwise greatest overlap, then <=1.5s nearest start. */
    fun merge(primary: List<SubtitleCue>, secondary: List<SubtitleCue>): List<SubtitleCue> {
        if (primary.isEmpty() || secondary.isEmpty()) return primary
        if (primary.size == secondary.size) return primary.mapIndexed { index, cue -> secondary[index].text.trim().takeIf(String::isNotEmpty)?.let { cue.copy(translatedText = it) } ?: cue }
        val translated = secondary.sortedBy { it.startMs }; val takenPrimary = mutableSetOf<Int>(); val takenSecondary = mutableSetOf<Int>(); val result = primary.toMutableList()
        data class Overlap(val p: Int, val s: Int, val duration: Long)
        val overlaps = buildList {
            primary.forEachIndexed { pi, original -> translated.forEachIndexed { si, candidate ->
                val overlap = minOf(original.endMs, candidate.endMs) - maxOf(original.startMs, candidate.startMs)
                if (overlap > 0) add(Overlap(pi, si, overlap))
            } }
        }.sortedByDescending { it.duration }
        for (match in overlaps) {
            if (match.p in takenPrimary || match.s in takenSecondary) continue
            val text = translated[match.s].text.trim(); if (text.isEmpty()) continue
            result[match.p] = result[match.p].copy(translatedText = text); takenPrimary += match.p; takenSecondary += match.s
        }
        result.indices.filter { it !in takenPrimary }.forEach { index ->
            val match = translated.indices.filter { it !in takenSecondary }.minByOrNull { abs(translated[it].startMs - result[index].startMs) }
            if (match != null && abs(translated[match].startMs - result[index].startMs) <= 1500) {
                translated[match].text.trim().takeIf(String::isNotEmpty)?.let { result[index] = result[index].copy(translatedText = it); takenSecondary += match }
            }
        }
        return result
    }
}
