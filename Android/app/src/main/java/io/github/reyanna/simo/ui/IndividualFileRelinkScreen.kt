package io.github.reyanna.simo.ui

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
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.*

@Composable
fun IndividualFileRelinkScreen(repository: SimoRepository, workId: Long, ref: MediaRef, onBack: () -> Unit, onError: (String) -> Unit) {
    val t = LocalStrings.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var expected by remember(workId,ref) { mutableStateOf<IndividualFileLinkSnapshot?>(null) }
    var selected by remember(workId,ref) { mutableStateOf<SelectedExternalFile?>(null) }
    var busy by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    SimoSheetDismissGuard(enabled = !busy && !selecting)
    LaunchedEffect(workId,ref) { try { expected = repository.individualFileLinkSnapshot(workId,ref) } catch (failure: Exception) { onError(t.text(failure.message.orEmpty())) } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        selecting = false
        if (uri != null) { busy = true; scope.launch { try {
            val candidate = withContext(Dispatchers.IO) { SelectedExternalFile.read(context,uri) }
            require(expected?.accepts(candidate.name) == true) { "请选择与原音轨或附件类型相同的文件。" }
            selected = candidate
        } catch (failure: Exception) { onError(t.text(failure.message.orEmpty())) } finally { busy = false } } }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SimoSheetHeader(t.text("重新关联单个文件"), { if (!busy) onBack() },closeLabel = t.text("取消"))
        SimoText(expected?.name.orEmpty())
        SimoPillButton(t.text("选择对应文件"), { selecting = true; picker.launch(arrayOf("*/*")) },Modifier.testTag("individualRelinkChoose"),enabled = expected != null && !busy && !selecting)
        selected?.let { SimoText(it.name,Modifier.testTag("individualRelinkSelection")) }
        SimoText(t.text("只关联这个文件的位置，不复制文件。保留原有字幕、排序与播放记录，其余音轨和附件不变。"),style = SimoTheme.typography.footnote,color = SimoTheme.colors.secondary)
        SimoPillButton(t.text("保存"), {
            val snapshot = expected; val file = selected
            if (snapshot != null && file != null) { busy = true; scope.launch {
                try { withContext(NonCancellable) {
                    commitIndividualFileLink(context,repository,snapshot,file)
                    if (snapshot.track != null || snapshot.attachment?.kind == "video") {
                        try { PlaybackRuntime.replaceLinkedFileSource(repository.queueItems(listOf(ref)).single()) }
                        catch (failure: Exception) { onError(t.text("文件已重新关联。当前播放未能更新，请重新打开这条音轨或视频。")) }
                    }
                }; onBack() }
                catch (failure: Exception) { onError(t.text(failure.message.orEmpty())) }
                finally { busy = false }
            } }
        },Modifier.testTag("individualRelinkSave"),enabled = expected != null && selected != null && !busy && !selecting)
    }
}
