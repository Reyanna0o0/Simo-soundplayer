package io.github.reyanna.simo.importing

import io.github.reyanna.simo.data.ImportGrouping
import java.text.Normalizer

data class FolderMetadata(val title: String, val code: String?, val circle: String?, val performers: List<String>)

/** Folder naming, companion files and build 41/42 content-variant identity. */
object MediaImportRules {
    private val codePattern = Regex("(?i)(?<![a-z0-9])(?:RJ\\s*[0-9]{6,8}|BJ\\s*[0-9]+)(?![0-9])")
    private const val openers = "[【（(［《〈"
    private const val closers = "]】）)］》〉"
    val languages = setOf("ja", "jp", "jpn", "zh", "cn", "chs", "cht", "zh-cn", "zh-tw", "zh-hans", "zh-hant", "zh-hk", "ja-jp", "en-us", "ko-kr", "en", "eng", "ko", "kor", "yue")
    val categoryOrder = listOf("main", "bonus", "voiceMessage", "talk", "soundEffect", "other")
    fun code(name: String): String? = codePattern.find(name)?.value?.let { value ->
        val prefix = value.take(2).uppercase(); val digits = value.drop(2).trim(); prefix + if (prefix == "RJ") digits.padStart(8, '0') else digits
    }
    fun metadata(name: String): FolderMetadata {
        var depth = 0; val segments = mutableListOf<String>(); val segment = StringBuilder(); val title = StringBuilder()
        name.forEach { c -> when {
            c in openers -> { depth++; if (depth > 1) segment.append(c) }
            c in closers -> { depth = (depth - 1).coerceAtLeast(0); if (depth == 0) { segment.toString().trim().takeIf { it.isNotEmpty() }?.let(segments::add); segment.clear() } else segment.append(c) }
            depth > 0 -> segment.append(c)
            else -> title.append(c)
        } }
        val performerLabel = "(?:ＣＶ|CV|声优|聲優|声優|出演|配音)"; val circleLabel = "(?:社团|社團|サークル(?:名)?|制作社团|制作社團|制作サークル|Circle)"
        fun labelled(label: String): List<String> = segments.mapNotNull { Regex("(?i)^$label\\s*[:：.．]\\s*(.+)$").find(it)?.groupValues?.get(1) } +
            listOfNotNull(Regex("(?i)(?:^|\\s)$label\\s*[:：]\\s*([^【】\\[\\]（）()［］]+)$").find(name)?.groupValues?.get(1))
        val markers = listOf("特典", "限定", "早期購入", "おまけ", "omake", "bonus", "体験版", "サンプル", "無料", "ダウンロード", "dl版", "セット", "中文版", "日本語版", "中文化", "汉化", "漢化", "簡体", "简体", "繁體", "繁体", "バイノーラル", "asmr", "r18", "r-18")
        fun possible(value: String) = markers.none { value.lowercase().contains(it) } && code(value) == null && !Regex("(?i)^($performerLabel|$circleLabel)\\s*[:：.．]").containsMatchIn(value)
        val trimmed = name.trim()
        val circle = labelled(circleLabel).firstOrNull()?.trim() ?: segments.firstOrNull()?.takeIf { possible(it) && trimmed.firstOrNull()?.let { c -> c in openers } == true }
        val performerValues = labelled(performerLabel).ifEmpty { if (segments.size > 1 && trimmed.lastOrNull()?.let { c -> c in closers } == true && possible(segments.last())) listOf(segments.last()) else emptyList() }
        val performers = performerValues.flatMap { it.split(Regex("[、,，/／＆&;；]")) }.map(String::trim).filter(String::isNotEmpty).distinct()
        val clean = codePattern.replace(title.toString(), " ").replace(Regex("\\s{2,}"), " ").trim { it.isWhitespace() || it in "-_—・、,，.。!！:：~～" }
        return FolderMetadata(clean.ifBlank { name }, code(name), circle, performers)
    }
    fun naturalCompare(a: String, b: String): Int {
        val left = Regex("[0-9]+|[^0-9]+").findAll(a.lowercase()).map { it.value }.toList()
        val right = Regex("[0-9]+|[^0-9]+").findAll(b.lowercase()).map { it.value }.toList()
        left.zip(right).forEach { (x, y) ->
            val comparison = if (x.first().isDigit() && y.first().isDigit()) {
                val sx = x.trimStart('0').ifBlank { "0" }; val sy = y.trimStart('0').ifBlank { "0" }
                sx.length.compareTo(sy.length).takeIf { it != 0 } ?: sx.compareTo(sy).takeIf { it != 0 } ?: x.length.compareTo(y.length)
            } else x.compareTo(y)
            if (comparison != 0) return comparison
        }
        return left.size.compareTo(right.size).takeIf { it != 0 } ?: a.compareTo(b)
    }
    fun title(filename: String): String {
        val base = filename.substringBeforeLast('.')
        val patterns = listOf("^\\s*\\d{1,3}\\s*[.\\-_)]\\s*", "^\\s*[Tt]rack\\s*\\d{1,3}\\s*[.\\-_:]\\s*", "^\\s*\\d{1,3}\\s+")
        return patterns.firstNotNullOfOrNull { Regex(it).find(base)?.let { match -> base.drop(match.value.length).trim() } } ?: base.trim()
    }
    fun trackNumber(filename: String): Int? {
        val base = filename.substringBeforeLast('.')
        return listOf("^\\s*(\\d{1,3})\\s*[.\\-_)]", "^\\s*(?:[Tt]rack|[Tt]r)\\s*[.\\-_ ]?\\s*(\\d{1,3})", "^\\s*(\\d{1,3})\\s+", "^\\s*(\\d{1,3})\\s*$")
            .firstNotNullOfOrNull { Regex(it).find(base)?.groupValues?.get(1)?.toIntOrNull() }
    }
    fun category(path: String): String {
        val name = path.lowercase(); fun has(vararg terms: String) = terms.any(name::contains)
        if (has("ボイスメッセージ", "voice_message", "voicemessage", "ボイスmsg", "音声メッセージ", "语音消息", "語音訊息")) return "voiceMessage"
        if (has("フリートーク", "freetalk", "free_talk", "座談", "ざつだん", "雑談", "トークパート", "闲聊", "閒聊")) return "talk"
        if (name.split('/').any { it.trim() in listOf("se", "sfx", "bgm", "se素材", "効果音", "效果音", "ジングル", "jingle", "soundeffect", "sound_effect", "sound effects") || it.contains("効果音") || it.contains("效果音") }) return "soundEffect"
        if (has("特典", "おまけ", "omake", "bonus", "後日談", "后日谈", "アフター", "afterstory", "after_story", "限定", "早期購入")) return "bonus"
        return "main"
    }
    private fun mainOrBonus(name: String) = listOf("本編", "本编", "main", "本篇", "特典", "おまけ", "omake", "bonus", "限定").any(name.lowercase()::contains) || name.lowercase().startsWith("tr")
    fun groups(preview: ImportPreview, grouping: ImportGrouping): Map<String, List<ImportCandidate>> {
        val media = preview.candidates.filter { it.type in ImportCoordinator.mediaTypes }.sortedWith { a, b -> naturalCompare(a.relativePath, b.relativePath) }
        if (grouping == ImportGrouping.EACH_FILE) return media.associate { it.relativePath to listOf(it) }
        if (grouping == ImportGrouping.WHOLE_FOLDER) return mapOf("" to media)
        val children = media.filter { '/' in it.relativePath }.groupBy { it.relativePath.substringBefore('/') }
        if (grouping == ImportGrouping.SUBFOLDERS) return children
        return if (media.any { '/' !in it.relativePath } || preview.candidates.any { '/' !in it.relativePath && it.name.lowercase().startsWith("readme") } || children.keys.any(::mainOrBonus)) mapOf("" to media)
        else children.ifEmpty { mapOf("" to media) }
    }
    private fun normalized(value: String) = Normalizer.normalize(value, Normalizer.Form.NFC).lowercase()
    fun companionStem(candidate: ImportCandidate): String {
        val base = candidate.name.substringBeforeLast('.')
        return if (base.substringAfterLast('.').lowercase() in languages) base.substringBeforeLast('.') else base
    }
    fun companions(media: ImportCandidate, files: List<ImportCandidate>): List<ImportCandidate> {
        val directory = media.relativePath.substringBeforeLast('/', "")
        val siblings = files.filter { it.relativePath.substringBeforeLast('/', "") == directory }
        val recordings = siblings.filter { it.type in ImportCoordinator.mediaTypes }
        val owners = mutableMapOf<String, MutableSet<String>>()
        recordings.forEach { item -> listOf(item.name, item.name.substringBeforeLast('.')).forEach { owners.getOrPut(normalized(it)) { mutableSetOf() }.add(item.relativePath) } }
        return siblings.filter { item ->
            if (item.type in ImportCoordinator.mediaTypes) item.relativePath == media.relativePath
            else if (item.type !in ImportCoordinator.attachmentTypes) false
            else {
                val rawStem = item.name.substringBeforeLast('.'); val stem = companionStem(item)
                val owner = owners[normalized(rawStem)] ?: owners[normalized(stem)]
                if (owner != null) media.relativePath in owner
                else if (stem.substringAfterLast('.').lowercase() in ImportCoordinator.mediaTypes) false
                else recordings.size == 1 || (item.type in ImportCoordinator.imageTypes && rawStem.lowercase() in listOf("cover", "folder", "jacket", "front", "封面", "表紙", "表纸"))
            }
        }
    }
    // Build 41/42: only pure codec directory names and file extensions can be
    // encoding mirrors. Content paths, punctuation, case and SE markers identify
    // distinct recordings even when their final basenames match.
    fun logicalTrackKey(item: ImportCandidate, workRoot: String = ""): String {
        val relative = item.relativePath.removePrefix(workRoot.takeIf { it.isNotEmpty() }?.plus("/") ?: "")
        val directories = relative.split('/').dropLast(1).filter { it.lowercase() !in ImportCoordinator.audioTypes }
        return (directories + item.name.substringBeforeLast('.')).joinToString("/") { Normalizer.normalize(it, Normalizer.Form.NFC) }
    }
    fun chosenVariants(files: List<ImportCandidate>, workRoot: String = "", separateFormats: Boolean = true,
                       automaticRootClassification: Boolean = false): List<ImportCandidate> = files.groupBy { item ->
        logicalTrackKey(item, workRoot) to item.type.takeIf { separateFormats }
    }.values.map { variants -> variants.sortedWith { a, b -> naturalCompare(a.relativePath, b.relativePath) }.maxBy { item ->
        val path = item.relativePath.removePrefix(workRoot.takeIf { it.isNotEmpty() }?.plus("/") ?: "").lowercase()
        val effects = !listOf("seなし", "se無し").any(path::contains) && listOf("seあり", "se付き", "se有り").any(path::contains)
        (if (effects) 100 else 0) + (if (item.type in setOf("wav", "flac", "aiff", "aif", "alac", "ape", "wv", "dsf", "dff")) 50 else 0) +
            ((item.size ?: 0) / 20_000_000).coerceAtMost(40).toInt()
    } }.sortedWith { a, b ->
        fun relative(item: ImportCandidate) = if (automaticRootClassification && workRoot.isEmpty()) item.name else item.relativePath.removePrefix(workRoot.takeIf { it.isNotEmpty() }?.plus("/") ?: "")
        val categories = categoryOrder.indexOf(category(relative(a))).compareTo(categoryOrder.indexOf(category(relative(b))))
        val aNumber = trackNumber(a.name); val bNumber = trackNumber(b.name)
        val numbers = when { aNumber != null && bNumber != null -> aNumber.compareTo(bNumber); aNumber != null -> -1; bNumber != null -> 1; else -> 0 }
        categories.takeIf { it != 0 } ?: numbers.takeIf { it != 0 } ?: naturalCompare(a.name, b.name).takeIf { it != 0 } ?: naturalCompare(a.relativePath, b.relativePath)
    }
    fun cover(files: List<ImportCandidate>): ImportCandidate? {
        val images = files.filter { it.type in ImportCoordinator.imageTypes && (it.size ?: 4096) >= 4096 }
        val preferred = images.filter { file -> listOf("cover", "folder", "jacket", "package", "キービジュアル", "keyvisual", "ジャケット", "パッケージ", "表紙", "表纸", "main").any(file.name.lowercase()::contains) }.ifEmpty { images }
        return preferred.sortedWith { a, b -> (b.size ?: 0).compareTo(a.size ?: 0).takeIf { it != 0 } ?: naturalCompare(a.relativePath, b.relativePath) }.firstOrNull()
    }
}
