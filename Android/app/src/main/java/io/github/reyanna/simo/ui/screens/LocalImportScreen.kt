package io.github.reyanna.simo.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.importing.*
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.*

private enum class LocalImportKind(val title: String) { AUDIO("音频"), VIDEO("视频"), FOLDER("文件夹"), ZIP("ZIP 压缩包"), ATTACHMENTS("作品附件") }

@Composable
fun LocalImportScreen(repository: SimoRepository, library: LibrarySnapshot, initialLibrary: LibraryKind, appendWorkId: Long?,
    onBack: () -> Unit, onImported: () -> Unit, onError: (String) -> Unit,
    onCreateCreator: ((Long) -> Unit) -> Unit, onSoundgasm: () -> Unit, onNetwork: () -> Unit) {
    val context = LocalContext.current
    val t = LocalStrings.current
    val scope = rememberCoroutineScope()
    val importer = remember { ImportCoordinator(context, repository) }
    val progress by importer.progress.collectAsState()
    var preview by remember { mutableStateOf<ImportPreview?>(null) }
    var kind by remember { mutableStateOf(if (initialLibrary == LibraryKind.PERSONAL && appendWorkId == null) LocalImportKind.AUDIO else LocalImportKind.FOLDER) }
    var libraryKind by remember { mutableStateOf(initialLibrary) }
    var grouping by remember { mutableStateOf(ImportGrouping.AUTOMATIC) }
    var choosing by remember { mutableStateOf<String?>(null) }
    var creatorId by remember { mutableStateOf<Long?>(null) }
    var independent by remember { mutableStateOf(false) }
    var duplicate by remember { mutableStateOf(false) }
    var checkingDuplicate by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var committing by remember { mutableStateOf(false) }
    var operation by remember { mutableStateOf<Job?>(null) }
    var conflictConfirmation by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf<Set<String>>(emptySet()) }
    val actualGrouping = if (appendWorkId != null) ImportGrouping.WHOLE_FOLDER else if (kind in setOf(LocalImportKind.AUDIO, LocalImportKind.VIDEO)) ImportGrouping.EACH_FILE else grouping
    val groups = remember(preview, actualGrouping) { preview?.let { importer.grouped(it, actualGrouping) }.orEmpty() }
    val groupTitles = groups.keys.map { name ->
        MediaImportRules.metadata(name.ifBlank { preview?.title.orEmpty() }.substringAfterLast('/').let { if (actualGrouping == ImportGrouping.EACH_FILE) it.substringBeforeLast('.') else it }).title
    }
    val conflicts = groupTitles.filter { name -> groupTitles.count { it == name } > 1 || library.works.any { it.libraryKind == libraryKind && it.title == name } }.distinct()
    var scripts by remember(preview?.id, actualGrouping) { mutableStateOf<ImportScriptPreview?>(null) }
    var scriptProblem by remember(preview?.id, actualGrouping) { mutableStateOf<String?>(null) }
    LaunchedEffect(preview?.id, actualGrouping) {
        scripts = null; scriptProblem = null
        val selected = preview ?: return@LaunchedEffect
        try { scripts = if (appendWorkId == null) importer.scriptPreview(selected, actualGrouping) else ImportScriptPreview() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { scriptProblem = failure.localizedMessage ?: t.text("无法读取台本。") }
    }
    val canCommit = !busy && !checkingDuplicate && scripts != null && preview != null && (appendWorkId != null || groups.isNotEmpty()) && (!duplicate || independent)
    SimoSheetDismissGuard(enabled = !busy)
    LaunchedEffect(preview?.id, libraryKind, library.revision) {
        checkingDuplicate = true
        try { duplicate = preview?.archiveSha256.orEmpty().any { repository.hasImportedArchive(it, libraryKind) } }
        finally { checkingDuplicate = false }
    }
    DisposableEffect(Unit) {
        onDispose {
            operation?.cancel()
            val abandoned = preview
            if (abandoned != null) scope.launch(NonCancellable) { importer.cancel(abandoned) }
        }
    }
    fun runPreparation(block: suspend () -> ImportPreview) {
        if (busy) return
        busy = true
        operation = scope.launch {
            try {
                preview?.let { importer.cancel(it) }; preview = null; independent = false; expanded = emptySet()
                val result = block()
                try {
                    when (kind) {
                        LocalImportKind.AUDIO -> require(result.candidates.all { it.type in ImportCoordinator.mediaTypes && it.type !in ImportCoordinator.videoTypes }) { t.text("所选文件中包含不支持的音频，请重新选择。") }
                        LocalImportKind.VIDEO -> require(result.candidates.all { it.type in ImportCoordinator.videoTypes }) { t.text("所选文件中包含非视频文件，请重新选择视频。") }
                        LocalImportKind.ZIP -> require(result.archiveSha256.size == 1) { t.text("请选择 ZIP 压缩包。") }
                        else -> Unit
                    }
                    preview = result
                } catch (failure: Throwable) { withContext(NonCancellable) { importer.cancel(result) }; throw failure }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { onError(failure.localizedMessage ?: t.text("无法准备导入。")) }
            finally { busy = false; operation = null }
        }
    }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) runPreparation { importer.prepareDocuments(uris, libraryKind, allowAttachments = appendWorkId != null) }
    }
    val archive = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runPreparation { importer.prepareDocuments(listOf(uri), libraryKind, allowAttachments = appendWorkId != null) }
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) runPreparation {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            importer.prepareFolder(uri, libraryKind, forRelink = appendWorkId != null)
        }
    }
    fun select() {
        when (kind) {
            LocalImportKind.AUDIO -> documents.launch(arrayOf("audio/*"))
            LocalImportKind.VIDEO -> documents.launch(arrayOf("video/*"))
            LocalImportKind.FOLDER -> folder.launch(null)
            LocalImportKind.ZIP -> archive.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
            LocalImportKind.ATTACHMENTS -> documents.launch(arrayOf("*/*"))
        }
    }
    fun commit() {
        val selected = preview?.copy(library = libraryKind) ?: return
        if (!canCommit) return
        val selectedGrouping = actualGrouping
        val chosenCreator = creatorId
        val independentCopy = independent
        committing = true; busy = true
        operation = scope.launch {
            try {
                if (appendWorkId != null) importer.append(selected, appendWorkId)
                else importer.commit(selected, selectedGrouping, null, chosenCreator, independentCopy, t.text("{#0} · 副本 {#1}"))
                preview = null; onImported()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                // A failed promotion may already have consumed the staging folder.
                if (selected.stagingDirectory?.exists() == false) preview = null
                onError(failure.localizedMessage ?: t.text("导入未完成。"))
            } finally { committing = false; busy = false; operation = null }
        }
    }
    SimoPage {
        Column(Modifier.fillMaxSize()) {
            NavigationBar(t.text(if (appendWorkId == null) "导入作品" else "添加媒体"), { if (!busy) onBack() })
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (appendWorkId == null) {
                    SimoGroupedCard {
                        ChoiceRow(t.text("从 Soundgasm 链接导入")) { if (!busy) onSoundgasm() }
                    }
                    SimoControlText(t.text("导入到"))
                    SimoGroupedCard { ProvideSimoControlScale {
                        SimoActionRow(t.text("媒体库"), subtitle = t.text(if (libraryKind == LibraryKind.COLLECTION) "社团音声" else "个人音声"), onClick = { if (!busy) choosing = "library" })
                        if (libraryKind == LibraryKind.PERSONAL) {
                            SimoSeparator()
                            SimoActionRow(t.text("创作者"), subtitle = library.creators.firstOrNull { it.id == creatorId }?.name ?: t.text("暂不指定"), onClick = { if (!busy) choosing = "creator" })
                            ChoiceRow(t.text("新建创作者")) { if (!busy) onCreateCreator { creatorId = it } }
                        }
                    } }
                }
                SimoGroupedCard { ProvideSimoControlScale {
                    SimoActionRow(t.text("选择类型"), subtitle = t.text(kind.title), onClick = { if (!busy) choosing = "kind" })
                } }
                SimoPillButton(t.text(if (preview == null) "选择文件" else "重新选择"), ::select, enabled = !busy)
                SimoText(t.text(when (kind) {
                    LocalImportKind.AUDIO -> "每个音频建立一个作品，文件复制进 App，原文件保持原样。"
                    LocalImportKind.VIDEO -> "每个视频建立一个作品（可多选），原视频复制进 App，原文件保持原样。"
                    LocalImportKind.ZIP -> "支持普通 ZIP，暂不支持密码和分卷包。解压完成后先预览，确认才加入媒体库。"
                    LocalImportKind.FOLDER -> "直接关联所选文件夹中的原文件。以后改名或移动，可在作品菜单重新关联。"
                    LocalImportKind.ATTACHMENTS -> "添加到当前作品，原文件保持不变。"
                }), style = if (SimoDynamicType.isAccessibility) SimoTheme.typography.footnote else SimoTheme.typography.body)
                preview?.let { prepared ->
                    SimoControlText(prepared.selectedNames.joinToString("\n"), style = SimoTheme.typography.subheadline, maxLines = 2)
                    if (appendWorkId == null && kind in setOf(LocalImportKind.FOLDER, LocalImportKind.ZIP)) {
                        SimoControlText(t.text("作品划分"))
                        SimoGroupedCard {
                            ImportGrouping.entries.forEach { choice -> ChoiceRow(t.text(when (choice) { ImportGrouping.AUTOMATIC -> "按目录自动判断"; ImportGrouping.WHOLE_FOLDER -> "整个文件夹算一个作品"; ImportGrouping.SUBFOLDERS -> "每个子文件夹一个作品"; ImportGrouping.EACH_FILE -> "每个音频/视频文件算一个作品" }), selected = grouping == choice) { if (!busy) grouping = choice } }
                        }
                    }
                    if (prepared.archiveSha256.isNotEmpty() && appendWorkId == null) {
                        if (duplicate) SimoText(t.text("这个 ZIP 已导入当前媒体库。再次导入需建立独立副本，已有作品不会改动。"))
                        ChoiceRow(t.text("作为独立副本导入"), selected = independent) { if (!busy) independent = !independent }
                    }
                    SimoControlText(t.text("导入预览"))
                    groups.entries.forEachIndexed { index, entry ->
                        val tracks = if (actualGrouping == ImportGrouping.EACH_FILE) entry.value else MediaImportRules.chosenVariants(entry.value, entry.key, actualGrouping == ImportGrouping.AUTOMATIC)
                        val prefix = entry.key.takeIf { it.isNotBlank() && actualGrouping != ImportGrouping.EACH_FILE }?.plus("/")
                        val companions = if (actualGrouping == ImportGrouping.EACH_FILE) MediaImportRules.companions(entry.value.single(), prepared.candidates) else prepared.candidates.filter { prefix == null || it.relativePath.startsWith(prefix) }
                        val attachments = companions.filter { it.type in ImportCoordinator.attachmentTypes }
                        val subtitles = companions.filter { it.type in ImportCoordinator.subtitleTypes }
                        SimoGroupedCard {
                            ProvideSimoControlScale { SimoActionRow(groupTitles[index], subtitle = t.text("{#0} 首曲目", tracks.size), onClick = { expanded = if (entry.key in expanded) expanded - entry.key else expanded + entry.key }) }
                            SimoControlText(t.text("附件 {#0} · 字幕文件 {#1}", attachments.size, subtitles.size), Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                            if (entry.key in expanded) (tracks + attachments + subtitles).distinctBy { it.relativePath }.forEach { SimoText(it.relativePath, Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
                        }
                    }
                    if (appendWorkId == null) SimoGroupedCard {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (scripts == null) SimoText(scriptProblem ?: t.text("正在核对字幕和 PDF 台本…"))
                            scripts?.let { result ->
                                SimoText(t.text("自动配对字幕 {#0} 首 · PDF 台本 {#1} 首", result.sidecarMatchedTracks, result.pdfMatchedTracks))
                                if (result.unmatchedSubtitleFiles.isNotEmpty()) SimoText(t.text("有 {#0} 个字幕文件未匹配音轨，可导入后从作品台本入口核对。", result.unmatchedSubtitleFiles.size) + "\n" + result.unmatchedSubtitleFiles.joinToString("\n"))
                                if (result.pdfNeedsReview.isNotEmpty()) SimoText(t.text("以下 PDF 需要导入后手动核对：") + "\n" + result.pdfNeedsReview.joinToString("\n"))
                                result.notes.forEach { (path, reason) -> SimoText(path + "：" + t.text(reason), style = SimoTheme.typography.footnote) }
                            }
                        }
                    }
                    if (appendWorkId != null && groups.isEmpty()) prepared.candidates.filter { it.type in ImportCoordinator.attachmentTypes }.forEach { SimoText(it.name) }
                    if (conflicts.isNotEmpty() && appendWorkId == null && !independent) SimoText(t.text("以下作品与已有名称重复，请核对后导入：") + "\n" + conflicts.joinToString("\n"))
                }
                if (busy) {
                    SimoText(progress.name.ifBlank { t.text("正在处理…") })
                    if (!committing) SimoPillButton(t.text("取消"), { operation?.cancel() })
                }
                if (appendWorkId == null) {
                    SimoGroupedCard {
                        ChoiceRow(t.text("NAS 与网络来源")) { if (!busy) onNetwork() }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            SimoPillButton(t.text("确认导入"), { if (conflicts.isNotEmpty() && appendWorkId == null && !independent) conflictConfirmation = true else commit() }, Modifier.fillMaxWidth().padding(16.dp), enabled = canCommit)
        }
        choosing?.let { selection -> SimoChoiceDialog(t.text(when (selection) { "library" -> "媒体库"; "creator" -> "创作者"; else -> "选择类型" }), { choosing = null }) {
            when (selection) {
                "library" -> LibraryKind.entries.forEach { choice -> ChoiceRow(t.text(if (choice == LibraryKind.COLLECTION) "社团音声" else "个人音声"), selected = libraryKind == choice) { libraryKind = choice; choosing = null } }
                "creator" -> {
                    ChoiceRow(t.text("暂不指定"), selected = creatorId == null) { creatorId = null; choosing = null }
                    library.creators.forEach { creator -> ChoiceRow(creator.name, selected = creatorId == creator.id) { creatorId = creator.id; choosing = null } }
                }
                else -> LocalImportKind.entries.filter { appendWorkId != null || it != LocalImportKind.ATTACHMENTS }.forEach { option -> ChoiceRow(t.text(option.title), selected = kind == option) {
                    if (kind != option) {
                        val old = preview; preview = null; kind = option; independent = false
                        if (old != null) scope.launch { importer.cancel(old) }
                    }
                    choosing = null
                } }
            }
        } }
        if (conflictConfirmation) SimoAlertDialog(t.text("确认同名作品"), { conflictConfirmation = false }) {
            SimoText(t.text("名称相同可能是同一个作品。继续导入前，请确认已选择正确的文件和作品划分。"), Modifier.padding(16.dp))
            ChoiceRow(t.text("取消")) { conflictConfirmation = false }
            ChoiceRow(t.text("继续导入")) { conflictConfirmation = false; commit() }
        }
    }
}
