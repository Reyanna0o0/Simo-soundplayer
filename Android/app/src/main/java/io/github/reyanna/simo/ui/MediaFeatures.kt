@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package io.github.reyanna.simo.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.RangeSlider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import io.github.reyanna.simo.core.SubtitleTime
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.importing.*
import io.github.reyanna.simo.mediaexport.*
import io.github.reyanna.simo.playback.*
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.screens.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID

@Composable
fun AttachmentScreen(repository: SimoRepository, library: LibrarySnapshot, attachmentId: Long, onBack: () -> Unit, onError: (String) -> Unit,
    temporary:AttachmentRecord?=null, resolve:(suspend ()->String)?=null) {
    val item = temporary ?: library.attachments.firstOrNull { it.id == attachmentId }
    val context = LocalContext.current; val scope = rememberCoroutineScope(); val t = LocalStrings.current
    var uri by remember(attachmentId) { mutableStateOf<Uri?>(null) }; var readError by remember(attachmentId) { mutableStateOf<String?>(null) }
    var sharing by remember(attachmentId) { mutableStateOf(false) }
    SimoSheetDismissGuard(enabled = !sharing)
    LaunchedEffect(attachmentId) { try {
        uri = Uri.parse(resolve?.invoke() ?: repository.attachmentUri(attachmentId))
    } catch (cancelled: CancellationException) { throw cancelled } catch (e: Exception) { readError = e.message; onError(e.message.orEmpty()) } }
    val extension = item?.fileName?.substringAfterLast('.', "")?.lowercase().orEmpty()
    fun openCompatibleApp() {
        if (sharing) return
        val source = uri ?: return
        sharing = true
        scope.launch { try {
            val target = copyAttachmentForSharing(context, source, item?.fileName ?: "附件")
            val shared = FileProvider.getUriForFile(context, "${context.packageName}.files", target)
            val mime = when (extension) { "doc" -> "application/msword"; "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"; "mobi" -> "application/x-mobipocket-ebook"; "rtf" -> "application/rtf"; else -> android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream" }
            try { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(shared, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            catch (_: android.content.ActivityNotFoundException) { onError(t.text("本机没有可打开此格式的应用。请先安装兼容的阅读器，再重试。")) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (e: Exception) { onError(e.message.orEmpty()) } finally { sharing = false } }
    }
    SimoPage { Column(Modifier.fillMaxSize()) {
        NavigationBar(item?.fileName ?: t.text("附件"), { if (!sharing) onBack() }, trailing = {
            SimoPillButton(t.text("导出"), { uri?.let { source -> sharing = true; scope.launch { try {
                val target = copyAttachmentForSharing(context, source, item?.fileName ?: "附件")
                val shared = FileProvider.getUriForFile(context, "${context.packageName}.files", target)
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(context.contentResolver.getType(source) ?: "application/octet-stream").putExtra(Intent.EXTRA_STREAM, shared).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), t.text("导出")))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) { onError(e.message.orEmpty()) } finally { sharing = false } } } }, enabled = uri != null && !sharing)
        })
        when {
            readError != null -> SimoText(readError.orEmpty(), Modifier.padding(20.dp))
            uri == null -> SimoControlText(t.text("正在读取…"), Modifier.padding(20.dp))
            item?.kind == "video" || extension in io.github.reyanna.simo.core.MediaClassification.videoTypes -> AttachmentVideoPreview(uri!!, Modifier.weight(1f))
            item?.kind == "pdf" -> uri?.let { PdfDocumentView(it, repository, attachmentId, Modifier.weight(1f), onError) }
            item?.kind == "image" -> AttachmentImagePreview(uri!!, item.fileName, Modifier.weight(1f))
            extension in setOf("md", "markdown", "html", "htm", "epub", "rtf") -> AttachmentDocumentReader(uri!!, extension, attachmentId, repository, library.settings, Modifier.weight(1f), ::openCompatibleApp, sharing)
            extension in setOf("doc", "docx", "mobi") -> Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                SimoControlText(t.text("使用本机阅读器打开"), style = SimoTheme.typography.headline)
                SimoText(t.text("附件会交给本机兼容的应用打开，不会上传。"))
                SimoPillButton(t.text("打开附件"), ::openCompatibleApp, enabled = !sharing)
            }
            item?.kind=="other" && extension !in io.github.reyanna.simo.core.MediaClassification.subtitleTypes && (temporary!=null || library.settings.containsKey("networkAttachment."+attachmentId)) ->
                SimoText(t.text("无法在 App 中预览这个文件。可通过导出按钮保存。"), Modifier.padding(20.dp))
            item?.kind in setOf("text", "other") || extension == "txt" -> AttachmentTextReader(uri!!, repository, attachmentId, library.settings, Modifier.weight(1f))
            else -> SimoText(t.text("无法在 App 中预览这个文件。可通过导出按钮保存。"), Modifier.padding(20.dp))
        }
    } }
}

private suspend fun copyAttachmentForSharing(context: android.content.Context, source: Uri, fileName: String): File = withContext(Dispatchers.IO) {
    val parent = File(context.cacheDir, "exports/${UUID.randomUUID()}").apply { mkdirs() }
    val target = File(parent, fileName.substringAfterLast('/').substringAfterLast('\\').takeIf { it !in setOf("", ".", "..") } ?: "附件")
    try {
        context.contentResolver.openInputStream(source)?.use { input -> target.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) { ensureActive(); val count = input.read(buffer); if (count < 0) break
                require(parent.usableSpace > 128L * 1024 * 1024) { "空间不足，无法准备附件。" }; output.write(buffer, 0, count) }
        } } ?: error("无法读取附件。")
        target
    } catch (failure: Throwable) { target.delete(); parent.delete(); throw failure }
}

