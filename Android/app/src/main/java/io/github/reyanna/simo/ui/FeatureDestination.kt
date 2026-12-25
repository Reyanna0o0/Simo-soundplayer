@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package io.github.reyanna.simo.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import android.os.Process
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.session.MediaController
import io.github.reyanna.simo.backup.*
import io.github.reyanna.simo.core.*
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.importing.*
import io.github.reyanna.simo.playback.*
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.screens.*
import kotlinx.coroutines.*
import java.io.File

@Composable
fun FeatureDestination(route: String, repository: SimoRepository, library: LibrarySnapshot,
    playback: PlaybackSnapshot, controller: MediaController?, workId: Long, attachmentId: Long,
    cue: SubtitleCue?, cues: List<SubtitleCue>, clipStart: Long, clipEnd: Long, period: ReportPeriod,
    onBack: () -> Unit, onPlayer: () -> Unit, onPip: () -> Unit, onError: (String) -> Unit,
    imageModel: (String?) -> Any?, chooseImage: ((String) -> Unit) -> Unit, clipFromSubtitles: Boolean = false, scriptTrackId: Long? = null) {
    when (route) {
        "network" -> NetworkSourcesScreen(repository, library, onBack, { onBack() }, onError)
        "backup" -> BackupScreen(repository, onBack, onError)
        "soundgasm" -> SoundgasmScreen(repository, library, onBack, onError)
        "scriptImport" -> ScriptImportScreen(repository, library, workId, onBack, onError, scriptTrackId)
        "editSubtitle" -> SubtitleEditorScreen(repository, playback, cue, cues, library.revision, onBack, onError)
        "attachment" -> AttachmentScreen(repository, library, attachmentId, onBack, onError)
        "organize" -> OrganizeScreen(repository, library, workId, onBack, onError)
        "relink" -> RelinkScreen(repository, library, workId, onBack, onError)
        "clip" -> ClipScreen(repository, playback, cues, clipStart, clipEnd, onBack, onError, clipFromSubtitles)
        else -> GeneralFeatureScreen(route, repository, library, playback, controller, period, onBack, onPip, onError, imageModel, chooseImage)
    }
}

@Composable
fun FeatureSheet(name: String, repository: SimoRepository, library: LibrarySnapshot, playback: PlaybackSnapshot,
                 onDismiss: () -> Unit, onError: (String) -> Unit) {
    CollectionFeatureSheet(name, repository, library, playback, onDismiss, onError)
}

@Composable
private fun SoundgasmScreen(repository: SimoRepository, library: LibrarySnapshot, onBack: () -> Unit, onError: (String) -> Unit) {
    val context = LocalContext.current; val scope = rememberCoroutineScope(); val t = LocalStrings.current
    val importer = remember { SoundgasmImporter(context, repository) }
    var url by remember { mutableStateOf("") }; var preview by remember { mutableStateOf<SoundgasmPreview?>(null) }
    var busy by remember { mutableStateOf(false) }; var kind by remember { mutableStateOf(LibraryKind.PERSONAL) }
    var creatorId by remember { mutableStateOf<Long?>(null) }; var choosingCreator by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<String?>(null) }; var job by remember { mutableStateOf<Job?>(null) }
    fun dismiss() { job?.cancel(); onBack() }
    androidx.activity.compose.BackHandler { dismiss() }
    SimoPage { Column(Modifier.fillMaxSize()) {
        NavigationBar(t.text("导入 Soundgasm"), ::dismiss)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            SimoGroupedCard(Modifier.padding(16.dp)) {
                SimoField(url, { if (!busy) { url = it; preview = null } }, "https://soundgasm.net/u/…", Modifier.padding(16.dp))
                SimoPillButton(t.text("读取作品"), {
                    if (!busy) { val input = url; busy = true; progress = t.text("正在读取作品…")
                        job = scope.launch { try { preview = importer.preview(input) }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (failure: Exception) { onError(failure.message.orEmpty()) }
                            finally { busy = false; progress = null } }
                    }
                }, Modifier.padding(16.dp), !busy && url.isNotBlank())
            }
            preview?.let { page ->
                SimoControlText(t.text("导入预览"), Modifier.padding(horizontal = 24.dp), style = io.github.reyanna.simo.ui.theme.SimoTheme.typography.caption)
                SimoGroupedCard(Modifier.padding(16.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SimoControlText(page.title, style = io.github.reyanna.simo.ui.theme.SimoTheme.typography.headline)
                        SimoControlText("${t.text("网页上传账号")}：${page.uploader}")
                        SimoPillButton(t.text("查看原网页"), { try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page.sourceUrl))) }
                            catch (failure: Exception) { onError(failure.message.orEmpty()) } }, enabled = !busy)
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (page.explicitCredits.isNotBlank()) SimoText(page.explicitCredits)
                                if (page.description.isNotBlank()) SimoText(page.description)
                            }
                        }
                    }
                }
                SimoControlText(t.text("导入到"), Modifier.padding(horizontal = 24.dp), style = io.github.reyanna.simo.ui.theme.SimoTheme.typography.caption)
                SimoGroupedCard(Modifier.padding(16.dp)) {
                    SegmentedChoices(listOf("collection" to t.text("社团合集"), "personal" to t.text("个人音声")), kind.raw, Modifier.padding(16.dp)) { if (!busy) kind = LibraryKind.from(it) }
                    if (kind == LibraryKind.PERSONAL) SimoActionRow(t.text("创作者"), subtitle = library.creators.firstOrNull { it.id == creatorId }?.name ?: t.text("暂不指定"), onClick = { if (!busy) choosingCreator = true })
                }
                SimoText(t.text("下载音频副本到 App。网页上传账号单独保存；创作者由你指定。"), Modifier.padding(horizontal = 24.dp))
                SimoPillButton(t.text("下载并导入"), {
                    if (!busy) { val selectedKind = kind; val selectedCreator = creatorId; busy = true; progress = t.text("正在下载音频…")
                        job = scope.launch { try {
                            importer.commit(page, selectedKind, selectedCreator) { bytes, total -> scope.launch {
                                progress = if (total != null) "${t.text("已下载")} ${android.text.format.Formatter.formatShortFileSize(context, bytes)} / ${android.text.format.Formatter.formatShortFileSize(context, total)}"
                                    else "${t.text("已下载")} ${android.text.format.Formatter.formatShortFileSize(context, bytes)}"
                            } }; onBack()
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) { onError(failure.message.orEmpty()) }
                        finally { busy = false; progress = null } }
                    }
                }, Modifier.padding(16.dp), !busy)
            }
            progress?.let { SimoControlText(it, Modifier.padding(16.dp)) }
        }
    } }
    if (choosingCreator) SimoChoiceDialog(t.text("创作者"), { choosingCreator = false }, detent = SimoSheetDetent.Large) {
        ChoiceRow(t.text("暂不指定"), creatorId == null) { if (!busy) creatorId = null; choosingCreator = false }
        library.creators.forEach { creator -> ChoiceRow(creator.name, creatorId == creator.id) { if (!busy) creatorId = creator.id; choosingCreator = false } }
    }
}

