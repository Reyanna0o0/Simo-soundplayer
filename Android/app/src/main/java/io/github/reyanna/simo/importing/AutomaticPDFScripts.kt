package io.github.reyanna.simo.importing

import io.github.reyanna.simo.core.*
import io.github.reyanna.simo.data.TrackRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/** Automatic imports require evidence of recording ownership; uncertain files remain attachments. */
object AutomaticPDFScripts {
    val supported = setOf("pdf", "txt", "md", "markdown")
    private val notices = listOf("readme", "read me", "お読み", "利用規約", "注意事項", "使用说明", "使用說明", "版权声明", "著作権", "license", "credits", "staff")
    const val MAXIMUM_BYTES = 64L * 1024 * 1024
    data class Document(val relativePath: String, val assignments: List<ScriptImportAssignment>, val edition: ScriptEdition)
    data class Result(val documents: List<Document>, val forReview: Set<String>, val reasons: Map<String, String>)

    suspend fun read(inputs: List<ImportCandidate>, tracks: List<TrackRecord>, workRoot: String = "",
                     load: suspend (ImportCandidate, List<TrackRecord>) -> ScriptDraft): Result {
        val reasons = linkedMapOf<String, String>(); val review = linkedSetOf<String>(); val documents = mutableListOf<Document>()
        val audio = tracks.filterNot { it.isVideo }
        for (input in inputs.filter { it.type.lowercase() in supported }.sortedWith { a, b -> MediaImportRules.naturalCompare(a.relativePath, b.relativePath) }) {
            currentCoroutineContext().ensureActive()
            val relative = input.relativePath; val name = input.name.lowercase()
            if (notices.any { it in name }) { reasons[relative] = "说明文件保留为附件，不自动配对。"; continue }
            val scriptName = listOf("台本", "脚本", "script", "シナリオ", "台词", "台詞", "セリフ", "翻译", "翻譯", "翻訳", "译文", "譯文", "translation", "劇本", "剧本").any(relative.lowercase()::contains)
            val stem = WorkScriptMatching.recordingStem(name, true)
            val namedTrack = (WorkScriptMatching.singleTrackNumber(name) != null &&
                ScriptSectioner.parseMarker(name.substringBeforeLast('.')) != null) ||
                (input.type.lowercase() != "pdf" && stem.isNotEmpty() && audio.any { WorkScriptMatching.recordingStem(it.fileName, false) == stem })
            if (!scriptName && listOf("小说", "小説", "漫畫", "漫画", "novel", "artbook").any(relative.lowercase()::contains)) {
                reasons[relative] = "文件名标为小说或画册，保留在作品附件中。"; continue
            }
            if ((input.size ?: 0) > MAXIMUM_BYTES) {
                reasons[relative] = "文件超过 64 MB，可手动打开并分配。"; if (scriptName) review += relative; continue
            }
            try {
                val draft = load(input, scope(audio, relative, workRoot))
                val musical = Regex("(?im)^\\s*[■●◆★☆◎▶►※▽▼\\-—–\\s]*(track|tr|トラック|とらっく)\\s*[.．]?\\s*[0-9０-９]{1,3}").containsMatchIn(draft.document.text)
                if (!scriptName && !musical && !namedTrack) {
                    reasons[relative] = "文件名和正文都没有明确的台本或音轨标记。"; continue
                }
                val sections = ScriptImportPlan.bodySections(draft.sections)
                if (sections.isEmpty() || !(scriptName || namedTrack || sections.any { it.trackNumber != null })) {
                    reasons[relative] = "没有读到可分配的台词。"; if (scriptName) review += relative; continue
                }
                val assignments = draft.suggestedAssignments
                assignments.firstOrNull { it.trackId == null }?.let { review += relative; reasons[relative] = it.explanation + "。" }
                val matches = assignments.filter { it.trackId != null }
                if (matches.isNotEmpty()) {
                    val digest = requireNotNull(draft.sourceDigest) { "无法核对台本来源内容。" }
                    documents += Document(relative, matches, ScriptEdition(relative, digest, sections.mapNotNull { it.trackNumber }.toSet()))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                reasons[relative] = failure.message ?: "无法读取台本。"; if (scriptName) review += relative
            }
        }
        val editions = mutableMapOf<Long, MutableList<ScriptEdition>>()
        documents.forEach { document -> document.assignments.forEach { assignment -> editions.getOrPut(assignment.trackId!!) { mutableListOf() } += document.edition } }
        val selected = editions.mapValues { ScriptEdition.selection(it.value) }
        val safe = documents.mapNotNull { document ->
            val assignments = document.assignments.filter { assignment ->
                val paths = selected[assignment.trackId].orEmpty()
                if (paths.isEmpty()) { review += document.relativePath; reasons[document.relativePath] = "多份不同的台本指向同一条音轨，需手动确认。" }
                else if (document.relativePath !in paths) reasons.putIfAbsent(document.relativePath, "这份台本有内容相同的副本，已合并处理。")
                document.relativePath in paths
            }
            document.copy(assignments = assignments).takeIf { assignments.isNotEmpty() }
        }.sortedWith { a, b -> a.edition.preference.compareTo(b.edition.preference).takeIf { it != 0 } ?: MediaImportRules.naturalCompare(a.relativePath, b.relativePath) }
        return Result(safe, review, reasons)
    }

    internal fun scope(tracks: List<TrackRecord>, path: String, workRoot: String): List<TrackRecord> {
        var directory = path.substringBeforeLast('/', ""); var candidates = tracks
        while (directory.isNotEmpty() && directory != workRoot && (workRoot.isEmpty() || directory.startsWith("$workRoot/"))) {
            val local = tracks.filter { (it.relativePath ?: it.filePath).startsWith("$directory/") }
            if (local.isNotEmpty()) { candidates = local; break }
            directory = directory.substringBeforeLast('/', "")
        }
        candidates = ScriptRecordings.scope(candidates, if (workRoot.isEmpty()) path else path.removePrefix("$workRoot/"))
        val name = File(path).name.lowercase()
        if (listOf("後日談", "后日谈", "後日譚").none(name::contains) && listOf("mainstory", "main_story", "本編", "本篇", "正篇", "正片").any(name::contains))
            return candidates.filter { MediaImportRules.category(it.relativePath ?: it.fileName) == "main" }
        return candidates
    }
}

/** Only byte-identical copies or demonstrably distinct language editions can share a recording. */
data class ScriptEdition(val path: String, val digest: String, val tracks: Set<Int>) {
    private val parent get() = path.substringBeforeLast('/', "")
    private val name get() = path.substringAfterLast('/').lowercase()
    private val language get() = markers.indices.filter { index -> markers[index].any(name::contains) || parent.substringAfterLast('/').lowercase() in markers[index] }.singleOrNull()
    val preference get() = language ?: Int.MAX_VALUE
    private val translationShelf get() = parent.substringAfterLast('/').lowercase() in setOf("language", "languages", "translation", "translations", "译本", "譯本", "翻译", "翻譯", "翻訳")
    private val neutralPath get() = language?.let { markers[it].fold(path.lowercase()) { value, marker -> value.replace(marker, "") } } ?: path.lowercase()
    companion object {
        private val markers = listOf(
            listOf("簡体中文", "简体中文", "簡體中文", "簡体字", "簡體字", "简体字", "簡体", "简体", "簡體", "簡中", "简中", "zh-cn", "zh-hans", "simplified chinese"),
            listOf("繁體中文", "繁体中文", "繁體字", "繁体字", "繁体", "繁體", "繁中", "zh-tw", "zh-hant", "traditional chinese"),
            listOf("日本語", "日本语", "日文", "日语", "日語", "japanese"), listOf("english", "英語", "英语", "英文"),
            listOf("韓国語", "韓國語", "韩国语", "韓語", "韩语", "韓文", "韩文", "korean", "한국어"))
        fun selection(candidates: List<ScriptEdition>): Set<String> {
            val editions = candidates.groupBy { it.digest }.values.map { copies -> copies.minWithOrNull(compareBy<ScriptEdition> { it.preference }.thenByDescending { it.translationShelf }.thenBy { it.path })!! }
            if (editions.size <= 1) return editions.map { it.path }.toSet()
            if (editions.mapNotNull { it.language }.toSet().size != editions.size) return emptySet()
            val pairedNames = editions.map { it.neutralPath }.toSet().size == 1
            val sharedShelf = editions.all { it.translationShelf } && editions.map { it.parent }.toSet().size == 1 && editions.map { it.tracks }.toSet().size == 1
            return if (pairedNames || sharedShelf) editions.map { it.path }.toSet() else emptySet()
        }
    }
}