@Composable
fun OrganizeScreen(repository: SimoRepository, library: LibrarySnapshot, workId: Long, onBack: () -> Unit, onError: (String) -> Unit) {
    val work = library.works.firstOrNull { it.id == workId } ?: return
    WorkOrganizerScreen(work, library, WorkOrganizerActions(
        reorder = { expectedCategories, expected, categories, ordered -> repository.reorderWorkMedia(workId, expectedCategories, expected, categories, ordered) },
        create = { name -> repository.createWorkCategory(work.id, name); Unit },
        rename = { key, name -> repository.renameWorkCategory(work.id, key, name); Unit },
        remove = { key -> repository.removeWorkCategory(workId, key) }), onBack, onError)
}

@Composable
fun RelinkScreen(repository: SimoRepository, library: LibrarySnapshot, workId: Long, onBack: () -> Unit, onError: (String) -> Unit) {
    val work = library.works.firstOrNull { it.id == workId } ?: return
    val context = LocalContext.current; val scope = rememberCoroutineScope(); val t = LocalStrings.current
    val entries = remember(workId) { RelinkEntry.externalMedia(library.tracks.filter { it.workId == workId }, library.attachments.filter { it.workId == workId }) }
    var session by remember(workId) { mutableStateOf(RelinkSession()) }
    var saving by remember { mutableStateOf(false) }; var loadJob by remember { mutableStateOf<Job?>(null) }
    SimoSheetDismissGuard(enabled = !saving && !session.loading)
    var choosing by remember { mutableStateOf<RelinkEntry?>(null) }; var query by remember { mutableStateOf("") }
    val importer = remember { ImportCoordinator(context, repository) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) {
        val revision = UUID.randomUUID().toString()
        loadJob?.cancel(); session = session.begin(revision); choosing = null
        loadJob = scope.launch {
            try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val loaded = importer.prepareFolder(uri, work.libraryKind, forRelink = true)
                ensureActive(); session = session.complete(revision, loaded, entries)
            } catch (cancelled: CancellationException) { session = session.fail(revision); throw cancelled }
            catch (e: Exception) { if (session.accepts(revision)) { session = session.fail(revision); onError(e.message.orEmpty()) } }
        }
    } }
    val choice = choosing
    androidx.activity.compose.BackHandler(choice != null || session.loading || saving) {
        if (choice != null) choosing = null else if (!saving) { loadJob?.cancel(); onBack() }
    }
    SimoPage { Column(Modifier.fillMaxSize()) {
        if (choice != null) {
            NavigationBar(choice.title, { choosing = null })
            SimoField(query, { query = it }, t.text("搜索文件名或路径"), Modifier.padding(16.dp))
            SimoActionRow(t.text("暂不选择"), onClick = { session = session.choose(choice, null); choosing = null })
            LazyColumn(Modifier.weight(1f)) {
                val files = session.preview?.candidates.orEmpty().filter { choice.accepts(it) && (query.isBlank() || it.relativePath.contains(query, true)) }
                    .sortedWith { a, b -> MediaImportRules.naturalCompare(a.relativePath, b.relativePath) }
                items(files.size, key = { files[it].relativePath }) { index ->
                    val file = files[index]
                    val used = session.selections.any { (ref, selected) -> ref != choice.ref && selected == file.relativePath }
                    SimoActionRow(file.relativePath, subtitle = when { used -> t.text("已配对"); session.selections[choice.ref] == file.relativePath -> "✓"; else -> null },
                        onClick = if (used) null else ({ session = session.choose(choice, file.relativePath); choosing = null }))
                }
            }
        } else {
            NavigationBar(t.text("重新关联文件夹"), { if (!saving) { loadJob?.cancel(); onBack() } })
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                SimoText(work.title, Modifier.padding(16.dp))
                SimoText(t.text("核对文件后更新位置，保留曲目、字幕、摘选和收听记录。"), Modifier.padding(16.dp))
                SimoPillButton(session.preview?.title ?: t.text("选择文件夹"), { picker.launch(null) }, Modifier.padding(16.dp), !session.loading && !saving && entries.isNotEmpty())
                SimoText(t.text("只更新文件位置，不导入额外文件。此前单独添加的内部副本无需重新配对。"), Modifier.padding(16.dp))
                if (session.loading) SimoText(t.text("正在读取文件夹…"), Modifier.padding(16.dp))
                if (entries.isEmpty()) SimoText(t.text("这部作品没有需要重新关联的外部音轨或附件。"), Modifier.padding(16.dp))
                if (session.preview != null) {
                    SimoText(t.text("已配对 {#0} / {#1}", session.selections.size, entries.size), Modifier.padding(16.dp))
                    entries.forEach { entry ->
                        SimoGroupedCard(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                            SimoActionRow(entry.title, subtitle = t.text("原位置：%@", entry.relativePath), onClick = if (saving) null else ({ query = ""; choosing = entry }))
                            SimoText(session.selections[entry.ref]?.let { t.text("关联到：%@", it) } ?: t.text("请选择对应文件"), Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp))
                        }
                    }
                    SimoText(t.text("相同路径或唯一同名文件已预选，请确认它们确实是原文件。改名后的文件请点进对应条目手动选择。"), Modifier.padding(16.dp))
                }
            }
            SimoPillButton(t.text("确认关联"), { scope.launch {
                saving = true
                try {
                    check(session.ready(entries)) { "请为每个外部音轨和附件选择对应文件。" }
                    val selected = session; val preview = selected.preview!!
                    val mapped = entries.associate { entry ->
                        val file = preview.candidates.single { it.relativePath == selected.selections.getValue(entry.ref) }
                        entry.ref to RelinkLocation(file.relativePath, file.uri, file.type)
                    }
                    withContext(Dispatchers.IO) { mapped.values.forEach { location ->
                        ensureActive(); context.contentResolver.openInputStream(Uri.parse(location.uri))?.use { require(it.read() >= 0) { "所选文件为空或无法读取。" } } ?: error("无法读取所选文件，请重新授权。")
                    } }
                    ensureActive()
                    withContext(NonCancellable) { repository.relinkExternalWork(workId, preview.title, preview.externalTree!!,
                        mapped.filterKeys { it is MediaRef.Track }.mapKeys { it.key.id }, mapped.filterKeys { it is MediaRef.Attachment }.mapKeys { it.key.id }) }
                    onBack()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (e: Exception) { onError(e.message.orEmpty()) }
                finally { saving = false }
            } }, Modifier.padding(16.dp), session.ready(entries) && !saving)
        }
    } }
}