@Composable
private fun ScriptImportScreen(repository: SimoRepository, library: LibrarySnapshot, workId: Long, onBack: () -> Unit, onError: (String) -> Unit, trackId: Long? = null) {
    val context = LocalContext.current; val scope = rememberCoroutineScope(); val t = LocalStrings.current
    val tracks = library.tracks.filter { it.workId == workId && !it.isVideo && (trackId == null || it.id == trackId) }
    var drafts by remember(workId) { mutableStateOf<List<ScriptDraft>>(emptyList()) }
    var rows by remember(workId) { mutableStateOf<List<List<ScriptImportAssignment>>>(emptyList()) }
    var activeDraft by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }; var scriptbin by remember { mutableStateOf(false) }
    SimoSheetDismissGuard(enabled = !busy)
    var activate by remember { mutableStateOf(false) }; var confirmPartial by remember { mutableStateOf(false) }
    var editingRow by remember { mutableStateOf<Int?>(null) }; var query by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<Pair<String, List<ScriptLine>>?>(null) }
    var ordered by remember { mutableStateOf(false) }; var orderedIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    var starts by remember { mutableStateOf<Map<Long, Int>>(emptyMap()) }; var boundaryFor by remember { mutableStateOf<Long?>(null) }
    var applied by remember(workId) { mutableStateOf(false) }
    var batch by remember(workId) { mutableStateOf(false) }
    var versions by remember(workId) { mutableStateOf(false) }
    var attachments by remember(workId) { mutableStateOf(false) }
    val available = library.attachments.filter { it.workId == workId && it.fileName.substringAfterLast('.').lowercase() in AutomaticPDFScripts.supported }
    val alternatives = remember(rows, tracks) { rows.map { ScriptRecordings.suggestions(it, tracks) } }
    fun present(loaded: List<ScriptDraft>) {
        applied = false; versions = false; batch = false
        val names = mutableSetOf<String>()
        drafts = loaded.map { draft ->
            var name = draft.name; var suffix = 2
            while (!names.add(name)) name = "${draft.name} (${suffix++})"
            draft.copy(name = name)
        }
        val suggestions = drafts.map { draft -> draft.suggestedAssignments.ifEmpty {
            ScriptImportPlan.make(ScriptImportPlan.bodySections(draft.sections), tracks)
        } }
        val competing = suggestions.flatMap { file -> file.mapNotNull { it.trackId }.distinct() }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        rows = suggestions.map { file -> file.map { row -> if (row.trackId in competing) row.copy(trackId = null, explanation = "另有台本也可能对应这首，请确认。") else row } }
        activeDraft = 0; editingRow = null; preview = null; ordered = false; confirmPartial = false
    }
    fun updateRows(updated: List<ScriptImportAssignment>) { applied = true; rows = rows.mapIndexed { index, existing -> if (index == activeDraft) updated else existing } }
    fun save() {
        if (busy) return
        val savedDrafts = drafts; val savedRows = rows; val switchToImported = activate
        busy = true; confirmPartial = false
        scope.launch {
            try {
                val assignments = savedDrafts.flatMapIndexed { index, draft -> savedRows[index].mapNotNull { row ->
                    row.trackId?.let { id ->
                        val track = repository.track(id)?.takeIf { it.workId == workId && !it.isVideo } ?: error("音轨已变化，请重新核对。")
                        ScriptAssignment(id, draft.name, ScriptImportPlan.cues(row.section, track.durationMs))
                    }
                } }
                require(assignments.isNotEmpty()) { "请先选择对应音轨。" }
                ensureActive()
                withContext(NonCancellable) { repository.importScripts(assignments, activate = switchToImported) }
                onBack()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { onError(failure.message.orEmpty()) }
            finally { busy = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            busy = true
            try { present(ScriptDocumentImporter(context).read(uris, tracks)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { onError(failure.message.orEmpty()) }
            finally { busy = false }
        }
    }
    androidx.activity.compose.BackHandler(busy || preview != null || ordered) {
        if (!busy) { if (preview != null) preview = null else if (boundaryFor != null) boundaryFor = null else ordered = false }
    }
    if (scriptbin) {
        ScriptbinScreen(onBack = { scriptbin = false }, onRead = { title, text ->
            present(listOf(ScriptDocumentImporter.fromText(title, text, tracks))); scriptbin = false
        }, onError = onError)
        return
    }
    val draft = drafts.getOrNull(activeDraft)
    if (batch) {
        ScriptBatchPage(drafts.map { it.name }, rows, tracks, { batch = false }) {
            rows = it; applied = true; activeDraft = 0; batch = false
        }
        return
    }
    if (ordered && draft != null) {
        val mapping = remember(draft) { OrderedScriptMapping(draft.sections) }
        val proposed = mapping.assignments(orderedIds, starts)
        val boundary = boundaryFor
        SimoPage { Column(Modifier.fillMaxSize()) {
            NavigationBar(t.text(if (boundary == null) "按顺序选轨" else "选择起始行"), { if (boundary != null) boundaryFor = null else ordered = false })
            if (boundary != null) {
                SimoText(tracks.firstOrNull { it.id == boundary }?.displayTitle.orEmpty(), Modifier.padding(16.dp))
                androidx.compose.foundation.lazy.LazyColumn(Modifier.weight(1f)) {
                    items(mapping.lines.size) { index ->
                        val order = orderedIds.indexOf(boundary)
                        val previous = orderedIds.take(order).mapNotNull { starts[it] }.maxOrNull() ?: 0
                        val next = orderedIds.drop(order + 1).mapNotNull { starts[it] }.minOrNull() ?: mapping.lines.size
                        val valid = index > previous && index < next && index >= order && mapping.lines.size - index >= orderedIds.size - order
                        SimoActionRow((index + 1).toString() + ". " + mapping.lines[index].text, onClick = if (!valid) null else ({
                            starts = starts + (boundary to index); boundaryFor = null
                        }), trailing = { if (starts[boundary] == index) SimoText("✓") })
                    }
                }
            } else {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    SimoText(t.text("按台本顺序点选音轨；再次点选可移除。"), Modifier.padding(16.dp))
                    tracks.forEach { track ->
                        val position = orderedIds.indexOf(track.id)
                        SimoActionRow(track.relativePath ?: track.displayTitle, leading = { ScriptOrderBadge(position) },
                            onClick = if (position < 0 && orderedIds.size >= mapping.lines.size) null else ({
                                orderedIds = if (position >= 0) orderedIds - track.id else orderedIds + track.id
                                starts = emptyMap()
                            }))
                    }
                    if (orderedIds.size > 1 && !mapping.usesHeadings(orderedIds.size)) {
                        SimoText(t.text("章节数量与音轨不同，请指定每条后续音轨的起始行。"), Modifier.padding(16.dp))
                        orderedIds.drop(1).forEach { id -> SimoActionRow(tracks.firstOrNull { it.id == id }?.displayTitle.orEmpty(),
                            subtitle = starts[id]?.let { t.text("第 {#0} 行", it + 1) } ?: t.text("选择起始行"), onClick = { boundaryFor = id }) }
                    }
                    if (orderedIds.isNotEmpty() && proposed == null) SimoText(t.text("起始行必须按顺序递增，每条音轨至少保留一句。"), Modifier.padding(16.dp))
                }
                SimoPillButton(t.text("应用配对"), { proposed?.let { updateRows(it); ordered = false } }, Modifier.padding(16.dp), proposed != null)
            }
        } }
        return
    }
    val selectedCount = rows.flatMap { file -> file.mapNotNull { it.trackId } }.distinct().size
    val pending = rows.sumOf { file -> file.count { it.trackId == null } }
    SimoPage {
        Column(Modifier.fillMaxSize()) {
            if (drafts.isEmpty()) NavigationBar(t.text("导入台本"), { if (!busy) onBack() })
            else CallEditorNavigation(t.text("核对台本与音轨"), t.text("导入"), enabled = !busy && selectedCount > 0,
                onCancel = { if (!busy) onBack() }, onConfirm = { if (pending > 0) confirmPartial = true else save() }, cancelEnabled = !busy)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                if (SimoDynamicType.isAccessibility) Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SimoPillButton(t.text("选择文件"), { picker.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth(), enabled = !busy)
                    SimoPillButton("Scriptbin", { scriptbin = true }, Modifier.fillMaxWidth(), enabled = !busy)
                } else Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SimoPillButton(t.text("选择文件"), { picker.launch(arrayOf("*/*")) }, enabled = !busy)
                    SimoPillButton("Scriptbin", { scriptbin = true }, enabled = !busy)
                }
                if (available.isNotEmpty()) SimoActionRow(t.text("从作品附件选择台本"), onClick = if (busy) null else ({
                    attachments = true
                }))
                if (tracks.isEmpty()) SimoText(t.text("作品中没有可配对的音轨。"), Modifier.padding(16.dp))
                if (busy) SimoControlText(t.text("正在处理台本…"), Modifier.padding(16.dp))
                if (draft != null) {
                    if (applied) SimoText(t.text("配对已更新，点右上角「导入」保存。"), Modifier.padding(16.dp))
                    if (drafts.size > 1 && tracks.isNotEmpty()) SimoActionRow(t.text("按顺序点选音轨"), onClick = if (busy) null else ({ preview = null; batch = true }))
                    if (alternatives.any { it.isNotEmpty() }) SimoActionRow(t.text("共用到其他版本…"), onClick = if (busy) null else ({ preview = null; versions = true }))
                    if (drafts.size > 1) drafts.forEachIndexed { index, file ->
                        val paths = rows[index].mapNotNull { row -> tracks.find { it.id == row.trackId }?.let { it.relativePath ?: it.fileName } }
                        SimoActionRow(file.name, subtitle = (if (index == activeDraft) "✓ " else "") + paths.joinToString(" · ", limit = 3).ifBlank { t.text("未选音轨") },
                            onClick = if (busy) null else ({ activeDraft = index; editingRow = null }))
                    }
                    SimoSectionLabel(draft.name)
                    draft.warnings.forEach { SimoText(t.text(it), Modifier.padding(16.dp)) }
                    SimoActionRow(t.text("预览完整台本"), subtitle = t.text("{#0} 段 · 已对应 {#1} 轨", draft.sections.size, rows[activeDraft].count { it.trackId != null }),
                        onClick = if (busy) null else ({ preview = draft.name to draft.sections.flatMap { it.lines } }))
                    SimoActionRow(t.text("按顺序选轨"), onClick = if (busy || tracks.isEmpty()) null else ({ orderedIds = emptyList(); starts = emptyMap(); preview = null; ordered = true }))
                    rows[activeDraft].forEachIndexed { index, row ->
                        val track = tracks.firstOrNull { it.id == row.trackId }
                        SimoGroupedCard(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                            SimoActionRow(row.section.displayName, subtitle = track?.let { it.relativePath ?: it.displayTitle } ?: t.text("选择对应音轨"),
                                onClick = if (busy) null else ({ editingRow = index; query = "" }))
                            SimoText(t.text(row.explanation), Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                            SimoActionRow(t.text("预览这段"), onClick = if (busy) null else ({ preview = row.section.displayName to row.section.lines }))
                        }
                    }
                    ChoiceRow(t.text("切换到导入的台本"), activate) { if (!busy) activate = !activate }
                    SimoText(t.text(if (activate) "同一轨导入多份台本时，显示先选的那一份。" else "已有字幕继续显示。首次添加台本的音轨会直接显示新台本。"), Modifier.padding(16.dp))
                }
            }
            preview?.let { (title, lines) -> ScriptPreviewPanel(title, lines, onClose = { preview = null }) }
        }
        if (attachments) {
            var ids by remember { mutableStateOf(emptyList<Long>()) }
            SimoChoiceDialog(t.text("从作品附件选择台本"), { if (!busy) attachments = false }, detent = SimoSheetDetent.Large) {
                SimoPillButton(t.text("下一步"), {
                    val selected = ids.mapNotNull { id -> available.find { it.id == id } }
                    if (selected.isNotEmpty() && !busy) {
                        busy = true
                        scope.launch {
                            try {
                                val importer = ScriptDocumentImporter(context)
                                val loaded = selected.map { doc ->
                                    val location = repository.attachmentUri(doc.id)
                                    val uri = if (location.startsWith("content:") || location.startsWith("file:")) location.toUri() else Uri.fromFile(File(location))
                                    importer.readNamed(uri, doc.relativePath, AutomaticPDFScripts.scope(tracks, doc.relativePath, ""))
                                }
                                present(loaded)
                                attachments = false
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (failure: Exception) { onError(failure.message.orEmpty()) }
                            finally { busy = false }
                        }
                    }
                }, Modifier.padding(16.dp), enabled = ids.isNotEmpty() && !busy)
                available.forEach { doc ->
                    SimoActionRow(doc.relativePath, leading = { ScriptOrderBadge(ids.indexOf(doc.id)) }, onClick = if (busy) null else ({
                        ids = if (doc.id in ids) ids - doc.id else ids + doc.id
                    }))
                }
            }
        }
        if (versions) ScriptVersionsDialog(drafts.map { it.name }, alternatives, tracks, { versions = false }) { chosen ->
            rows = rows.mapIndexed { index, old -> old + chosen[index] }; applied = true; versions = false
        }
        editingRow?.let { index ->
            val row = rows.getOrNull(activeDraft)?.getOrNull(index)
            if (row != null) SimoChoiceDialog(t.text("选择对应音轨"), { editingRow = null }, detent = SimoSheetDetent.Large) {
                SimoText(row.section.displayName, Modifier.padding(16.dp))
                SimoField(query, { query = it }, t.text("搜索文件名或路径"), Modifier.padding(16.dp))
                ChoiceRow(t.text("跳过这段"), row.trackId == null) {
                    updateRows(rows[activeDraft].mapIndexed { i, value -> if (i == index) value.copy(trackId = null, explanation = "未选音轨") else value }); editingRow = null
                }
                val reserved = rows[activeDraft].filterIndexed { i, _ -> i != index }.mapNotNull { it.trackId }.toSet()
                tracks.filter { query.isBlank() || (it.relativePath ?: it.displayTitle).contains(query, true) }.forEach { track ->
                    SimoActionRow(track.relativePath ?: track.displayTitle, subtitle = when { track.id == row.trackId -> "✓"; track.id in reserved -> t.text("本台本内已选"); else -> null },
                        onClick = if (track.id in reserved) null else ({
                            updateRows(rows[activeDraft].mapIndexed { i, value -> if (i == index) value.copy(trackId = track.id, explanation = "手动对应") else value }); editingRow = null
                        }))
                }
            }
        }
        if (confirmPartial) SimoAlertDialog(t.text("还有 {#0} 项未选音轨", pending), { confirmPartial = false }) {
            ChoiceRow(t.text("继续配对")) { confirmPartial = false }
            ChoiceRow(t.text("仅导入已选的 {#0} 轨", selectedCount)) { save() }
        }
    }
}

@Composable
fun ScriptPreviewPanel(title: String, lines: List<ScriptLine>, onClose: () -> Unit) {
    val t = LocalStrings.current
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
    val compact = configuration.screenWidthDp > configuration.screenHeightDp
    val height = minOf(if (compact) 110f else 200f, 20f + lines.size * 25f * fontScale).dp
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            SimoControlText(title, Modifier.weight(1f), style = io.github.reyanna.simo.ui.theme.SimoTheme.typography.subheadline,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            PlayerIcon(androidx.compose.material.icons.Icons.Outlined.Cancel, t.text("收起预览"), onClose)
        }
        SimoGroupedCard {
            key(title, lines) {
            androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().height(height).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(lines.size) { index ->
                    val line = lines[index]
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SimoText((index + 1).toString(), color = io.github.reyanna.simo.ui.theme.SimoTheme.colors.secondary)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            line.printedStartMs?.let { stamp ->
                                SimoText(clockTime(stamp) + line.printedEndMs?.let { " – ${clockTime(it)}" }.orEmpty(), style = io.github.reyanna.simo.ui.theme.SimoTheme.typography.caption, color = io.github.reyanna.simo.ui.theme.SimoTheme.colors.secondary)
                            }
                            SimoText(line.speaker?.let { "$it：${line.text}" } ?: line.text)
                            line.translatedText?.takeIf(String::isNotEmpty)?.let { SimoText(it, color = io.github.reyanna.simo.ui.theme.SimoTheme.colors.secondary) }
                        }
                    }
                }
            }
            }
        }
    }
}

