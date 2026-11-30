package io.github.reyanna.simo.core

import java.text.Normalizer
import kotlin.math.abs

enum class ScriptLanguage { JAPANESE, CHINESE }
enum class LanguageEvidenceMode { STRICT, RELAXED, LAYOUT }
fun interface ScriptLanguageClassifier { fun detect(text: String, mode: LanguageEvidenceMode): ScriptLanguage? }

/** Boundary detection only: no translation and no Han-only assumption. */
object BilingualText {
    data class Pair(val original: String, val translation: String)
    private val labels = Regex("(?i)(?<!\\S)(?:\\[|【)?(原文|日文|日语|日語|日本語|英文|英語|original|japanese|english|ja|jp|en|译文|譯文|中文|中译|中譯|翻译|翻譯|translation|chinese|zh|cn)(?:\\]|】)?\\s*[:：]")
    private val originalLabels = setOf("原文", "日文", "日语", "日語", "日本語", "英文", "英語", "original", "japanese", "english", "ja", "jp", "en")
    private val speakerPrefix = Regex("^(?:【[^】]{1,12}】|[^\\s:：「」『』（()）]{1,12}[:：])")
    fun withoutLanguageLabel(text: String) = labels.find(text)?.takeIf { it.range.first == 0 }?.let { text.substring(it.range.last + 1) } ?: text
    fun withoutSpeaker(text: String) = text.lines().joinToString("\n") { it.replace(speakerPrefix, "") }
    fun compatibleSpeakers(lines: List<String>) = lines.mapNotNull { speakerPrefix.find(it)?.value?.trim('【', '】', ':', '：') }.toSet().size <= 1
    fun isStandaloneNote(text: String) = text.trim().let { value -> listOf('（' to '）', '(' to ')', '[' to ']', '［' to '］').any { value.startsWith(it.first) && value.endsWith(it.second) } }
    fun positiveChineseEvidence(text: String): Boolean {
        val forms = "这這们們吗嗎你妳您咱啥呗谢听说没让给对觉爱欢边该还为过从气开关网书声样经时嗯啊哦呀哎喂嗨欸诶唉啦哇"
        val letters = text.filter { it.isLetter() }
        return letters.any { it in forms } || letters.length >= 3 && '我' in letters && letters.any { it in "是的也在就不都很想要能会會" } || letters.length >= 3 && letters.lastOrNull()?.let { it in "了呢吧吗嗎呀啊哦" } == true
    }
    fun language(raw: String, classifier: ScriptLanguageClassifier?, mode: LanguageEvidenceMode = LanguageEvidenceMode.STRICT): ScriptLanguage? {
        val text = Normalizer.normalize(withoutSpeaker(raw), Normalizer.Form.NFKC)
        val kana = text.count(::isKana); val han = text.count { it.code in 0x3400..0x9fff }; val detected = classifier?.detect(text, mode)
        if (kana > 0) return if (detected != ScriptLanguage.CHINESE && (detected == ScriptLanguage.JAPANESE || kana >= 2 || kana.toDouble() / maxOf(1, kana + han) >= .4)) ScriptLanguage.JAPANESE else null
        return if (han > 0 && detected == ScriptLanguage.CHINESE && (han >= 5 || positiveChineseEvidence(text))) ScriptLanguage.CHINESE else null
    }
    fun isKana(ch: Char) = ch.code in 0x3041..0x3096 || ch.code in 0x30a1..0x30fa
    fun labelledPairs(text: String): List<Pair>? {
        val matches = labels.findAll(text).toList(); if (matches.isEmpty() || text.substring(0, matches[0].range.first).isNotBlank()) return null
        val groups = mutableListOf<kotlin.Pair<Boolean, String>>()
        matches.forEachIndexed { i, match -> val original = match.groupValues[1].lowercase() in originalLabels
            val body = text.substring(match.range.last + 1, matches.getOrNull(i + 1)?.range?.first ?: text.length).trim()
            if (groups.lastOrNull()?.first == original) groups[groups.lastIndex] = original to (groups.last().second + "\n" + body) else groups += original to body
        }
        if (groups.size < 2 || groups.size % 2 != 0 || groups.any { it.second.isBlank() }) return null
        return groups.chunked(2).map { pair ->
            if (!compatibleSpeakers(pair.flatMap { it.second.lines() })) return null
            Pair(pair.first { it.first }.second, pair.first { !it.first }.second)
        }
    }
    fun split(text: String, classifier: ScriptLanguageClassifier? = null, mode: LanguageEvidenceMode = LanguageEvidenceMode.STRICT): Pair? {
        val raw = text.replace("\r\n", "\n").replace('\r', '\n')
        if (labels.containsMatchIn(raw)) return labelledPairs(raw)?.singleOrNull()
        if (raw.lines().any { ScriptParser.timeline(it) != null }) return null
        val lines = raw.replace(Regex("\\t+|[ 　]+[|｜/][ 　]+"), "\n").lines().map(String::trim).filter(String::isNotEmpty)
        if (lines.size < 2 || !compatibleSpeakers(lines) || lines.any(::isStandaloneNote)) return null
        val languages = lines.map { language(it, classifier, mode) }
        if (!languages.containsAll(listOf(ScriptLanguage.JAPANESE, ScriptLanguage.CHINESE))) return null
        val candidates = (1 until lines.size).mapNotNull { boundary ->
            val left = lines.take(boundary); val right = lines.drop(boundary); val a = languages.take(boundary).filterNotNull(); val b = languages.drop(boundary).filterNotNull()
            if (a.isEmpty() || b.isEmpty() || a.first() == b.first() || a.any { it != a.first() } || b.any { it != b.first() } ||
                language(left.joinToString("\n"), classifier, mode) != a.first() || language(right.joinToString("\n"), classifier, mode) != b.first()) null
            else if (a.first() == ScriptLanguage.JAPANESE) Pair(left.joinToString("\n"), right.joinToString("\n")) else Pair(right.joinToString("\n"), left.joinToString("\n"))
        }
        return candidates.singleOrNull()
    }
    fun separate(lines: List<ScriptLine>, classifier: ScriptLanguageClassifier?, allowUnattributed: Boolean = true): List<ScriptLine> {
        fun allowed(line: ScriptLine) = (allowUnattributed || line.sourceLines.isNotEmpty()) && line.sourceLines.none { it.text.isNotBlank() && it.layout != null && !it.layout.isUsable } || labelledPairs(line.text)?.size == 1
        val pairs = lines.map { if (it.translatedText == null && allowed(it)) split(it.text, classifier) else null }.toMutableList()
        fun direction(pair: Pair, text: String): Boolean? = if (text.contains(pair.original) && text.contains(pair.translation)) text.indexOf(pair.original) < text.indexOf(pair.translation) else null
        val anchors = pairs.mapIndexedNotNull { i, pair -> pair?.let { direction(it, lines[i].text)?.let { order -> i to order } } }
        if (anchors.size >= 4 && classifier != null) {
            val forward = anchors.count { it.second }; val order = forward * 2 >= anchors.size
            if ((if (order) forward else anchors.size - forward).toDouble() / anchors.size >= .9) lines.indices.forEach { index ->
                if (pairs[index] == null && lines[index].translatedText == null && allowed(lines[index])) {
                    val left = anchors.lastOrNull { it.first < index && it.second == order }; val right = anchors.firstOrNull { it.first > index && it.second == order }
                    if (left != null && right != null && index - left.first <= 5 && right.first - index <= 5) {
                        val candidate = split(lines[index].text, classifier, LanguageEvidenceMode.RELAXED)
                        if (candidate != null && direction(candidate, lines[index].text) == order) pairs[index] = candidate
                    }
                }
            }
        }
        return lines.mapIndexed { i, line -> val pair = pairs[i]
            if (pair == null) line else ScriptParser.pairedLine(pair, line.rawLine).copy(index = line.index, printedStartMs = line.printedStartMs,
                printedEndMs = line.printedEndMs, sourceLines = line.sourceLines, speaker = line.speaker ?: ScriptParser.pairedLine(pair, line.rawLine).speaker)
        }
    }
}

