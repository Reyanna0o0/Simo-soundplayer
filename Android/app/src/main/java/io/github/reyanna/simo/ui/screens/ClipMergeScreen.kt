package io.github.reyanna.simo.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.mediaexport.*
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Select/order first, export second, commit a complete file and its subtitle snapshot last. */
@Composable
fun ClipMergeScreen(repository: SimoRepository, library: LibrarySnapshot, ids: List<Long>, onBack: () -> Unit, onError: (String) -> Unit) {
    val text = LocalStrings.current
    val context = LocalContext.current
    val exporter = remember { LocalAudioExporter(context) }
    val scope = rememberCoroutineScope()
    var ordered by remember(ids) { mutableStateOf(ids.distinct()) }
    var title by remember { mutableStateOf("") }
    var format by remember { mutableStateOf(ExportFormat.MP3) }
    val entries = ordered.mapNotNull { id -> library.playlistEntries.firstOrNull { it.id == id && it.isClip } }
    val groups = library.playlistGroups.filter { it.isClips }
    var groupId by remember(ids) { mutableStateOf(entries.firstOrNull()?.groupId ?: groups.firstOrNull()?.id) }
    var selectingGroup by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var committing by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<ExportProgress?>(null) }
    val reported = remember { AtomicReference<ExportProgress?>(null) }
    var waveforms by remember { mutableStateOf<Map<Long, WaveformResult>>(emptyMap()) }
    var waveformErrors by remember { mutableStateOf<Map<Long, String>>(emptyMap()) }
    val busy = job != null
    SimoSheetDismissGuard(!busy)
    BackHandler(busy) { if (!committing) job?.cancel() }
    LaunchedEffect(ids, library.revision) {
        for (id in ids.distinct()) {
            if (id in waveforms) continue
            val entry = library.playlistEntries.firstOrNull { it.id == id && it.isClip } ?: continue
            try {
                val file = requireSavedClip(repository, entry)
                val result = exporter.waveform(Uri.fromFile(file), bins = 160)
                waveforms = waveforms + (id to result)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { waveformErrors = waveformErrors + (id to (e.message ?: e.toString())) }
        }
    }
    LaunchedEffect(busy) { while (busy) { progress = reported.get(); delay(100) } }
    fun merge() {
        if (busy || entries.size < 2 || entries.size != ordered.size || title.isBlank() || groupId == null) return
        val requestedIds = ordered.toList(); val requestedTitle = title.trim(); val targetGroup = groupId!!; val requestedFormat = format
        reported.set(null); progress = null
        job = scope.launch {
            var output: File? = null
            var committed = false
            try {
                val current = repository.snapshot()
                val selected = requestedIds.map { id -> current.playlistEntries.firstOrNull { it.id == id && it.isClip } ?: error(text.text("条目已不存在。")) }
                val segments = selected.map { entry ->
                    val file = requireSavedClip(repository, entry)
                    AudioSegment(Uri.fromFile(file), subtitles = repository.clipSubtitles(entry.id)?.cues)
                }
                val filename = "${UUID.randomUUID()}.${requestedFormat.extension}"
                output = File(repository.clipsDirectory, filename)
                val result = exporter.mergeClips(segments, output, requestedFormat) { reported.set(it) }
                currentCoroutineContext().ensureActive()
                // Cancellation may clean an uncommitted file, never a file already referenced by the DB.
                committing = true
                withContext(NonCancellable) {
                    repository.saveMergedClip(targetGroup, requestedTitle, selected.map { it.workTitle }.distinct().joinToString(" · "),
                        result.durationMs, filename, selected.firstOrNull()?.workId, result.subtitleSnapshot)
                    committed = true
                }
                onBack()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { onError(e.message ?: e.toString()) }
            finally {
                if (!committed) withContext(NonCancellable + Dispatchers.IO) { output?.takeIf { it.exists() }?.delete() }
                committing = false; job = null
            }
        }
    }
    SimoPage { Column {
        NavigationBar(text.text("拼接摘选"), { if (!busy) onBack() })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SimoField(title, { if (!busy) title = it }, text.text("名称"))
            SimoGroupedCard { SimoActionRow(text.text("保存到"), subtitle = groups.firstOrNull { it.id == groupId }?.name, onClick = { if (!busy) selectingGroup = true }) }
            FormatSelector(format, !busy) { format = it }
            SimoText(text.text("拼接顺序"), style = SimoTheme.typography.headline)
            entries.forEachIndexed { index, entry ->
                SimoGroupedCard {
                    @Composable fun ReorderButtons() {
                        Row {
                            if (index > 0) SymbolButton(Icons.Outlined.ArrowUpward, text.text("上移")) { if (!busy) ordered = ordered.toMutableList().apply { add(index - 1, removeAt(index)) } }
                            if (index < entries.lastIndex) SymbolButton(Icons.Outlined.ArrowDownward, text.text("下移")) { if (!busy) ordered = ordered.toMutableList().apply { add(index + 1, removeAt(index)) } }
                            SymbolButton(Icons.Outlined.Close, text.text("移除")) { if (!busy) ordered = ordered - entry.id }
                        }
                    }
                    if (SimoDynamicType.isAccessibility) {
                        SimoActionRow("${index + 1}. ${entry.title}", subtitle = entry.workTitle)
                        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp), contentAlignment = Alignment.CenterEnd) { ReorderButtons() }
                    } else SimoActionRow("${index + 1}. ${entry.title}", subtitle = entry.workTitle, trailing = { ReorderButtons() })
                    waveforms[entry.id]?.let { RealWaveform(it, Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 12.dp)); SimoText(clockDuration(it.durationMs), Modifier.padding(12.dp), style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary) }
                        ?: SimoText(waveformErrors[entry.id] ?: text.text("正在读取波形…"), Modifier.padding(12.dp), style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary)
                }
            }
            if (ordered.size != entries.size) SimoText(text.text("部分摘选已不存在，请重新选择。"), color = SimoTheme.colors.iconTint)
            if (busy) {
                ExportProgressView(progress, committing)
                SimoPillButton(text.text("取消转换"), { job?.cancel() }, enabled = !committing)
            } else SimoPillButton(text.text("合并（%lld）", entries.size), ::merge, enabled = entries.size >= 2 && ordered.size == entries.size && title.isNotBlank() && groupId != null)
            SimoText(text.text("拼接会保存新的音频和字幕快照，原摘选保持不变。"), color = SimoTheme.colors.secondary, style = SimoTheme.typography.footnote)
        }
    } }
    if (selectingGroup) SimoChoiceDialog(text.text("保存到"), { selectingGroup = false }) {
        groups.forEach { group -> ChoiceRow(group.name, group.id == groupId) { groupId = group.id; selectingGroup = false } }
    }
}