private data class SubtitleEditTarget(val trackId: Long, val sourceId: Long, val versionId: Long, val durationMs: Long?)

@Composable
private fun SubtitleEditorScreen(repository: SimoRepository, playback: PlaybackSnapshot, original: SubtitleCue?, cues: List<SubtitleCue>,
    libraryRevision: Long, onBack: () -> Unit, onError: (String) -> Unit) {
    if (original == null) { LaunchedEffect(Unit) { onBack() }; return }
    val t = LocalStrings.current; val scope = rememberCoroutineScope()
    val editingTrackId = remember(original.identity) { playback.current?.trackId }
    val initialDuration = remember(original.identity) { playback.durationMs.takeIf { it > 0 } }
    val currentTrackId by rememberUpdatedState(playback.current?.trackId)
    var target by remember(original.identity) { mutableStateOf<SubtitleEditTarget?>(null) }
    var targetError by remember(original.identity) { mutableStateOf<String?>(null) }
    val expiredMessage = t.text("播放曲目或字幕已切换。文字草稿仍保留，可复制文字或取消后返回。")
    var editing by remember(original.identity) { mutableStateOf(original) }
    var editorCues by remember(original.identity) { mutableStateOf(cues) }
    val duration = target?.durationMs ?: initialDuration
    var text by remember(editing.identity) { mutableStateOf(editing.text) }
    var translation by remember(editing.identity) { mutableStateOf(editing.translatedText.orEmpty()) }
    var timingEnabled by remember(editing.identity) { mutableStateOf(editing.hasTiming) }
    var automaticEnd by remember(editing.identity) { mutableStateOf(!editing.hasTiming || editing.status == CueStatus.PROVISIONAL) }
    var startMs by remember(editing.identity) { mutableLongStateOf(if (editing.hasTiming) editing.startMs else playback.positionMs.coerceIn(0, duration?.minus(1) ?: Long.MAX_VALUE)) }
    var manualEndMs by remember(editing.identity) { mutableStateOf(editing.endMs.takeIf { editing.hasTiming && editing.status != CueStatus.PROVISIONAL }) }
    var editingTime by remember(editing.identity) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val upperBound = duration ?: maxOf(36_000_000L, startMs + 1, manualEndMs ?: 0)
    val nextStart = editorCues.filter { it.identity != editing.identity && it.hasTiming && it.startMs > startMs }.minOfOrNull { it.startMs }
    val effectiveEnd = if (automaticEnd) CueEditor.automaticEndMs(startMs, nextStart, duration) else manualEndMs
    val validStart = startMs >= 0 && (duration == null || startMs < duration)
    val validRange = validStart && effectiveEnd != null && effectiveEnd > startMs && (duration == null || effectiveEnd <= duration)
    val canEditTarget = !busy && target != null && targetError == null && currentTrackId == editingTrackId
    val canSave = canEditTarget && (!timingEnabled || validRange)
    SimoSheetDismissGuard(enabled = !busy)
    androidx.activity.compose.BackHandler(busy) { }
    fun expireTarget(): Nothing {
        targetError = expiredMessage
        editingTime = null
        throw IllegalStateException(expiredMessage)
    }
    suspend fun checkedCues(savedTarget: SubtitleEditTarget): List<SubtitleCue> {
        if (currentTrackId != savedTarget.trackId || targetError != null) expireTarget()
        val active = repository.subtitleTracks(savedTarget.trackId).firstOrNull { it.isActive }
        if (active == null || active.id != savedTarget.sourceId || active.latestVersionId != savedTarget.versionId) expireTarget()
        return repository.subtitleCues(savedTarget.versionId)
    }
    LaunchedEffect(original.identity, editingTrackId) {
        try {
            val trackId = editingTrackId ?: error("没有可编辑音轨。")
            if (currentTrackId != trackId) expireTarget()
            val active = repository.subtitleTracks(trackId).firstOrNull { it.isActive } ?: error("没有生效字幕。")
            val versionId = active.latestVersionId ?: error("字幕版本不存在。")
            val current = repository.subtitleCues(versionId)
            // Database cue identities include the immutable version. Never fall back to an index from a different source.
            if (current.none { it.identity == original.identity }) expireTarget()
            val trackDuration = repository.track(trackId)?.durationMs?.takeIf { it > 0 } ?: initialDuration
            target = SubtitleEditTarget(trackId, active.id, versionId, trackDuration)
            editorCues = current
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { targetError = failure.message ?: expiredMessage }
    }
    LaunchedEffect(currentTrackId, libraryRevision, target?.versionId, busy) {
        val savedTarget = target ?: return@LaunchedEffect
        if (busy || targetError != null) return@LaunchedEffect
        try { checkedCues(savedTarget) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { targetError = failure.message ?: expiredMessage }
    }
    LaunchedEffect(currentTrackId, playback.durationMs, target?.versionId) {
        val savedTarget = target ?: return@LaunchedEffect
        if (savedTarget.durationMs == null && currentTrackId == savedTarget.trackId && playback.durationMs > 0)
            target = savedTarget.copy(durationMs = playback.durationMs)
    }
    fun nudge(deltaMs: Long) {
        val maxDelta = if (automaticEnd) upperBound - 1 - startMs else upperBound - maxOf(startMs + 1, manualEndMs ?: 0)
        val delta = deltaMs.coerceIn(-startMs, maxOf(0, maxDelta))
        startMs += delta
        if (!automaticEnd) manualEndMs = manualEndMs?.plus(delta)
    }
    fun save(next: Boolean) {
        if (!canSave) return
        val savedTarget = target ?: return
        busy = true
        val savedText = text; val savedTranslation = translation
        val savedStart = if (timingEnabled) SubtitleTime.vtt(startMs) else ""
        val savedEnd = if (timingEnabled && !automaticEnd) manualEndMs?.let(SubtitleTime::vtt).orEmpty() else ""
        scope.launch {
            try {
                val current = checkedCues(savedTarget)
                val index = current.indexOfFirst { it.identity == editing.identity }
                if (index < 0) expireTarget()
                val changed = SubtitleTextEdit.apply(current, index, savedText, savedTranslation, savedStart, savedEnd, savedTarget.durationMs)
                if (currentTrackId != savedTarget.trackId) expireTarget()
                val saved = repository.saveSubtitleVersion(savedTarget.sourceId, changed, "手动编辑", savedTarget.versionId)
                target = savedTarget.copy(versionId = saved)
                editorCues = repository.subtitleCues(saved)
                val nextCue = if (next) editorCues.getOrNull(index + 1) else null
                if (nextCue != null) editing = nextCue else onBack()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { onError(failure.message.orEmpty()) } finally { busy = false }
        }
    }
    fun structuralEdit(remove: Boolean) {
        if (!canEditTarget) return
        val savedTarget = target ?: return
        busy = true
        scope.launch {
            try {
                val current = checkedCues(savedTarget)
                val index = current.indexOfFirst { it.identity == editing.identity }
                if (index < 0) expireTarget()
                val modified = if (remove) { require(current.size > 1) { "不能删除最后一句。" }; CueEditor.remove(current, setOf(index)) }
                    else CueEditor.insert(current, index, SubtitleCue(text = "", status = CueStatus.UNTIMED))
                if (currentTrackId != savedTarget.trackId) expireTarget()
                val id = repository.saveSubtitleVersion(savedTarget.sourceId, modified, if (remove) "删除句子" else "插入句子", savedTarget.versionId)
                target = savedTarget.copy(versionId = id)
                editorCues = repository.subtitleCues(id)
                editing = editorCues[if (remove) index.coerceAtMost(modified.lastIndex) else index + 1]
                confirmDelete = false
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { onError(failure.message.orEmpty()) } finally { busy = false }
        }
    }
    SimoPage {
        Column(Modifier.fillMaxSize()) {
            CallEditorNavigation(t.text("编辑字幕"), t.text("保存"), enabled = canSave, onCancel = onBack, onConfirm = { save(false) }, cancelEnabled = !busy)
            targetError?.let { SimoText(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = androidx.compose.ui.graphics.Color(0xFFC63535)) }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (target == null && targetError == null) SimoControlText(t.text("正在读取…"), Modifier.padding(horizontal = 16.dp))
                SimoSectionLabel(t.text("第 {#0} 句", editing.index + 1))
                SimoGroupedCard {
                    SimoField(text, { if (!busy) text = it }, t.text("原文"), Modifier.padding(12.dp), singleLine = false)
                    SimoField(translation, { if (!busy) translation = it }, t.text("译文（可空）"), Modifier.padding(12.dp), singleLine = false)
                }
                SimoText(t.text("点「保存」后生效并保留历史版本；取消不保存本次修改。"), Modifier.padding(horizontal = 16.dp), style = io.github.reyanna.simo.ui.theme.SimoTheme.typography.footnote)
                SimoSectionLabel(t.text("时间"))
                SimoGroupedCard {
                    SimoActionRow(t.text("设置时间"), trailing = { SimoSwitch(timingEnabled, { if (!busy) timingEnabled = it }) })
                    if (timingEnabled) {
                        SimoActionRow(t.text("开始"), subtitle = subtitleTimeLabel(startMs), onClick = { if (!busy) editingTime = "start" })
                        SimoActionRow(t.text("自动结束"), trailing = { SimoSwitch(automaticEnd, { value -> if (!busy) {
                            if (!value && (manualEndMs ?: 0) <= startMs) manualEndMs = effectiveEnd
                            automaticEnd = value
                        } }) })
                        if (automaticEnd) SimoActionRow(t.text("预计结束"), subtitle = effectiveEnd?.let(::subtitleTimeLabel) ?: t.text("请调整开始时间"))
                        else SimoActionRow(t.text("结束"), subtitle = subtitleTimeLabel(manualEndMs ?: startMs), onClick = { if (!busy && validStart) editingTime = "end" })
                        if (!validRange) SimoText(t.text("开始须早于音频结尾，结束须晚于开始并位于音频内。"), Modifier.padding(16.dp), color = androidx.compose.ui.graphics.Color(0xFFC63535))
                        val nudges = listOf(-500L, -100L, 100L, 500L)
                        if (SimoDynamicType.isAccessibility) Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            nudges.chunked(2).forEach { pair -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                pair.forEach { delta -> SimoPillButton(nudgeLabel(delta), { nudge(delta) }, Modifier.weight(1f), enabled = !busy) }
                            } }
                        } else Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            nudges.forEach { delta -> SimoPillButton(nudgeLabel(delta), { nudge(delta) }, Modifier.weight(1f), enabled = !busy) }
                        }
                        SimoActionRow(t.text("从这句开始播放"), onClick = if (!busy && validStart && playback.current?.trackId == editingTrackId) ({ PlaybackRuntime.seek(startMs); if (!playback.playing) PlaybackRuntime.toggle() }) else null)
                        SimoActionRow(t.text("设为当前播放时间"), onClick = if (!busy && playback.current?.trackId == editingTrackId) ({ startMs = playback.positionMs.coerceIn(0, upperBound - 1) }) else null)
                    }
                }
                SimoText(t.text(if (!timingEnabled) "这句只保存文字。开启后可以选择开始时间。" else if (automaticEnd) "播放和导出都用预计结束时间。每句最多显示 5 秒，遇到下一句或音频结尾会提前结束。" else "开始须早于音频结尾，结束须晚于开始并位于音频内。"), Modifier.padding(horizontal = 16.dp), style = io.github.reyanna.simo.ui.theme.SimoTheme.typography.footnote)
                SimoPillButton(t.text("保存并下一句"), { save(true) }, Modifier.fillMaxWidth(), canSave && editing.index < editorCues.lastIndex)
                SimoText(t.text("保存本句后，按台本顺序打开下一句。下一句原有时间保留；未打轴的句子仍需手动设置时间。"), Modifier.padding(horizontal = 16.dp), style = io.github.reyanna.simo.ui.theme.SimoTheme.typography.footnote)
                SimoPillButton(t.text("下一行插入"), { structuralEdit(false) }, Modifier.fillMaxWidth(), canEditTarget)
                SimoPillButton(t.text("删除此行"), { confirmDelete = true }, Modifier.fillMaxWidth(), canEditTarget && editorCues.size > 1)
            }
        }
        if (confirmDelete) SimoAlertDialog(t.text("删除此行？"), { if (!busy) confirmDelete = false }) {
            ChoiceRow(t.text("删除"), destructive = true) { structuralEdit(true) }
            ChoiceRow(t.text("取消")) { if (!busy) confirmDelete = false }
        }
        editingTime?.let { endpoint ->
            val isStart = endpoint == "start"
            val lower = if (isStart) 0 else minOf(upperBound, startMs + 1)
            val upper = if (isStart && duration != null) upperBound - 1 else upperBound
            SubtitleTimeWheel(t.text(if (isStart) "选择开始位置" else "选择结束位置"), if (isStart) startMs else manualEndMs ?: startMs,
                lower..upper, duration, onDismiss = { editingTime = null }, onSelect = { if (isStart) startMs = it else manualEndMs = it; editingTime = null })
        }
    }
}