/** Frozen text anchors; at least three agreeing anchors, on both sides, no cross-page inference. */
object ScriptLayoutBilingual {
    private data class Style(val font: String?, val size: Double?, val indent: Double?)
    private data class Cut(val original: String, val translation: String, val forward: Boolean, val originalStyle: Style, val translatedStyle: Style,
        val page: Int, val width: Double, val height: Double, val features: Set<BilingualFeature>)
    private fun style(rows: List<ScriptTextLine>): Style {
        val layouts = rows.map { it.layout!! }
        val fonts = layouts.mapNotNull { it.fontName?.replace(Regex("^[A-Z]{6}\\+"), "")?.takeIf(String::isNotEmpty) }
        val sizes = layouts.mapNotNull { it.fontSize?.takeIf { value -> value.isFinite() && value > 0 } }.sorted()
        val left = layouts.map { it.left / it.pageWidth }.sorted()
        return Style(fonts.firstOrNull()?.takeIf { fonts.size == layouts.size && fonts.toSet().size == 1 },
            sizes.getOrNull(sizes.size / 2)?.takeIf { sizes.size == layouts.size && sizes.last() - sizes.first() <= .5 },
            left[left.size / 2].takeIf { left.last() - left.first() <= .008 })
    }
    private fun distinctions(a: Style, b: Style) = buildSet {
        if (a.font != null && b.font != null && a.font != b.font) add(BilingualFeature.FONT_NAME)
        if (a.size != null && b.size != null && abs(a.size - b.size) >= maxOf(1.5, minOf(a.size, b.size) * .12)) add(BilingualFeature.FONT_SIZE)
        if (a.indent != null && b.indent != null && abs(a.indent - b.indent) >= .025) add(BilingualFeature.INDENTATION)
    }
    private fun cuts(source: List<ScriptTextLine>): List<Cut> {
        val rows = source.filter { it.text.isNotBlank() }; val first = rows.firstOrNull()?.layout ?: return emptyList()
        if (rows.size < 2 || rows.any { it.layout?.isUsable != true || it.layout.pageIndex != first.pageIndex || abs(it.layout.pageWidth - first.pageWidth) >= 1 || abs(it.layout.pageHeight - first.pageHeight) >= 1 }) return emptyList()
        fun text(lines: List<ScriptTextLine>) = lines.map { BilingualText.withoutLanguageLabel(it.text).trim() }.filter(String::isNotEmpty).joinToString("\n")
        return (1 until rows.size).flatMap { boundary -> val left = rows.take(boundary); val right = rows.drop(boundary); val a = style(left); val b = style(right)
            listOf(Cut(text(left), text(right), true, a, b, first.pageIndex, first.pageWidth, first.pageHeight, distinctions(a, b)),
                Cut(text(right), text(left), false, b, a, first.pageIndex, first.pageWidth, first.pageHeight, distinctions(b, a))) }
    }
    private fun languageCuts(source: List<ScriptTextLine>, classifier: ScriptLanguageClassifier?): List<Cut> {
        if (source.any { BilingualText.isStandaloneNote(it.text) }) return emptyList()
        return cuts(source).filter { cut -> val jp = BilingualText.withoutSpeaker(cut.original); val zh = BilingualText.withoutSpeaker(cut.translation)
            jp.any(BilingualText::isKana) && zh.none(BilingualText::isKana) && zh.any { it.code in 0x3400..0x9fff } &&
                classifier?.detect(jp, LanguageEvidenceMode.LAYOUT) == ScriptLanguage.JAPANESE && classifier.detect(zh, LanguageEvidenceMode.LAYOUT) == ScriptLanguage.CHINESE &&
                zh.lines().any { BilingualText.language(it, classifier, LanguageEvidenceMode.LAYOUT) == ScriptLanguage.CHINESE } &&
                (zh.count { it.code in 0x3400..0x9fff } >= 5 || BilingualText.positiveChineseEvidence(zh))
        }
    }
    private fun matches(a: Cut, b: Cut, feature: BilingualFeature): Boolean {
        if (feature !in b.features) return false
        val x = a.originalStyle; val y = a.translatedStyle; val u = b.originalStyle; val v = b.translatedStyle
        return when (feature) {
            BilingualFeature.FONT_NAME -> x.font == u.font && y.font == v.font
            BilingualFeature.FONT_SIZE -> x.size != null && y.size != null && u.size != null && v.size != null && abs(x.size - u.size) <= .5 && abs(y.size - v.size) <= .5
            BilingualFeature.INDENTATION -> if (x.indent == null || y.indent == null || u.indent == null || v.indent == null) false else {
                val tolerance = minOf(.0075, minOf(abs(x.indent - y.indent), abs(u.indent - v.indent)) / 4)
                abs(x.indent - u.indent) <= tolerance && abs(y.indent - v.indent) <= tolerance
            }
        }
    }
    fun separating(lines: List<ScriptLine>, classifier: ScriptLanguageClassifier?): List<ScriptLine> {
        val frequencies = lines.mapNotNull { it.printedStartMs }.groupingBy { it }.eachCount(); var latest = -1L
        val valid = lines.map { line -> val s = line.printedStartMs; val e = line.printedEndMs
            (s != null && e != null && s > latest && e > s && frequencies[s] == 1).also { if (it) latest = s!! } }
        val anchors = lines.indices.mapNotNull { index -> if (!valid[index]) null else {
            val pair = BilingualText.split(lines[index].sourceLines.joinToString("\n") { it.text }, classifier)
            pair?.let { cuts(lines[index].sourceLines).filter { it.original == pair.original && it.translation == pair.translation }.singleOrNull() }?.let { index to it }
        } }.toMap()
        return lines.mapIndexed { index, line ->
            fun reject(reason: BilingualReason) = line.copy(bilingualDecision = ScriptBilingualDecision(BilingualMethod.UNRESOLVED, reason))
            val source = line.sourceLines.filter { it.text.isNotBlank() }
            when {
                line.translatedText != null -> line.copy(bilingualDecision = ScriptBilingualDecision(BilingualMethod.TEXT))
                !valid[index] -> reject(BilingualReason.INCOMPLETE_TIMING)
                source.size < 2 || source.any { it.layout?.isUsable != true } -> reject(BilingualReason.MISSING_RELIABLE_LAYOUT)
                source.map { it.layout!!.pageIndex }.toSet().size != 1 -> reject(BilingualReason.CROSS_PAGE)
                !BilingualText.compatibleSpeakers(source.map { it.text }) -> reject(BilingualReason.UNCERTAIN_LANGUAGE)
                else -> {
                    val candidates = languageCuts(source, classifier)
                    val distinct = candidates.filter { it.features.isNotEmpty() }
                    if (candidates.isEmpty()) reject(BilingualReason.UNCERTAIN_LANGUAGE)
                    else if (distinct.isEmpty()) reject(BilingualReason.INDISTINGUISHABLE_ROLES)
                    else {
                        var conflict = false
                        val accepted = distinct.mapNotNull { cut -> val support = mutableListOf<Int>(); var common = cut.features; var candidateConflict = false
                            for (step in listOf(-1, 1)) for (distance in 1..4) {
                                val neighbor = index + step * distance; if (neighbor !in lines.indices) break
                                val first = lines[neighbor].sourceLines.firstOrNull { it.text.isNotBlank() }?.layout
                                if (!valid[neighbor] || first?.isUsable != true || first.pageIndex != cut.page || abs(first.pageWidth - cut.width) >= 1 || abs(first.pageHeight - cut.height) >= 1) break
                                val anchor = anchors[neighbor]
                                if (anchor != null) {
                                    val features = cut.features.filter { matches(cut, anchor, it) }.toSet()
                                    if (anchor.forward != cut.forward || features.isEmpty()) { conflict = true; candidateConflict = true; break }
                                    common = common.intersect(features); support += neighbor
                                } else if (languageCuts(lines[neighbor].sourceLines, classifier).none { shape -> shape.forward == cut.forward && cut.features.any { matches(cut, shape, it) } }) break
                            }
                            if (!candidateConflict && support.size >= 3 && support.any { it < index } && support.any { it > index } && common.isNotEmpty()) Triple(cut, support.sorted(), common.toList()) else null
                        }
                        val selected = accepted.singleOrNull()
                        if (selected == null) reject(if (accepted.size > 1) BilingualReason.AMBIGUOUS_BOUNDARY else if (conflict) BilingualReason.CONFLICTING_PATTERN else BilingualReason.INSUFFICIENT_ANCHORS)
                        else { val pair = ScriptParser.pairedLine(BilingualText.Pair(selected.first.original, selected.first.translation), line.rawLine)
                            line.copy(text = pair.text, translatedText = pair.translatedText, speaker = line.speaker ?: pair.speaker,
                                bilingualDecision = ScriptBilingualDecision(BilingualMethod.LOCAL_LAYOUT, anchorIndices = selected.second, features = selected.third)) }
                    }
                }
            }
        }
    }
}