@Composable
fun ClipScreen(repository: SimoRepository, playback: PlaybackSnapshot, cues: List<SubtitleCue>, clipStart: Long, clipEnd: Long, onBack: () -> Unit, onError: (String) -> Unit, fromSubtitles: Boolean = false) {
    val context = LocalContext.current; val scope = rememberCoroutineScope(); val t = LocalStrings.current
    val item = remember { playback.current }
    val exporter = remember { LocalAudioExporter(context) }
    val originalCues = remember { cues.toList() }
    val selectedQuotes = remember { if (fromSubtitles) originalCues.filter { it.hasTiming && it.startMs < maxOf(clipStart, clipEnd) && it.endMs > minOf(clipStart, clipEnd) } else emptyList() }
    var editingTime by remember { mutableStateOf<String?>(null) }
    var waveform by remember { mutableStateOf<WaveformResult?>(null) }; var waveformError by remember { mutableStateOf<String?>(null) }
    var start by remember { mutableStateOf(SubtitleTime.vtt(minOf(clipStart, clipEnd).coerceAtLeast(0))) }
    var end by remember { mutableStateOf(SubtitleTime.vtt(maxOf(clipStart, clipEnd))) }
    var title by remember { mutableStateOf(item?.trackTitle.orEmpty()) }; var format by remember { mutableStateOf(ExportFormat.MP3) }
    var groups by remember { mutableStateOf<List<PlaylistGroup>>(emptyList()) }; var group by remember { mutableLongStateOf(0) }
    var newGroup by remember { mutableStateOf("") }; var progress by remember { mutableStateOf<ExportProgress?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var creatingGroup by remember { mutableStateOf(false) }
    val formBusy = exporting || creatingGroup
    SimoSheetDismissGuard(enabled = !exporting && !creatingGroup)
    androidx.activity.compose.BackHandler(exporting || creatingGroup) { if (exporting) job?.cancel() }
    fun createGroup() {
        if (newGroup.isBlank() || creatingGroup || exporting) return
        creatingGroup = true
        scope.launch { try { group = repository.savePlaylistGroup(newGroup, true); groups = repository.playlistGroups(true); newGroup = "" }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) { onError(e.message.orEmpty()) } finally { creatingGroup = false } }
    }
    LaunchedEffect(Unit) { groups = repository.playlistGroups(true); group = groups.firstOrNull()?.id ?: 0 }
    LaunchedEffect(item?.uri) { try { item?.uri?.let { waveform = exporter.waveform(Uri.parse(it), 500) } } catch (cancelled: CancellationException) { throw cancelled } catch (e: Exception) { waveformError = e.message } }
    val begin = SubtitleTime.parseMilliseconds(start); val finish = SubtitleTime.parseMilliseconds(end)
    val duration = waveform?.durationMs ?: item?.durationMs ?: playback.durationMs
    SimoPage { Column(Modifier.fillMaxSize()) {
        NavigationBar(t.text("确认摘取"), { if (exporting) job?.cancel() else if (!creatingGroup) onBack() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        SimoGroupedCard(Modifier.padding(16.dp)) {
            if (selectedQuotes.isNotEmpty()) {
                SimoSectionLabel(t.text("所选台词"))
                listOf("从" to selectedQuotes.first(), "到" to selectedQuotes.last()).forEach { (label, cue) ->
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        SimoControlText(t.text(label), style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary)
                        SimoText(cue.text, maxLines = 4)
                        cue.translatedText?.takeIf { it.isNotBlank() }?.let { SimoText(it, maxLines = 4, color = SimoTheme.colors.secondary) }
                    }
                }
            } else { SimoSectionLabel(t.text("所选音频")); SimoControlText(item?.trackTitle.orEmpty(), Modifier.padding(16.dp), style = SimoTheme.typography.headline); SimoText(item?.workTitle.orEmpty(), Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
        }
        SimoField(title, { if (!formBusy) title = it }, t.text("名称"), Modifier.padding(16.dp))
        waveform?.let { result -> val color = SimoTheme.colors.iconTint
            Canvas(Modifier.fillMaxWidth().height(100.dp).padding(horizontal = 16.dp)) { result.peaks.forEachIndexed { index, peak ->
                val x = size.width * index / result.peaks.size; val amplitude = peak * size.height / 2
                drawLine(color, Offset(x, size.height / 2 - amplitude), Offset(x, size.height / 2 + amplitude), (size.width / result.peaks.size).coerceAtLeast(1f))
            } }
        }
        waveformError?.let { SimoText(it, Modifier.padding(16.dp)) }
        if (duration > 0) RangeSlider((begin ?: 0).toFloat().coerceIn(0f, duration.toFloat())..(finish ?: duration).toFloat().coerceIn((begin ?: 0).toFloat().coerceAtMost(duration.toFloat()), duration.toFloat()), {
            if (!formBusy) { start = SubtitleTime.vtt(it.start.toLong()); end = SubtitleTime.vtt(it.endInclusive.toLong()) }
        }, valueRange = 0f..duration.toFloat(), modifier = Modifier.padding(horizontal = 16.dp), enabled = !formBusy)
        SimoGroupedCard(Modifier.padding(16.dp)) {
            SimoSectionLabel(t.text("摘取时间"))
            val range = ClipRange(begin ?: 0, finish ?: 0)
            val valid = begin != null && finish != null && range.valid(duration)
            ClipTimeControls(range, duration, !formBusy, { editingTime = it }) { adjusted ->
                start = SubtitleTime.vtt(adjusted.startMs); end = SubtitleTime.vtt(adjusted.endMs)
            }
            item?.uri?.let { uri -> ClipPreviewButton(uri, range, valid && !formBusy && !item.isNetworkAudio,
                onError, Modifier.fillMaxWidth().padding(16.dp)) }
            if (begin != null && finish != null && begin >= 0 && finish > begin && finish <= duration)
                SimoControlText("${t.text("摘取时长")} ${SubtitleTime.vtt(finish - begin)}", Modifier.padding(16.dp))
            else SimoText(t.text("结束时间需晚于开始时间，且不能超过音频结尾。"), Modifier.padding(16.dp), color = Color(0xFFC63535))
        }
        SimoText(t.text("点时间可滚动选择，也可用下方按钮微调。调整时间不会修改原字幕。"), Modifier.padding(horizontal = 24.dp), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
        SegmentedChoices(ExportFormat.entries.map { it.name to it.name }, format.name, Modifier.padding(16.dp)) { if (!formBusy) format = ExportFormat.valueOf(it) }
        groups.forEach { entry -> ChoiceRow(entry.name, group == entry.id) { if (!formBusy) group = entry.id } }
        if (SimoDynamicType.isAccessibility) Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SimoField(newGroup, { if (!formBusy) newGroup = it }, t.text("新分类名称"), Modifier.fillMaxWidth())
            SimoPillButton(t.text("新建"), ::createGroup, Modifier.fillMaxWidth(), enabled = newGroup.isNotBlank() && !creatingGroup && !exporting)
        } else Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SimoField(newGroup, { if (!formBusy) newGroup = it }, t.text("新分类名称"), Modifier.weight(1f))
            SimoPillButton(t.text("新建"), ::createGroup, enabled = newGroup.isNotBlank() && !creatingGroup && !exporting)
        }
        progress?.let { SimoControlText("${t.text("正在导出…")} ${clockTime(it.completedMs)}", Modifier.padding(16.dp)) }
        SimoPillButton(t.text(if (exporting) "取消" else "保存摘选"), {
            if (exporting) job?.cancel() else {
                val exportTitle = title; val exportGroup = group
                val exportStart = begin; val exportEnd = finish; val exportFormat = format
                exporting = true
                job = scope.launch {
                var output: File? = null; var saved = false
                try {
                    require(item?.trackId != null && item.isNetworkAudio == false && exportStart != null && exportEnd != null && exportEnd > exportStart && exportStart >= 0 && exportEnd <= duration && exportGroup > 0) { "请选择有效时间和摘选分类。" }
                    output = File(repository.clipsDirectory, "${UUID.randomUUID()}.${exportFormat.extension}")
                    val result = exporter.exportClip(Uri.parse(item.uri), exportStart, exportEnd, output, exportFormat, { value -> scope.launch { progress = value } }, originalCues)
                    withContext(NonCancellable) { repository.saveClip(exportGroup, item.trackId!!, exportTitle, item.workTitle, exportStart, exportEnd, output.name, result.subtitleSnapshot); saved = true }
                    onBack()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (e: Exception) { onError(e.message.orEmpty()) }
                finally { if (!saved) output?.delete(); progress = null; exporting = false }
            }
            }
        }, Modifier.padding(16.dp), (!creatingGroup && begin != null && finish != null && finish > begin && begin >= 0 && finish <= duration && title.isNotBlank() && group > 0) || exporting)
    } } }
    editingTime?.let { endpoint -> SubtitleTimeWheel(t.text(if (endpoint == "start") "选择开始位置" else "选择结束位置"),
        if (endpoint == "start") begin ?: 0 else finish ?: 0,
        if (endpoint == "start") 0L..((finish ?: duration) - 1).coerceAtLeast(0) else ((begin ?: 0) + 1).coerceAtMost(duration)..duration, duration,
        onDismiss = { editingTime = null }, onSelect = { value -> if (!formBusy) { if (endpoint == "start") start = SubtitleTime.vtt(value) else end = SubtitleTime.vtt(value) }; editingTime = null }) }

}

@Composable internal fun ClipTimeControls(range: ClipRange, duration: Long, enabled: Boolean,
    onEdit: (String) -> Unit, onChange: (ClipRange) -> Unit) {
    val t = LocalStrings.current
    listOf("start", "end").forEach { endpoint ->
        val value = if (endpoint == "start") range.startMs else range.endMs
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SimoPillButton("${t.text(if (endpoint == "start") "开始" else "结束")}  ${SubtitleTime.vtt(value)}",
                { onEdit(endpoint) }, Modifier.fillMaxWidth().testTag("clipTime-$endpoint"), enabled)
            val steps = listOf(-500L, -100L, 100L, 500L)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val rows = steps.chunked(if (SimoDynamicType.isAccessibility || maxWidth < 392.dp) 2 else 4)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    rows.forEach { deltas -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        deltas.forEach { delta ->
                            val next = if (endpoint == "start") range.nudgeStart(delta) else range.nudgeEnd(delta, duration.coerceAtLeast(0))
                            SimoPillButton(if (delta < 0) "−${-delta / 1000.0}s" else "+${delta / 1000.0}s",
                                { onChange(next) }, Modifier.weight(1f).testTag("clipNudge-$endpoint-$delta"), enabled && next != range)
                        }
                    } }
                }
            }
        }
    }
}