private fun subtitleTimeLabel(value: Long) = "${clockTime(value)}.${(value % 1_000).toString().padStart(3, '0')}"
private fun nudgeLabel(value: Long) = (if (value < 0) "−" else "+") + "${kotlin.math.abs(value) / 1_000}.${kotlin.math.abs(value) % 1_000 / 100}s"

/** Native Android wheels keep a separate value until Select; dismissing preserves the editor draft. */
@Composable
fun SubtitleTimeWheel(title: String, value: Long, allowedRange: LongRange, durationMs: Long?, onDismiss: () -> Unit, onSelect: (Long) -> Unit) {
    val initial = value.coerceIn(allowedRange)
    var minutes by remember(value, allowedRange) { mutableIntStateOf((initial / 60_000).toInt()) }
    var seconds by remember(value, allowedRange) { mutableIntStateOf((initial / 1_000 % 60).toInt()) }
    var milliseconds by remember(value, allowedRange) { mutableIntStateOf((initial % 1_000).toInt()) }
    val selected = minutes * 60_000L + seconds * 1_000L + milliseconds
    val t = LocalStrings.current
    SimoSheet(onDismiss, detent = SimoSheetDetent.Content, showHandle = false) {
        Column(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
            NavigationBar(title, onDismiss)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                ProvideSimoControlScale {
                    Row(Modifier.widthIn(max = 460.dp).fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        SubtitleWheelColumn(t.text("分"), minutes, (allowedRange.last / 60_000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), 2, Modifier.weight(1f)) { minutes = it }
                        SimoControlText(":")
                        SubtitleWheelColumn(t.text("秒"), seconds, 59, 2, Modifier.weight(1f)) { seconds = it }
                        SimoControlText(".")
                        SubtitleWheelColumn(t.text("毫秒"), milliseconds, 999, 3, Modifier.weight(1f)) { milliseconds = it }
                    }
                }
                durationMs?.let { SimoControlText(t.text("音频全长 %@", subtitleTimeLabel(it)), style = io.github.reyanna.simo.ui.theme.SimoTheme.typography.caption) }
                if (selected !in allowedRange) SimoControlText(t.text("可选范围 %@ – %@", subtitleTimeLabel(allowedRange.first), subtitleTimeLabel(allowedRange.last)), color = androidx.compose.ui.graphics.Color(0xFFC63535), style = io.github.reyanna.simo.ui.theme.SimoTheme.typography.caption)
                SimoPillButton(t.text("选择"), { onSelect(selected) }, Modifier.fillMaxWidth(), selected in allowedRange)
            }
        }
    }
}