/** Export an existing clip or a complete local library track; never invent a network cache. */
@Composable
fun WholeAudioExportScreen(repository: SimoRepository, library: LibrarySnapshot, entryId: Long,
    onBack: () -> Unit, onError: (String) -> Unit) {
    val context = LocalContext.current
    val text = LocalStrings.current
    val scope = rememberCoroutineScope()
    val exporter = remember { LocalAudioExporter(context) }
    val entry = library.playlistEntries.firstOrNull { it.id == entryId }
    var format by remember { mutableStateOf(ExportFormat.MP3) }
    var media by remember { mutableStateOf<QueueItem?>(null) }
    var waveform by remember { mutableStateOf<WaveformResult?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf<ExportProgress?>(null) }
    val reported = remember { AtomicReference<ExportProgress?>(null) }
    val busy = job != null
    SimoSheetDismissGuard(!busy)
    BackHandler(busy) { job?.cancel() }
    LaunchedEffect(entryId, library.revision) {
        try {
            val ref = entry?.mediaRef ?: error(text.text("条目已不存在。"))
            val item = repository.queueItems(listOf(ref)).first()
            val uri = Uri.parse(item.uri ?: error(text.text("音频文件不可用。")))
            require(uri.scheme in listOf("file", "content")) { text.text("需要完整的本地音频文件才能摘选或导出。") }
            media = item; waveform = exporter.waveform(uri, bins = 240)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failure = e.message ?: e.toString() }
    }
    LaunchedEffect(busy) { while (busy) { progress = reported.get(); delay(100) } }
    fun export() {
        val item = media ?: return
        if (busy) return
        val requestedFormat = format
        job = scope.launch {
            var file: File? = null
            var shared = false
            try {
                val root = File(context.cacheDir, "exports").apply { check(mkdirs() || isDirectory) }
                file = File(root, "simo-${UUID.randomUUID()}.${requestedFormat.extension}")
                val result = exporter.mergeClips(listOf(AudioSegment(Uri.parse(item.uri))), file, requestedFormat) { reported.set(it) }
                currentCoroutineContext().ensureActive()
                val uri = FileProvider.getUriForFile(context, context.packageName + ".files", result.file)
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(result.format.mimeType).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), text.text("导出音频")))
                shared = true
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { onError(e.message ?: e.toString()) }
            finally { if (!shared) withContext(NonCancellable + Dispatchers.IO) { file?.delete() }; job = null }
        }
    }
    SimoPage { Column {
        NavigationBar(text.text("导出音频"), { if (!busy) onBack() })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SimoText(entry?.title.orEmpty(), style = SimoTheme.typography.headline)
            FormatSelector(format, !busy) { format = it }
            waveform?.let { RealWaveform(it, Modifier.fillMaxWidth().height(100.dp)); SimoText(clockDuration(it.durationMs), style = SimoTheme.typography.caption) }
            failure?.let { SimoText(it, color = SimoTheme.colors.iconTint) }
            if (busy) { ExportProgressView(progress); SimoPillButton(text.text("取消转换"), { job?.cancel() }) }
            else SimoPillButton(text.text("导出 %@…", format.name), ::export, enabled = media != null)
            SimoText(text.text("导出新的音频副本，保留原摘选。"), color = SimoTheme.colors.secondary, style = SimoTheme.typography.footnote)
        }
    } }
}

