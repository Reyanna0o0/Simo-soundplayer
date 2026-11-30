package io.github.reyanna.simo.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.reyanna.simo.core.SubtitleExporter
import io.github.reyanna.simo.core.SubtitleFormat
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.playback.PlaybackSnapshot
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.screens.*
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

internal object SubtitleExportFiles {
    fun name(base: String, format: SubtitleFormat): String = base.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trim('.').take(100).ifBlank { "subtitles" } + "." + format.extension
    fun content(cues: List<SubtitleCue>, format: SubtitleFormat): String = if (format == SubtitleFormat.TEXT)
        cues.joinToString("\n\n", postfix = "\n") { (it.speaker?.takeIf(String::isNotBlank)?.let { name -> "$name：" } ?: "") + it.displayText }
        else SubtitleExporter.export(cues, format)
    suspend fun share(context: Context, base: String, cues: List<SubtitleCue>, format: SubtitleFormat, chooserTitle: String) {
        val output = withContext(Dispatchers.IO) {
            val directory = File(context.cacheDir, "exports/subtitles/${UUID.randomUUID()}")
            check(directory.mkdirs())
            File(directory, name(base, format)).also { it.writeText(content(cues, format), Charsets.UTF_8) }
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", output)
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), chooserTitle))
    }
    suspend fun prepareDocument(context: Context, base: String, cues: List<SubtitleCue>, format: SubtitleFormat, onPrepared: (File) -> Unit = {}): File = withContext(Dispatchers.IO) {
        val folder = File(context.cacheDir, "exports/subtitle-document-${UUID.randomUUID()}")
        check(folder.mkdirs())
        try { File(folder, name(base, format)).also { it.writeText(content(cues, format), Charsets.UTF_8); onPrepared(it) } }
        catch (failure: Throwable) { folder.deleteRecursively(); throw failure }
    }
    /** The picker result belongs to this frozen file, regardless of subsequent playback changes. */
    suspend fun finishDocument(context: Context, pendingPath: String, destination: android.net.Uri?) = withContext(NonCancellable + Dispatchers.IO) {
        val input = File(pendingPath)
        require(input.canonicalFile.parentFile?.parentFile == File(context.cacheDir, "exports").canonicalFile && input.parentFile!!.name.startsWith("subtitle-document-")) { "导出内容已失效，请重新选择。" }
        try {
            if (destination != null) {
                require(input.isFile) { "导出内容已失效，请重新选择。" }
                context.contentResolver.openOutputStream(destination)?.use { output -> input.inputStream().use { it.copyTo(output) } } ?: error("无法写入导出文件。")
            }
        } finally { input.delete(); input.parentFile?.delete() }
    }
}

internal data class SubtitleDocumentExportAction(val busy: Boolean, val start: (String, List<SubtitleCue>, SubtitleFormat) -> Unit)
@Composable
internal fun rememberSubtitleDocumentExport(onError: (String) -> Unit): SubtitleDocumentExportAction {
    val context = LocalContext.current; val scope = rememberCoroutineScope(); val text = LocalStrings.current
    val latestError by rememberUpdatedState(onError)
    var pendingPath by rememberSaveable { mutableStateOf<String?>(null) }
    var preparing by remember { mutableStateOf(false) }; var writing by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { destination ->
        val path = pendingPath
        if (path == null) { if (destination != null) latestError(text.text("导出内容已失效，请重新选择。")) }
        else {
            writing = true; pendingPath = null
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try { SubtitleExportFiles.finishDocument(context, path, destination) }
                catch (failure: Exception) { latestError(text.text(failure.localizedMessage.orEmpty())) }
                finally { writing = false }
            }
        }
    }
    val busy = preparing || writing || pendingPath != null
    return SubtitleDocumentExportAction(busy) { base, cues, format ->
        if (!preparing && !writing && pendingPath == null) {
            preparing = true
            val snapshot = cues.toList()
            scope.launch {
                var prepared: File? = null
                try {
                    SubtitleExportFiles.prepareDocument(context, base, snapshot, format) { prepared = it }
                    val ready = requireNotNull(prepared)
                    ensureActive(); pendingPath = ready.absolutePath; picker.launch(ready.name); prepared = null
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { pendingPath = null; latestError(text.text(failure.localizedMessage.orEmpty())) }
                finally { withContext(NonCancellable + Dispatchers.IO) { prepared?.let { it.delete(); it.parentFile?.delete() } }; preparing = false }
            }
        }
    }
}

/** Saved clips export their immutable snapshot, never the source track's current edited version. */
@Composable
internal fun ClipSubtitleExportScreen(repository: SimoRepository, playback: PlaybackSnapshot, onBack: () -> Unit, onError: (String) -> Unit) {
    val item = remember { requireNotNull(playback.current) }
    val clip = item.mediaRef as MediaRef.Clip
    val text = LocalStrings.current; val context = LocalContext.current; val scope = rememberCoroutineScope()
    var cues by remember { mutableStateOf<List<SubtitleCue>?>(null) }
    var format by remember { mutableStateOf(SubtitleFormat.TEXT) }
    var busy by remember { mutableStateOf(false) }
    val documentExport = rememberSubtitleDocumentExport(onError)
    val current = item.mediaRef == playback.current?.mediaRef
    LaunchedEffect(clip.id) {
        try { cues = repository.clipSubtitles(clip.id)?.cues.orEmpty() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { onError(failure.localizedMessage.orEmpty()) }
    }
    fun run(block: suspend () -> Unit) {
        if (busy || !current) return
        busy = true
        scope.launch { try { block() } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { onError(failure.localizedMessage.orEmpty()) } finally { busy = false } }
    }
    val occupied = busy || documentExport.busy
    val available = !occupied && current && !cues.isNullOrEmpty() && (format == SubtitleFormat.TEXT || cues.orEmpty().any { it.hasTiming })
    SimoSheetDismissGuard(!occupied)
    SimoPage { Column(Modifier.fillMaxSize()) {
        NavigationBar(text.text("导出摘选字幕"), { if (!occupied) onBack() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SimoText(item.trackTitle)
            SimoText(text.text("摘选保留自己的字幕副本，导出不会修改原音轨字幕。"))
            if (!current) SimoText(text.text("播放曲目已切换，请关闭后重新打开字幕版本。"))
            if (cues?.isEmpty() == true) SimoText(text.text("还没有字幕来源"))
            listOf(SubtitleFormat.TEXT, SubtitleFormat.SRT, SubtitleFormat.VTT, SubtitleFormat.ASS).forEach { option ->
                ChoiceRow(option.extension.uppercase(), format == option) { if (!occupied) format = option }
            }
            SimoPillButton(text.text("保存到文件"), { val currentCues = cues.orEmpty(); val selected = format
                documentExport.start(item.trackTitle, currentCues, selected)
            }, enabled = available)
            SimoPillButton(text.text("分享导出文件"), { val currentCues = cues.orEmpty(); val selected = format
                run { SubtitleExportFiles.share(context, item.trackTitle, currentCues, selected, text.text("分享")) }
            }, enabled = available)
        }
    } }
}