@Composable
private fun SubtitleWheelColumn(title: String, value: Int, maximum: Int, digits: Int, modifier: Modifier, onChange: (Int) -> Unit) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val ink = io.github.reyanna.simo.ui.theme.SimoTheme.colors.ink
    val latestOnChange by rememberUpdatedState(onChange)
    val formatter = remember(digits) { android.widget.NumberPicker.Formatter { it.toString().padStart(digits, '0') } }
    // Android's numeric input filter rejects padded text longer than maxValue's
    // digit count (e.g. "00" for a 0...1 minute range). Labels use its text path.
    val labels = remember(maximum, digits) {
        if (maximum.toString().length < digits) Array(maximum + 1) { formatter.format(it) } else null
    }
    Column(modifier, horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
        SimoControlText(title, style = io.github.reyanna.simo.ui.theme.SimoTheme.typography.caption)
        androidx.compose.ui.viewinterop.AndroidView(factory = { context -> android.widget.NumberPicker(context).apply {
            minValue = 0; maxValue = maximum; wrapSelectorWheel = false
            descendantFocusability = android.widget.NumberPicker.FOCUS_BLOCK_DESCENDANTS
            setFormatter(formatter)
            displayedValues = labels
            setOnValueChangedListener { _, _, selected -> latestOnChange(selected) }
        } }, update = { picker ->
            picker.contentDescription = title
            if (picker.maxValue != maximum || picker.displayedValues !== labels) {
                // Clear old labels before changing the range: their array may be shorter.
                picker.displayedValues = null
                picker.maxValue = maximum
                picker.setFormatter(formatter)
                picker.displayedValues = labels
            } else picker.setFormatter(formatter)
            if (picker.value != value) picker.value = value.coerceIn(0, maximum)
            picker.textColor = ink.toArgb()
            picker.textSize = with(density) { 20.sp.toPx() }
        }, modifier = Modifier.fillMaxWidth().height(160.dp))
    }
}
