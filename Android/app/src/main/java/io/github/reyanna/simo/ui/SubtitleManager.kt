package io.github.reyanna.simo.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.reyanna.simo.core.*
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.playback.PlaybackSnapshot
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.screens.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.*
import java.text.DateFormat
import java.util.Date

@Composable
fun SubtitleManager(repository: SimoRepository, library: LibrarySnapshot, playback: PlaybackSnapshot, onBack: () -> Unit, onImport: () -> Unit, onError: (String) -> Unit) {
    val originalItem = remember { playback.current }
    if (originalItem?.mediaRef is MediaRef.Clip) {
        ClipSubtitleExportScreen(repository, playback, onBack, onError)
        return
    }
    val context = LocalContext.current; val scope = rememberCoroutineScope(); val t = LocalStrings.current
    val trackId = remember { playback.current?.trackId ?: 0 }; val duration = remember { playback.durationMs.takeIf { it > 0 } }
    var sources by remember { mutableStateOf<List<SubtitleTrack>>(emptyList()) }; var selected by remember { mutableStateOf<Long?>(null) }
    var versionsBySource by remember { mutableStateOf<Map<Long, List<SubtitleVersion>>>(emptyMap()) }
    var preview by remember { mutableStateOf<Pair<SubtitleVersion, List<SubtitleCue>>?>(null) }
    var versionMenu by remember { mutableStateOf<SubtitleVersion?>(null) }
    var busy by remember { mutableStateOf(false) }; var shift by remember { mutableStateOf("0") }; var format by remember { mutableStateOf(SubtitleFormat.SRT) }
    var toolsExpanded by remember { mutableStateOf(false) }
    val documentExport = rememberSubtitleDocumentExport(onError)
    var confirm by remember { mutableStateOf<Pair<String, suspend () -> Unit>?>(null) }
    var pairing by remember { mutableStateOf<Triple<Long, Long, TranslationPairing>?>(null) }
    val versions = versionsBySource[selected].orEmpty(); val latest = versions.lastOrNull()
    val expired = playback.current?.trackId != trackId || trackId <= 0
    val occupied = busy || documentExport.busy
    val canEdit = !occupied && !expired
    SimoSheetDismissGuard(enabled = !occupied)
    androidx.activity.compose.BackHandler(occupied) { }
    suspend fun reload() {
        val found = repository.subtitleTracks(trackId)
        val versionMap = found.associate { it.id to repository.subtitleVersions(it.id) }
        sources = found; versionsBySource = versionMap
        if (selected !in found.map { it.id }) selected = found.firstOrNull { it.isActive }?.id ?: found.firstOrNull()?.id
    }
    fun run(block: suspend () -> Unit) {
        if (busy || documentExport.busy || expired) return
        busy = true
        scope.launch { try { block(); reload() } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) { onError(e.message.orEmpty()) } finally { busy = false } }
    }
    fun useVersion(version: SubtitleVersion) { run {
        if (versionsBySource[version.subtitleTrackId]?.lastOrNull()?.id == version.id) repository.activateSubtitleTrack(trackId, version.subtitleTrackId)
        else repository.restoreSubtitleVersion(version.id, trackId)
        onBack()
    } }
    LaunchedEffect(library.revision) { try { reload() } catch (cancelled: CancellationException) { throw cancelled } catch (e: Exception) { onError(e.message.orEmpty()) } }
    @Composable fun versionRow(version: SubtitleVersion, sourceLabel: String? = null) {
        val active = sources.firstOrNull { it.isActive }?.latestVersionId == version.id
        val title = listOfNotNull(sourceLabel, (if (version.isPinned) "⌖ " else "") + "v${version.versionNo}", t.text("原始").takeIf { version.isBaseline }, t.text("当前").takeIf { active }).joinToString(" · ")
        Column(Modifier.fillMaxWidth().combinedClickable(enabled = canEdit, onClick = { useVersion(version) }, onLongClick = { versionMenu = version }).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SimoControlText(title, style = SimoTheme.typography.headline)
            if (version.note.isNotEmpty()) SimoControlText(version.note, maxLines = 2, style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary)
            SimoControlText("${version.cueCount} ${t.text("句")} · ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(version.createdAtMs))}", style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary)
        }
        SimoSeparator()
    }
    SimoPage { Column(Modifier.fillMaxSize()) {
        NavigationBar(t.text("字幕版本"), { if (!occupied) onBack() })
        if (expired) SimoText(t.text("播放曲目已切换，请关闭后重新打开字幕版本。"), Modifier.padding(16.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            SimoSectionLabel(t.text("字幕来源"))
            SimoGroupedCard {
                if (sources.isEmpty()) SimoText(t.text("还没有字幕来源"), Modifier.padding(16.dp))
                sources.forEach { source ->
                    SimoActionRow(source.label, subtitle = "${t.text(when(source.kind) { "script" -> "台本"; "sidecar" -> "外挂字幕"; "embedded" -> "内嵌字幕"; else -> source.kind })} · ${source.versionCount} ${t.text("个版本")}",
                        onClick = if (canEdit) ({ run { repository.activateSubtitleTrack(trackId, source.id); selected = source.id } }) else null,
                        trailing = { if (source.id == selected) SimoControlText("✓", color = SimoTheme.colors.iconTint) })
                    SimoSeparator()
                }
                sources.forEach { source -> versionsBySource[source.id].orEmpty().filter { it.isPinned }.asReversed().forEach { versionRow(it, source.label) } }
            }
            SimoSectionLabel(t.text("所选来源的版本"))
            SimoGroupedCard {
                when {
                    versions.isEmpty() -> SimoText(t.text("还没有版本记录"), Modifier.padding(16.dp))
                    versions.all { it.isPinned } -> SimoText(t.text("此来源的版本均已固定"), Modifier.padding(16.dp))
                    else -> versions.filterNot { it.isPinned }.asReversed().forEach { versionRow(it) }
                }
            }
            SimoText(t.text("选择历史版本会保存一份新的恢复版本。长按可固定或取消固定；固定版本显示在字幕来源中，不会被历史清理移除。"), Modifier.padding(16.dp), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
            SimoPillButton(t.text("恢复原始版本"), { versions.firstOrNull { it.isBaseline }?.let(::useVersion) }, Modifier.padding(vertical = 12.dp), canEdit && versions.any { it.isBaseline })
            SimoGroupedCard {
                SimoActionRow(t.text("其他字幕操作"), onClick = { if (!busy) toolsExpanded = !toolsExpanded }, trailing = { SimoControlText(if (toolsExpanded) "⌃" else "⌄") })
                if (toolsExpanded) {
                    SimoPillButton(t.text("导入台本"), onImport, Modifier.padding(16.dp), canEdit)
                    if (sources.any { it.isActive }) SimoPillButton(t.text("关闭字幕"), { run { repository.activateSubtitleTrack(trackId, null) } }, Modifier.padding(16.dp), canEdit)
                    selected?.let { selectedId ->
                        SimoField(shift, { if (canEdit) shift = it }, t.text("整体偏移（毫秒，可为负数）"), Modifier.padding(16.dp))
                        SimoPillButton(t.text("保存偏移为新版本"), { val delta = shift.toLongOrNull(); val version = latest
                            run { require(delta != null && delta in -86_400_000..86_400_000 && version != null) { "请输入有效的毫秒数。" }; repository.saveSubtitleVersion(selectedId, CueEditor.shift(repository.subtitleCues(version.id), delta), "整体偏移 $delta ms", version.id) }
                        }, Modifier.padding(16.dp), canEdit && latest != null && shift.toLongOrNull() != null)
                        SimoPillButton(t.text("补齐自动结束时间"), { val version = latest; run { require(version != null); repository.saveSubtitleVersion(selectedId, CueEditor.resolvingAutomaticEnds(repository.subtitleCues(version.id), duration), "补齐自动结束时间", version.id) } }, Modifier.padding(16.dp), canEdit && latest != null)
                        SimoSectionLabel(t.text("导出字幕"))
                        SegmentedChoices(listOf(SubtitleFormat.SRT, SubtitleFormat.VTT, SubtitleFormat.ASS, SubtitleFormat.LRC, SubtitleFormat.TEXT).map { it.name to it.name }, format.name, Modifier.padding(16.dp)) { if (canEdit) format = SubtitleFormat.valueOf(it) }
                        SimoPillButton(t.text("导出当前版本"), { val version = latest; val targetFormat = format; val name = sources.firstOrNull { it.id == selectedId }?.label.orEmpty()
                            run { require(version != null) { "没有字幕版本。" }; documentExport.start(name.substringBeforeLast('.'), repository.subtitleCues(version.id), targetFormat) }
                        }, Modifier.padding(16.dp), canEdit && latest != null)
                        SimoPillButton(t.text("分享导出文件"), { val version = latest; val targetFormat = format; val name = sources.firstOrNull { it.id == selectedId }?.label.orEmpty()
                            run { require(version != null) { "没有字幕版本。" }; SubtitleExportFiles.share(context, name.substringBeforeLast('.'), repository.subtitleCues(version.id), targetFormat, t.text("分享")) }
                        }, Modifier.padding(16.dp), canEdit && latest != null)
                        if (sources.size > 1) { SimoSectionLabel(t.text("配对译文")); sources.filter { it.id != selectedId }.forEach { translation ->
                            ChoiceRow(translation.label) { val version = latest; run {
                                require(version != null) { "没有字幕版本。" }; val translated = repository.subtitleVersions(translation.id).last()
                                pairing = Triple(selectedId, version.id, SubtitleTranslationMerger.pair(repository.subtitleCues(version.id), repository.subtitleCues(translated.id)))
                            } }
                        } }
                    }
                }
            }
            if (sources.isNotEmpty()) ChoiceRow(t.text("清除这个曲目的字幕"), destructive = true) {
                if (canEdit) confirm = t.text("清除字幕？") to { repository.clearTrackSubtitles(trackId); selected = null }
            }
            if (busy) SimoControlText(t.text("正在处理…"), Modifier.padding(16.dp))
            Spacer(Modifier.height(20.dp))
        }
    } }
    versionMenu?.let { version -> SimoChoiceDialog("v${version.versionNo}", { if (!busy) versionMenu = null }) {
        SimoSheetDismissGuard(enabled = !busy)
        ChoiceRow(t.text(if(version.isPinned) "取消固定" else "固定版本")) { run { repository.pinSubtitleVersion(version.id, !version.isPinned); versionMenu = null } }
        ChoiceRow(t.text("预览")) { run { preview = version to repository.subtitleCues(version.id); versionMenu = null } }
        if (!version.isBaseline && !version.isPinned && versionsBySource[version.subtitleTrackId]?.lastOrNull()?.id != version.id) ChoiceRow(t.text("删除")) { if (canEdit) { versionMenu = null; confirm = t.text("删除这个历史版本？") to { repository.deleteSubtitleVersion(version.id) } } }
    } }
    preview?.let { (version, cues) -> SimoSheet({ preview = null }, detent = SimoSheetDetent.Large) {
        SimoSheetHeader("v${version.versionNo}", { preview = null })
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(16.dp)) { items(cues) { SimoText(it.displayText, Modifier.padding(vertical = 6.dp)) } }
    } }
    pairing?.let { (source, baseline, result) -> SimoSheet({ if (!busy) pairing = null }, detent = SimoSheetDetent.Large) {
        SimoSheetDismissGuard(enabled = !busy)
        SimoSheetHeader(t.text("核对双语配对"), { if (!busy) pairing = null })
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(16.dp)) {
            items(result.warnings) { SimoText(it) }; items(result.cues) { SimoText(it.displayText, Modifier.padding(vertical = 4.dp)) }
            if (result.unmatchedTranslations.isNotEmpty()) { item { SimoText(t.text("未配对译文（原台本仍保留）")) }; items(result.unmatchedTranslations) { SimoText(it.displayText) } }
        }
        SimoPillButton(t.text("确认保存为新版本"), { run { repository.saveSubtitleVersion(source, result.cues, "双语配对", baseline); pairing = null } }, Modifier.padding(16.dp), canEdit)
    } }
    confirm?.let { (title, action) -> SimoAlertDialog(title, { if (!busy) confirm = null }) {
        SimoSheetDismissGuard(enabled = !busy)
        if (title == t.text("清除字幕？")) SimoText(t.text("会删除这个曲目的全部字幕和所有版本，无法恢复。音频文件不受影响。"), Modifier.padding(16.dp))
        ChoiceRow(t.text(if (title == t.text("清除字幕？")) "清除" else "确认"), destructive = title == t.text("清除字幕？")) { run { action(); confirm = null } }; ChoiceRow(t.text("取消")) { if (!busy) confirm = null }
    } }
}
