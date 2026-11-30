@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package io.github.reyanna.simo.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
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
internal fun BackupScreen(repository: SimoRepository, onBack: () -> Unit, onError: (String) -> Unit) {
    val context = LocalContext.current
    val manager = remember { AndroidBackupManager(context, repository) }
    val progress by manager.progress.collectAsState()
    val scope = rememberCoroutineScope()
    val t = LocalStrings.current
    var restore by remember { mutableStateOf<PreparedRestore?>(null) }
    var completed by remember { mutableStateOf<String?>(null) }
    var operationBusy by remember { mutableStateOf(false) }
    var operation by remember { mutableStateOf<Job?>(null) }
    var committing by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf(false) }
    val busy = operationBusy || progress.busy
    fun leave() {
        if (committing || pending) return
        val currentOperation = operation
        currentOperation?.cancel()
        scope.launch { currentOperation?.join(); onBack() }
    }
    SimoSheetDismissGuard(enabled = !committing && !pending)
    androidx.activity.compose.BackHandler { leave() }
    DisposableEffect(Unit) { onDispose { if (!committing) operation?.cancel() } }
    fun run(commit: Boolean = false, block: suspend () -> Unit) {
        if (operationBusy) return
        operationBusy = true; committing = commit; completed = null
        operation = scope.launch { try { PlaybackRuntime.withLibraryBackupPlaybackLock(block) }
            catch (cancelled: CancellationException) { completed = t.text("操作已取消，当前媒体库保持不变。"); throw cancelled }
            catch (failure: Exception) { onError(failure.localizedMessage ?: "操作失败。") }
            finally { operationBusy = false; committing = false; operation = null } }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) run { manager.export(uri); completed = t.text("备份已保存") }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) run { restore = manager.prepareRestore(uri) } }
    SimoPage {
        Column(Modifier.fillMaxSize()) {
            NavigationBar(t.text("整库备份与恢复"), ::leave)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (pending) {
                SimoText(t.text("恢复已准备好。关闭厮磨后重新打开，才会替换当前媒体库。"), Modifier.padding(20.dp))
                SimoPillButton(t.text("关闭厮磨"), {
                    (context as? Activity)?.finishAffinity()
                    Process.killProcess(Process.myPid())
                }, Modifier.padding(horizontal = 20.dp), enabled = !busy)
                SimoPillButton(t.text("取消待恢复操作"), { run(commit = true) {
                    withContext(NonCancellable) { AndroidBackupManager.cancelPendingRestoreBeforeStart(context); pending = false; completed = t.text("待恢复操作已取消，当前媒体库保持不变。") }
                } }, Modifier.padding(20.dp), enabled = !busy)
            } else {
            SimoText(t.text("备份包含 App 自有资料和媒体；外部文件夹和 NAS 只保留来源记录，恢复后需重新连接。"), Modifier.padding(20.dp))
            SimoGroupedCard(Modifier.padding(horizontal = 16.dp)) {
                SimoActionRow(t.text("导出整库备份"), onClick = if (busy) null else ({ export.launch("厮磨-${System.currentTimeMillis()}.simobackup") }))
                SimoSeparator()
                SimoActionRow(t.text("从备份恢复"), onClick = if (busy) null else ({ open.launch(arrayOf("*/*")) }))
            }
            if (progress.busy) { SimoText(progress.operation, Modifier.padding(20.dp)); Slider(progress.fraction, {}, enabled = false) }
            if (busy && !committing) SimoPillButton(t.text("取消操作"), { operation?.cancel() }, Modifier.padding(horizontal = 20.dp))
            completed?.let { SimoText(it, Modifier.padding(20.dp)) }
            SimoText(t.text("恢复会替换当前媒体库，不合并或重复导入。Android 备份目前仅用于 Android 版厮磨。"), Modifier.padding(20.dp))
            }
            }
        }
        restore?.let { prepared -> SimoAlertDialog(t.text("确认替换当前媒体库"), { if (!busy) run { manager.cancelRestore(prepared); restore = null } }) {
            SimoText(t.text("请先备份当前设备独有的资料。确认后进入待恢复状态，关闭并重新打开厮磨时应用备份。"), Modifier.padding(16.dp))
            SimoText("${prepared.files} · ${prepared.bytes / (1024 * 1024)} MB", Modifier.padding(16.dp))
            ChoiceRow(t.text("取消")) { run { manager.cancelRestore(prepared); restore = null } }
            ChoiceRow(t.text("确认恢复"), destructive = true) { run(commit = true) {
                withContext(NonCancellable) { manager.scheduleRestore(prepared); restore = null; pending = true }
            } }
        } }
    }
}

