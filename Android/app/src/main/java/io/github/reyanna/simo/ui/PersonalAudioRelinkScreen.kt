package io.github.reyanna.simo.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.importing.*
import io.github.reyanna.simo.playback.PlaybackRuntime
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.screens.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.*

@Composable
fun PersonalAudioRelinkScreen(repository: SimoRepository, library: LibrarySnapshot, workId: Long,
    onBack: () -> Unit, onError: (String) -> Unit, onFolderRelink: () -> Unit) {
    val context = LocalContext.current; val scope = rememberCoroutineScope(); val t = LocalStrings.current
    val coordinator = remember(repository) { PersonalAudioRelinkCoordinator(context, repository) }
    val work = library.works.firstOrNull { it.id == workId && it.libraryKind == LibraryKind.PERSONAL }
    val tracks = library.tracks.filter { it.workId == workId && !it.isVideo }.takeIf { work != null }.orEmpty()
    var pending by remember(workId) { mutableStateOf<PendingPersonalAudioRelink?>(null) }
    var selectedTrack by remember(workId) { mutableStateOf<Long?>(null) }
    var operation by remember { mutableStateOf<Job?>(null) }
    var preparing by remember { mutableStateOf(false) }; var saving by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }; var active by remember { mutableStateOf(true) }
    var revision by remember { mutableLongStateOf(0L) }
    fun discard(close: Boolean) {
        if (saving) return
        revision++; operation?.cancel(); operation = null; preparing = false; selecting = false
        val abandoned = pending; pending = null
        if (abandoned != null) scope.launch(NonCancellable) { coordinator.cancel(abandoned) }
        if (close) onBack()
    }
    DisposableEffect(workId) {
        active = true
        onDispose {
            active = false; revision++
            if (!saving) {
                operation?.cancel()
                val abandoned = pending
                if (abandoned != null) scope.launch(NonCancellable) { coordinator.cancel(abandoned) }
            }
        }
    }
    SimoSheetDismissGuard(enabled = !saving && !preparing)
    BackHandler { discard(close = true) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        selecting = false
        val trackId = selectedTrack
        if (active && uri != null && trackId != null && !saving && !preparing && pending == null) {
            val request = ++revision
            preparing = true
            operation = scope.launch {
                try {
                    val prepared = coordinator.prepare(workId, trackId, uri)
                    if (active && request == revision && isActive) pending = prepared
                    else withContext(NonCancellable) { coordinator.cancel(prepared) }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { if (active && request == revision) onError(t.text(failure.localizedMessage ?: "音频未替换。")) }
                finally { if (request == revision) { preparing = false; operation = null } }
            }
        }
    }
    fun duration(milliseconds: Long?): String {
        if (milliseconds == null || milliseconds < 0) return t.text("时长未知")
        val seconds = milliseconds / 1000
        return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60)
    }
    SimoPage { Column(Modifier.fillMaxSize()) {
        SimoSheetHeader(t.text("重新关联音频"), { discard(close = true) }, closeLabel = t.text("取消"))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SimoControlText(t.text("选择要重新关联的音频"), style = SimoTheme.typography.caption)
            if (tracks.isEmpty()) SimoText(t.text("这部作品没有可重新关联的音频。"), Modifier.testTag("personalAudioRelinkEmpty"))
            else SimoGroupedCard {
                tracks.forEachIndexed { index, track ->
                    SimoActionRow(track.displayTitle, Modifier.testTag("personalAudioRelinkTrack-${track.id}"), subtitle = "${track.fileName} · ${duration(track.durationMs)}",
                        onClick = if (preparing || saving || selecting || pending != null) null else ({ selectedTrack = track.id; selecting = true; picker.launch(arrayOf("audio/*", "application/octet-stream")) }))
                    if (index < tracks.lastIndex) SimoSeparator()
                }
            }
            SimoText(t.text("作品资料、分类、字幕编辑和时间保持不变。新音频会复制进 App 并占用空间，原文件和旧副本会保留。"), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
            if (preparing) SimoControlText(t.text("正在准备音频副本…"), Modifier.testTag("personalAudioRelinkPreparing"))
            pending?.let { selection ->
                SimoControlText(t.text("确认新文件"), style = SimoTheme.typography.caption)
                SimoGroupedCard(Modifier.testTag("personalAudioRelinkPreview")) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SimoControlText(t.text("原文件"), style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary)
                        SimoText(selection.previousFileName); SimoText(duration(selection.previousDurationMs), style = SimoTheme.typography.subheadline)
                        SimoSeparator()
                        SimoControlText(t.text("新文件"), style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary)
                        SimoText(selection.selectedFileName); SimoText(duration(selection.durationMs), style = SimoTheme.typography.subheadline)
                        SimoControlText(t.text("新增空间") + " · " + android.text.format.Formatter.formatShortFileSize(context, selection.byteCount))
                        SimoPillButton(t.text("取消这次选择"), { discard(close = false) }, Modifier.testTag("personalAudioRelinkDiscard"), !saving)
                    }
                }
                SimoText(t.text("确认后使用新音频播放。字幕时间不会自动调整，请确认新旧音频内容对应。"), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
            }
            SimoGroupedCard {
                SimoActionRow(t.text("修复外部文件夹位置…"), Modifier.testTag("personalAudioRelinkFolder"), onClick = if (preparing || saving || selecting || pending != null) null else onFolderRelink)
            }
            SimoText(t.text("原来直接关联的文件夹移动或改名时，可在这里重新配对音频与附件。"), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
            Spacer(Modifier.height(12.dp))
        }
        SimoPillButton(t.text("确认关联"), {
            val selection = pending
            if (selection != null && !preparing && !saving) {
                saving = true
                operation = scope.launch {
                    try {
                        withContext(NonCancellable) {
                            val updated = coordinator.commit(selection)
                            pending = null
                            val queueItem = runCatching { repository.queueItems(listOf(updated.mediaRef)).single() }.getOrElse {
                                QueueItem(updated.mediaRef, workId, work?.title ?: selection.expected.work.title, updated.displayTitle,
                                    android.net.Uri.fromFile(repository.ownedAsset(updated.assetRelativePath!!)).toString(), updated.fileType,
                                    updated.durationMs, category = updated.effectiveCategoryKey)
                            }
                            PlaybackRuntime.replaceAudioSource(queueItem)
                            if (active) onBack()
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { pending = null; if (active) onError(t.text(failure.localizedMessage ?: "音频未替换。")) }
                    finally { saving = false; operation = null }
                }
            }
        }, Modifier.fillMaxWidth().padding(16.dp).testTag("personalAudioRelinkConfirm"), pending != null && !saving && !preparing && !selecting)
    } }
}