@Composable
private fun FormatSelector(format: ExportFormat, enabled: Boolean, onSelect: (ExportFormat) -> Unit) {
    SegmentedChoices(ExportFormat.entries.map { it.name to it.name }, format.name) { if (enabled) onSelect(ExportFormat.valueOf(it)) }
}

@Composable
fun RealWaveform(waveform: WaveformResult, modifier: Modifier = Modifier) {
    val ink = SimoTheme.colors.iconTint
    Canvas(modifier) {
        if (waveform.peaks.isEmpty()) return@Canvas
        val step = size.width / waveform.peaks.size
        waveform.peaks.forEachIndexed { index, peak ->
            val half = peak.coerceIn(0f, 1f) * size.height / 2f
            drawLine(ink, Offset((index + .5f) * step, size.height / 2f - maxOf(1f, half)), Offset((index + .5f) * step, size.height / 2f + maxOf(1f, half)), strokeWidth = maxOf(1f, step * .7f), cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun ExportProgressView(progress: ExportProgress?, committing: Boolean = false) {
    val text = LocalStrings.current
    val fraction = progress?.let { if (it.totalMs != null && it.totalMs > 0) it.completedMs.toFloat() / it.totalMs else it.segmentIndex.toFloat() / it.segmentCount.coerceAtLeast(1) }?.coerceIn(0f, 1f) ?: 0f
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SimoText(text.text(if (committing) "正在保存…" else "正在转换…"), style = SimoTheme.typography.footnote)
        Box(Modifier.fillMaxWidth().height(3.dp).background(SimoTheme.colors.separator)) { Box(Modifier.fillMaxWidth(if (committing) 1f else fraction).fillMaxHeight().background(SimoTheme.colors.iconTint)) }
        progress?.let { SimoText("${clockDuration(it.completedMs)} · ${it.segmentIndex.coerceAtMost(it.segmentCount)} / ${it.segmentCount}", style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary) }
    }
}

private fun requireSavedClip(repository: SimoRepository, entry: PlaylistEntry): File {
    val file = File(repository.clipsDirectory, entry.clipFilename ?: error("Missing clip filename"))
    require(file.canonicalPath.startsWith(repository.clipsDirectory.canonicalPath + File.separator) && file.isFile) { "摘选文件已不存在。" }
    return file
}
