package io.github.reyanna.simo.importing

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import io.github.reyanna.simo.core.*
import io.github.reyanna.simo.data.CueStatus
import io.github.reyanna.simo.data.SubtitleCue
import io.github.reyanna.simo.data.TrackRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

data class ScriptDraft(
    val name: String,
    val cues: List<SubtitleCue>,
    val document: ScriptDocument = ScriptDocument(cues.joinToString("\n") { it.text }),
    val sections: List<ScriptSection> = listOf(ScriptSection(0, lines = cues.mapIndexed { i, cue -> ScriptLine(index = i, text = cue.text,
        speaker = cue.speaker, translatedText = cue.translatedText, printedStartMs = cue.startMs.takeIf { cue.status != CueStatus.UNTIMED },
        printedEndMs = cue.endMs.takeIf { cue.status != CueStatus.UNTIMED }) })),
    val suggestedAssignments: List<ScriptImportAssignment> = emptyList(),
    val warnings: List<String> = emptyList(),
    val sourceDigest: String? = null
)

class ScriptDocumentImporter(private val context: Context) {
    suspend fun read(uris: List<Uri>, tracks: List<TrackRecord> = emptyList()): List<ScriptDraft> =
        readSources(uris.map { it to null }, tracks)

    /** Relative source names keep similarly named PDFs in different discs independent. */
    suspend fun readNamed(uri: Uri, name: String, tracks: List<TrackRecord>, maximumBytes: Long = 256L * 1024 * 1024): ScriptDraft =
        readSources(listOf(uri to name), tracks, maximumBytes).single()

    private suspend fun readSources(sources: List<Pair<Uri, String?>>, tracks: List<TrackRecord>, maximumBytes: Long = 256L * 1024 * 1024): List<ScriptDraft> = withContext(Dispatchers.IO) {
        PDFBoxResourceLoader.init(context.applicationContext)
        val coroutine = coroutineContext
        val classifier = languageClassifier()
        sources.map { (uri, suppliedName) ->
            ensureActive()
            val name = suppliedName ?: context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                ?: uri.lastPathSegment?.substringAfterLast('/') ?: "台本"
            val extension = name.substringAfterLast('.', "txt").lowercase()
            val input = context.contentResolver.openInputStream(uri) ?: error("无法读取台本：$name")
            val draft = input.use { stream ->
                if (extension == "pdf") {
                    val directory = File(context.cacheDir, "script-import").apply { mkdirs() }
                    val source = File.createTempFile("script-", ".pdf", directory)
                    try {
                        val digest = MessageDigest.getInstance("SHA-256")
                        source.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024); var total = 0L
                            while (true) { ensureActive(); val count = stream.read(buffer); if (count < 0) break
                                total += count; require(total <= maximumBytes) { "PDF 超过 ${maximumBytes / (1024 * 1024)} MB，请手动打开或拆分后导入。" }
                                digest.update(buffer, 0, count); output.write(buffer, 0, count) }
                        }
                        val memory = MemoryUsageSetting.setupMixed(16L * 1024 * 1024, 512L * 1024 * 1024).setTempDir(directory)
                        val document = try { PDDocument.load(source, memory) } catch (_: InvalidPasswordException) { error("此 PDF 需要密码，请先解除密码后导入。") }
                        document.use { pdf ->
                            val extracted = PdfScriptExtractor { coroutine.ensureActive() }.extract(pdf)
                            require(extracted.text.isNotBlank()) { "PDF 里没有文字；扫描版 PDF 不能直接配对为台本。" }
                            fromDocument(name, extracted, tracks, classifier).copy(sourceDigest = digest.digest().joinToString("") { "%02x".format(it) })
                        }
                    } finally { source.delete() }
                } else {
                    val bytes = stream.readBounded(minOf(maximumBytes, 16L * 1024 * 1024).toInt())
                    val text = SubtitleTextDecoder.decode(bytes) ?: error("无法识别台本的文字编码。")
                    if (extension in setOf("txt", "md", "markdown") || SubtitleFormat.fromExtension(extension) == SubtitleFormat.TEXT)
                        fromDocument(name, ScriptDocument(text), tracks, classifier).copy(sourceDigest =
                            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
                    else {
                        val parsed = SubtitleParser.parse(text, extension)
                        val compatible = ScriptDraft(name, parsed.cues, document = ScriptDocument(text), warnings = parsed.warnings)
                        compatible.copy(suggestedAssignments = ScriptImportPlan.make(compatible.sections, WorkScriptMatching.candidates(name, compatible.sections, tracks)))
                    }
                }
            }
            require(draft.cues.isNotEmpty()) { "没有读到可保存的台本正文：$name" }
            draft
        }
    }

    private fun languageClassifier(): ScriptLanguageClassifier {
        val engine = context.getSystemService(TextClassificationManager::class.java)?.textClassifier
        return ScriptLanguageClassifier { text, mode ->
            // Device models can be unavailable. In that case explicit labels still work;
            // ambiguous Han-only content remains original text instead of guessed translation.
            runCatching {
                val result = engine?.detectLanguage(TextLanguage.Request.Builder(text).build()) ?: return@runCatching null
                var ja = 0.0; var zh = 0.0
                for (index in 0 until result.localeHypothesisCount) { val locale = result.getLocale(index); val confidence = result.getConfidenceScore(locale).toDouble()
                    when (locale.language) { "ja" -> ja = maxOf(ja, confidence); "zh" -> zh = maxOf(zh, confidence) }
                }
                when {
                    mode == LanguageEvidenceMode.LAYOUT && zh >= .98 && ja <= .02 -> ScriptLanguage.CHINESE
                    mode != LanguageEvidenceMode.LAYOUT && zh >= .95 && ja <= .05 -> ScriptLanguage.CHINESE
                    mode != LanguageEvidenceMode.LAYOUT && BilingualText.positiveChineseEvidence(text) && zh >= (if (mode == LanguageEvidenceMode.RELAXED) .80 else .90) && ja <= (if (mode == LanguageEvidenceMode.RELAXED) .20 else .10) -> ScriptLanguage.CHINESE
                    ja >= .90 && zh <= .10 -> ScriptLanguage.JAPANESE
                    else -> null
                }
            }.getOrNull()
        }
    }

    companion object {
        fun fromText(name: String, text: String, tracks: List<TrackRecord> = emptyList(), classifier: ScriptLanguageClassifier? = null) = fromDocument(name, ScriptDocument(text), tracks, classifier)
        fun fromDocument(name: String, document: ScriptDocument, tracks: List<TrackRecord> = emptyList(), classifier: ScriptLanguageClassifier? = null): ScriptDraft {
            val (sections, candidates) = WorkScriptMatching.interpret(document, name, tracks, classifier)
            val cues = sections.flatMap { ScriptImportPlan.cues(it) }.mapIndexed { index, cue -> cue.copy(index = index) }
            return ScriptDraft(name, cues, document, sections, ScriptImportPlan.make(ScriptImportPlan.bodySections(sections), candidates),
                buildList { if (document.lines.any { it.text.isNotBlank() && it.layout != null && !it.layout.isUsable }) add("部分 PDF 排版无法可靠判断阅读顺序，已保留原始顺序；请检查正文和分段。") })
        }
    }
}
