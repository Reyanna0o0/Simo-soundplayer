@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package io.github.reyanna.simo.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.graphics.BitmapFactory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.network.*
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.net.URI
import java.util.UUID
import java.io.File

@Composable
fun NetworkSourcesScreen(
    repository: SimoRepository,
    snapshot: LibrarySnapshot,
    onBack: () -> Unit,
    onImported: (Long) -> Unit,
    onError: (String) -> Unit,
    onCatalog: (() -> Unit)? = null,
) {
    val strings = LocalStrings.current
    val context = LocalContext.current
    val credentials = remember(context) { CredentialStore(context) }
    val access = remember(credentials) { NetworkResourceAccess(credentials) }
    val scope = rememberCoroutineScope()
    var browser by remember { mutableStateOf<NetworkSource?>(null) }
    var editor by remember { mutableStateOf<NetworkSource?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var disabling by remember { mutableStateOf<NetworkSource?>(null) }
    val back = { if (browser != null) browser = null else onBack() }
    BackHandler(onBack = back)

    SimoPage {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, strings.text("返回"), tint = SimoTheme.colors.iconTint) }
                SimoText(browser?.name ?: strings.text("网络来源"), style = SimoTheme.typography.headline, color = SimoTheme.colors.titleInk)
            }
            val source = browser
            if (source != null) {
                NetworkBrowser(repository, snapshot, source, access, onImported, onError)
            } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    SimoGroupedCard {
                        SimoActionRow(strings.text("添加网络来源"), onClick = { editor = null; showEditor = true })
                        if (onCatalog!=null) SimoActionRow(strings.text("NAS 作品索引"), onClick=onCatalog)
                    }
                    SimoText(strings.text("连接 NAS、电脑共享目录或网络音频后，手动选择作品导入个人音声或社团作品。只有选中的文件会加入媒体库。"), Modifier.padding(10.dp), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
                    SimoSectionLabel(strings.text("已保存的来源"))
                }
                items(snapshot.networkSources, key = { it.id }) { saved ->
                    SimoGroupedCard {
                        SimoActionRow(saved.name, subtitle = if (saved.enabled) protocolName(saved.kind) else strings.text("已停用 · 作品保留"), onClick = if (saved.enabled) ({ browser = saved }) else null)
                        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                            NetworkTextButton(onClick = { editor = saved; showEditor = true }) { SimoText(strings.text("编辑或重新绑定")) }
                            if (saved.enabled) NetworkTextButton(onClick = { disabling = saved }) { SimoText(strings.text("停用并清除凭据")) }
                        }
                    }
                }
                if (snapshot.networkSources.isEmpty()) item { SimoText(strings.text("还没有网络来源"), color = SimoTheme.colors.secondary) }
                item { SimoText(strings.text("来源离线时仍可浏览已导入的作品资料和缓存封面。停用来源会清除登录凭据并保留作品，编辑后可重新连接。"), Modifier.padding(10.dp), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary) }
            }
        }
    }

    if (showEditor) NetworkSourceEditor(repository, credentials, editor, onDismiss = { showEditor = false }, onError = onError)
    disabling?.let { selected ->
        NetworkAlert(onDismissRequest = { disabling = null }, title = { SimoText(strings.text("停用网络来源？")) },
            text = { SimoText(strings.text("保留已导入的作品、字幕、收听记录和封面。重新填写凭据并连接后可继续访问原文件。")) },
            confirmButton = { NetworkTextButton(onClick = {
                disabling = null
                scope.launch {
                    try {
                        repository.disableNetworkSource(selected.id)
                        withContext(NonCancellable + Dispatchers.IO) { selected.credentialReference?.let(credentials::remove) }
                    } catch (error: Exception) { if (error !is CancellationException) onError(strings.text(error.message ?: "无法完成操作")) }
                }
            }) { SimoText(strings.text("停用并清除凭据")) } },
            dismissButton = { NetworkTextButton(onClick = { disabling = null }) { SimoText(strings.text("取消")) } })
    }
}

private fun protocolName(kind: SourceKind): String = when (kind) { SourceKind.SMB -> "SMB"; SourceKind.WEBDAV -> "WebDAV"; else -> "HTTP / HTTPS" }

private data class RebindPreview(val draft: NetworkSource, val credential: NetworkCredential?, val resources: Map<Long, NetworkTrackResource>, val files: List<String>)

@Composable
private fun NetworkSourceEditor(repository: SimoRepository, credentials: CredentialStore, original: NetworkSource?, onDismiss: () -> Unit, onError: (String) -> Unit) {
    val strings = LocalStrings.current
    val scope = rememberCoroutineScope()
    val id = remember { original?.id ?: UUID.randomUUID().toString() }
    var name by remember { mutableStateOf(original?.name.orEmpty()) }
    var kind by remember { mutableStateOf(original?.kind ?: SourceKind.SMB) }
    var address by remember { mutableStateOf(original?.let(::sourceAddress).orEmpty()) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var domain by remember { mutableStateOf("") }
    var existingPassword by remember { mutableStateOf(false) }
    var allowsHttp by remember { mutableStateOf(original?.allowsInsecureHttp ?: false) }
    var encryption by remember { mutableStateOf(original?.requiresSmbEncryption ?: false) }
    var busy by remember { mutableStateOf(false) }
    var committing by remember { mutableStateOf(false) }
    var credentialLoaded by remember { mutableStateOf(original?.credentialReference == null) }
    var task by remember { mutableStateOf<Job?>(null) }
    var preview by remember { mutableStateOf<RebindPreview?>(null) }
    var validation by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(original?.id) {
        try {
            withContext(Dispatchers.IO) { credentials.get(original?.credentialReference) }?.use {
                username = it.username; domain = it.domain; existingPassword = true
            }
        } catch (error: Exception) { if (error !is CancellationException) onError(strings.text(error.message ?: "无法完成操作")) }
        finally { credentialLoaded = true }
    }
    DisposableEffect(Unit) { onDispose { task?.cancel(); preview?.credential?.close() } }

    suspend fun persist(draft: NetworkSource, credential: NetworkCredential?, resources: Map<Long, NetworkTrackResource>?) = withContext(NonCancellable) {
        committing = true
        var prior: NetworkCredential? = null
        try {
            if (original != null && repository.networkSources().none { it.id == original.id && it.revision == original.revision }) throw NetworkAccessException(NetworkFailure.CHANGED)
            prior = withContext(Dispatchers.IO) { credentials.get(original?.credentialReference) }
            withContext(Dispatchers.IO) {
                if (draft.credentialReference != null && credential != null) credentials.put(draft.credentialReference, credential)
            }
            try {
                if (resources != null && original != null) repository.rebindNetworkSource(draft, original.revision, resources)
                else repository.saveNetworkSource(draft)
            } catch (failure: Exception) {
                withContext(NonCancellable + Dispatchers.IO) {
                    if (draft.credentialReference != null) {
                        if (prior != null && draft.credentialReference == original?.credentialReference) credentials.put(draft.credentialReference, prior!!)
                        else credentials.remove(draft.credentialReference)
                    }
                }
                throw failure
            }
            if (original?.credentialReference != null && original.credentialReference != draft.credentialReference) withContext(NonCancellable + Dispatchers.IO) { credentials.remove(original.credentialReference) }
            onDismiss()
        } finally { prior?.close(); credential?.close(); committing = false }
    }

    fun connectAndSave() {
        task = scope.launch {
            busy = true; validation = null
            var pending: NetworkCredential? = null
            try {
                if (username.isBlank() && password.isNotEmpty()) throw NetworkAccessException(NetworkFailure.AUTHENTICATION)
                if (username.isNotBlank()) {
                    val retained = if (password.isEmpty() && existingPassword) withContext(Dispatchers.IO) { credentials.get(original?.credentialReference) } else null
                    val chars = if (retained != null) retained.password else password.toCharArray()
                    try { pending = NetworkCredential(username.trim(), chars, if (kind == SourceKind.SMB) domain.trim() else "") }
                    finally { if (retained == null) chars.fill('\u0000'); retained?.close() }
                }
                val draft = draftSource(original, id, name, kind, address, if (pending == null) null else "network-source-$id", allowsHttp, encryption)
                val supplied = pending
                val temporary = CredentialProvider { reference -> if (reference == null || supplied == null) null else NetworkCredential(supplied.username, supplied.password, supplied.domain) }
                val access = NetworkResourceAccess(temporary)
                access.list(draft)
                val locationChanged = original != null && (original.kind != draft.kind || original.endpoint != draft.endpoint || original.directHttpPath != draft.directHttpPath)
                if (locationChanged) {
                    val old = original!!
                    val tracks = repository.works().filter { it.sourceId == old.librarySourceId }.flatMap { repository.tracks(it.id) }
                    val records = tracks.mapNotNull { track -> repository.networkTrackResource(track.id)?.takeIf { it.sourceId == old.id }?.let { track to it } }
                    if (draft.kind == SourceKind.HTTP && records.size > 1) throw NetworkAccessException(NetworkFailure.INVALID_ADDRESS)
                    val updated = LinkedHashMap<Long, NetworkTrackResource>()
                    val lines = ArrayList<String>()
                    for ((track, resource) in records) {
                        val path = if (draft.kind == SourceKind.HTTP) draft.directHttpPath!! else resource.relativePath
                        val metadata = access.inspect(draft, path)
                        if (metadata.isDirectory) throw NetworkAccessException(NetworkFailure.INVALID_PATH)
                        val oldSize = resource.expectedRevision?.size ?: resource.byteCount
                        if (oldSize != null && metadata.revision.size != null && oldSize != metadata.revision.size) {
                            validation = "${track.fileName}: ${oldSize} → ${metadata.revision.size} B"
                            throw NetworkAccessException(NetworkFailure.CHANGED)
                        }
                        updated[track.id] = NetworkTrackResource(old.id, path, metadata.revision, metadata.revision.size)
                        lines.add("${track.fileName} · ${metadata.revision.size?.let { "$it B" } ?: "—"}")
                    }
                    preview = RebindPreview(draft, pending, updated, lines)
                    pending = null
                } else { val owned = pending; pending = null; persist(draft, owned, null) }
            } catch (failure: Exception) { if (failure !is CancellationException) onError(strings.text(failure.message ?: "无法完成操作")) }
            finally { pending?.close(); busy = false }
        }
    }

    NetworkFormSheet(onDismissRequest = { if (!committing) { task?.cancel(); onDismiss() } }, dismissEnabled = !committing, title = { SimoText(strings.text(if (original == null) "添加网络来源" else "编辑网络来源")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                NetworkField(name, { name = it }, label = { SimoText(strings.text("来源名称")) }, enabled = !busy, singleLine = true)
                SegmentedChoices(listOf(SourceKind.SMB, SourceKind.HTTP, SourceKind.WEBDAV).map { it.name to protocolName(it) }, kind.name) {
                    if (!busy) kind = SourceKind.valueOf(it)
                }
                NetworkField(address, { address = it }, label = { SimoText(strings.text("连接位置")) }, enabled = !busy, maxLines = 4)
                SimoText(strings.text(if (kind == SourceKind.HTTP) "HTTP 请填写一个音频文件的直接地址，不支持网页列表。" else "只浏览你指定的共享目录，不扫描整个服务器。"), style = MaterialTheme.typography.bodySmall)
                NetworkField(username, { username = it }, label = { SimoText(strings.text("用户名（可选）")) }, enabled = !busy && credentialLoaded, singleLine = true)
                NetworkField(password, { password = it }, label = { SimoText(strings.text("密码")) }, visualTransformation = PasswordVisualTransformation(), enabled = !busy && credentialLoaded, singleLine = true,
                    supportingText = if (existingPassword) ({ SimoText(strings.text("留空保留原密码")) }) else null)
                if (kind == SourceKind.SMB) NetworkField(domain, { domain = it }, label = { SimoText(strings.text("域（可选）")) }, enabled = !busy, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val label = strings.text(if (kind == SourceKind.SMB) "要求 SMB 连接加密" else "允许此来源使用 HTTP")
                    SimoText(label, Modifier.weight(1f))
                    SimoSwitch(if (kind == SourceKind.SMB) encryption else allowsHttp, { if (kind == SourceKind.SMB) encryption = it else allowsHttp = it }, enabled = !busy, label = label)
                }
                SimoText(strings.text(if (kind == SourceKind.SMB) "服务器不支持加密时连接会失败，不会自动降低要求。" else "HTTPS 使用系统证书验证。HTTP 不加密，仅在你信任的网络中启用。"), style = MaterialTheme.typography.bodySmall)
                if (original != null) SimoText(strings.text("修改连接地址会重新绑定现有来源，保留作品与音轨编号。新位置应包含相同的原文件；不会自动添加目录内的其他作品。"), style = MaterialTheme.typography.bodySmall)
                validation?.let { SimoText(it, color = MaterialTheme.colorScheme.error) }
                if (busy) { CircularProgressIndicator(); SimoText(strings.text("正在连接并核对文件…")) }
            }
        },
        confirmButton = { NetworkTextButton(onClick = ::connectAndSave, enabled = !busy && credentialLoaded && name.isNotBlank() && address.isNotBlank()) { SimoText(strings.text("连接并保存")) } },
        dismissButton = { NetworkTextButton(onClick = { task?.cancel(); onDismiss() }, enabled = !committing) { SimoText(strings.text("取消")) } })

    preview?.let { checked ->
        NetworkAlert(onDismissRequest = { if (!busy) { checked.credential?.close(); preview = null } }, title = { SimoText(strings.text("确认重新绑定来源？")) },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SimoText(strings.text("请确认新位置存放同一批原文件。会检查已导入音轨的位置，保留作品与音轨编号，不导入其他文件。"))
                checked.files.forEach { SimoText(it, style = MaterialTheme.typography.bodySmall) }
                if (busy) CircularProgressIndicator()
            } },
            confirmButton = { NetworkTextButton(onClick = {
                task = scope.launch {
                    busy = true
                    try { persist(checked.draft, checked.credential, checked.resources); preview = null }
                    catch (failure: Exception) { if (failure !is CancellationException) onError(strings.text(failure.message ?: "无法完成操作")); preview = null }
                    finally { busy = false }
                }
            }, enabled = !busy) { SimoText(strings.text("核对并重新绑定")) } },
            dismissButton = { NetworkTextButton(onClick = { checked.credential?.close(); preview = null }, enabled = !busy) { SimoText(strings.text("取消")) } })
    }
}

@Composable
private fun NetworkBrowser(repository: SimoRepository, snapshot: LibrarySnapshot, source: NetworkSource, access: NetworkResourceAccess, onImported: (Long) -> Unit, onError: (String) -> Unit) {
    val strings = LocalStrings.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var path by remember(source.id) { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var entries by remember { mutableStateOf(emptyList<NetworkEntry>()) }
    val selected = remember(source.id) { mutableStateMapOf<String, NetworkEntry>() }
    var showImport by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") }
    var library by remember { mutableStateOf(LibraryKind.from(snapshot.settings["library.current"])) }
    var creatorId by remember { mutableStateOf<Long?>(null) }
    var importing by remember { mutableStateOf(false) }
    var committing by remember { mutableStateOf(false) }
    var importJob by remember { mutableStateOf<Job?>(null) }
    var cover by remember { mutableStateOf<File?>(null) }
    var coverJob by remember { mutableStateOf<Job?>(null) }
    var copyingCover by remember { mutableStateOf(false) }
    var coverRequest by remember { mutableLongStateOf(0L) }
    fun clearCover() { coverRequest++; coverJob?.cancel(); coverJob = null; cover?.delete(); cover = null; copyingCover = false }
    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && showImport && !importing) {
            coverJob?.cancel(); copyingCover = true; val request = ++coverRequest
            coverJob = scope.launch {
                val candidate = File(context.cacheDir, "network-cover-${UUID.randomUUID()}.image")
                var accepted = false
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { input -> candidate.outputStream().use { output ->
                            val buffer = ByteArray(65536); var count = 0L
                            while (true) {
                                ensureActive(); val n = input.read(buffer); if (n < 0) break
                                count += n; require(count <= 50L * 1024 * 1024 && candidate.parentFile!!.usableSpace > 128L * 1024 * 1024) { "图片过大或可用空间不足。" }
                                output.write(buffer, 0, n)
                            }
                        } } ?: error("无法读取图片。")
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(candidate.path, bounds)
                        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "无法读取这张图片，请重新选择。" }
                    }
                    ensureActive()
                    if (showImport && request == coverRequest) { cover?.delete(); cover = candidate; accepted = true }
                } catch (failure: Exception) { if (failure !is CancellationException) onError(strings.text(failure.message ?: "无法读取图片。")) }
                finally { if (!accepted) candidate.delete(); if (request == coverRequest) copyingCover = false }
            }
        }
    }
    val currentSource by rememberUpdatedState(snapshot.networkSources.firstOrNull { it.id == source.id && it.enabled })

    LaunchedEffect(source.id, source.revision, path, refresh) {
        busy = true; entries = emptyList()
        try {
            if (currentSource?.revision != source.revision) throw NetworkAccessException(NetworkFailure.CHANGED)
            entries = access.list(source, path).sortedWith(compareByDescending<NetworkEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
        } catch (failure: Exception) { if (failure !is CancellationException) onError(strings.text(failure.message ?: "读取未完成")) }
        finally { busy = false }
    }
    DisposableEffect(Unit) { onDispose { importJob?.cancel(); clearCover() } }
    BackHandler(enabled = path.isNotEmpty() && !showImport) { path = path.substringBeforeLast('/', "") }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { SimoGroupedCard {
            if (path.isNotEmpty()) SimoActionRow(strings.text("返回上级"), onClick = if (busy) null else ({ path = path.substringBeforeLast('/', "") }))
            SimoActionRow(path.ifEmpty { source.name }, subtitle = strings.text("点文件夹进入，勾选音频后作为一个作品导入。只读取当前这一层，不自动递归扫描。"))
            SimoActionRow(strings.text("刷新"), onClick = if (busy) null else ({ refresh++ }))
        } }
        if (busy) item { Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(24.dp)); Spacer(Modifier.width(8.dp)); SimoText(strings.text("正在读取目录…")) } }
        items(entries.filter { it.isDirectory || it.name.substringAfterLast('.', "").lowercase() in setOf("mp3", "m4a", "wav") }, key = { it.relativePath }) { entry ->
            SimoGroupedCard {
                SimoActionRow(entry.name, subtitle = entry.revision.size?.let { "$it B" }, onClick = if (busy) null else ({
                    if (entry.isDirectory) path = entry.relativePath
                    else if (selected.containsKey(entry.relativePath)) selected.remove(entry.relativePath)
                    else if (selected.size < 500) selected[entry.relativePath] = entry
                }), leading = {
                    if (entry.isDirectory) Icon(Icons.Default.Folder, null, tint = SimoTheme.colors.iconTint)
                    else Checkbox(selected.containsKey(entry.relativePath), onCheckedChange = null)
                })
            }
        }
        if (!busy && entries.none { it.isDirectory || it.name.substringAfterLast('.', "").lowercase() in setOf("mp3", "m4a", "wav") }) item { SimoText(strings.text("当前目录没有 MP3、M4A 或 WAV 文件。"), color = SimoTheme.colors.secondary) }
        if (selected.isNotEmpty()) item { SimoGroupedCard {
            SimoActionRow(strings.text("已选音频 · {#0}", selected.size))
            SimoActionRow(strings.text("作为一个作品导入…"), onClick = if (busy) null else ({ title = if (selected.size == 1) selected.values.first().name.substringBeforeLast('.') else path.substringAfterLast('/').ifEmpty { source.name }; showImport = true }))
            SimoActionRow(strings.text("取消全部选择"), onClick = { selected.clear() })
        } }
    }
    if (showImport) NetworkFormSheet(dismissEnabled = !committing, onDismissRequest = { if (!committing) { importJob?.cancel(); clearCover(); showImport = false } }, title = { SimoText(strings.text("导入网络作品")) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            NetworkField(title, { title = it }, label = { SimoText(strings.text("作品名称")) }, enabled = !importing)
            SegmentedChoices(LibraryKind.entries.map { it.raw to strings.text(if (it == LibraryKind.PERSONAL) "个人音声" else "社团作品") }, library.raw) {
                if (!importing) library = LibraryKind.from(it)
            }
            if (library == LibraryKind.PERSONAL) {
                SimoText(strings.text("创作者"))
                Row(Modifier.clickable(enabled = !importing) { creatorId = null }, verticalAlignment = Alignment.CenterVertically) { RadioButton(creatorId == null, null); SimoText(strings.text("待填写")) }
                snapshot.creators.forEach { creator -> Row(Modifier.clickable(enabled = !importing) { creatorId = creator.id }, verticalAlignment = Alignment.CenterVertically) { RadioButton(creatorId == creator.id, null); SimoText(creator.name) } }
                SimoText(strings.text("个人音声使用创作者图片。"), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
            } else {
                SimoSectionLabel(strings.text("作品封面"))
                cover?.let { image -> MediaCover(image, Modifier.fillMaxWidth().height(160.dp), obscured = false) }
                NetworkTextButton(onClick = { coverPicker.launch("image/*") }, enabled = !importing && !copyingCover) {
                    SimoText(strings.text(if (copyingCover) "正在读取图片…" else if (cover == null) "选择本地封面" else "更换封面"))
                }
                if (cover != null) NetworkTextButton(onClick = ::clearCover, enabled = !importing && !copyingCover) { SimoText(strings.text("移除封面")) }
            }
            selected.values.sortedBy { it.relativePath }.forEach { SimoText(it.relativePath, style = MaterialTheme.typography.bodySmall) }
            SimoText(strings.text("保存作品资料和音频位置，播放时从来源读取。此次导入不会下载完整音频。"), style = MaterialTheme.typography.bodySmall)
            if (importing) { CircularProgressIndicator(); SimoText(strings.text("正在核对所选音频…")) }
        }
    }, confirmButton = { NetworkTextButton(onClick = {
        val selection = selected.values.sortedBy { it.relativePath }
        val requestedTitle = title.trim(); val requestedLibrary = library; val requestedCreator = creatorId
        val requestedCover = cover.takeIf { requestedLibrary == LibraryKind.COLLECTION }
        importJob = scope.launch {
            importing = true
            var copiedAsset: String? = null
            var saved = false
            try {
                if (currentSource?.revision != source.revision) throw NetworkAccessException(NetworkFailure.CHANGED)
                val tracks = selection.map { entry ->
                    val metadata = access.inspect(source, entry.relativePath)
                    if (metadata.isDirectory) throw NetworkAccessException(NetworkFailure.INVALID_PATH)
                    if ((entry.revision.size != null && metadata.revision.size != entry.revision.size) ||
                        (entry.revision.etag != null && metadata.revision.etag != entry.revision.etag) ||
                        (entry.revision.modifiedAtMs != null && metadata.revision.modifiedAtMs != entry.revision.modifiedAtMs)) throw NetworkAccessException(NetworkFailure.CHANGED)
                    NetworkImportTrack(entry.name, entry.relativePath, entry.name.substringAfterLast('.').lowercase(), metadata.revision.size, metadata.revision.modifiedAtMs,
                        NetworkTrackResource(source.id, entry.relativePath, metadata.revision, metadata.revision.size))
                }
                if (requestedCover != null) withContext(Dispatchers.IO) {
                    val asset = "NetworkCovers/${UUID.randomUUID()}.image"
                    copiedAsset = asset
                    val target = repository.ownedAsset(asset).apply { parentFile!!.mkdirs() }
                    requestedCover.inputStream().use { input -> target.outputStream().use { output ->
                        val buffer = ByteArray(65536)
                        while (true) { ensureActive(); val count = input.read(buffer); if (count < 0) break; output.write(buffer, 0, count) }
                    } }
                }
                committing = true
                withContext(NonCancellable) {
                    val work = repository.importNetworkWork(source.id, source.revision, requestedTitle, requestedLibrary, tracks,
                        if (requestedLibrary == LibraryKind.PERSONAL) requestedCreator else null, copiedAsset)
                    saved = true; selected.clear(); clearCover(); showImport = false; onImported(work)
                }
            } catch (failure: Exception) { if (failure !is CancellationException) onError(strings.text(failure.message ?: "无法完成操作")) }
            finally { if (!saved) withContext(NonCancellable + Dispatchers.IO) { copiedAsset?.let { repository.ownedAsset(it).delete() } }; importing = false; committing = false }
        }
    }, enabled = !importing && !copyingCover && title.isNotBlank() && selected.isNotEmpty()) { SimoText(strings.text("导入")) } },
        dismissButton = { NetworkTextButton(onClick = { importJob?.cancel(); clearCover(); showImport = false }, enabled = !committing) { SimoText(strings.text("取消")) } })
}

@Composable
private fun NetworkField(value: String, onValueChange: (String) -> Unit, label: @Composable () -> Unit,
    enabled: Boolean = true, singleLine: Boolean = false, maxLines: Int = Int.MAX_VALUE,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
    supportingText: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SimoGroupedCard {
            androidx.compose.foundation.text.BasicTextField(value, onValueChange,
                Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 12.dp, vertical = 12.dp),
                enabled = enabled, singleLine = singleLine, maxLines = if (singleLine) 1 else maxLines,
                textStyle = SimoTheme.typography.body.copy(color = SimoTheme.colors.ink),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(SimoTheme.colors.iconTint),
                visualTransformation = visualTransformation,
                decorationBox = { inner -> Box { if (value.isEmpty()) label(); inner() } })
        }
        supportingText?.invoke()
    }
}

@Composable
private fun NetworkTextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    Box(modifier.heightIn(min = 44.dp).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 8.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides SimoTheme.colors.iconTint) {
            ProvideSimoControlScale { content() }
        }
    }
}

@Composable
private fun NetworkFormSheet(onDismissRequest: () -> Unit, dismissEnabled: Boolean, title: @Composable () -> Unit,
    text: @Composable () -> Unit, confirmButton: @Composable () -> Unit, dismissButton: @Composable () -> Unit) {
    SimoSheet(onDismissRequest, detent = SimoSheetDetent.Large, dismissEnabled = dismissEnabled) {
        // Long translated save labels get their own row in compact/large-type layouts.
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            if (SimoDynamicType.isAccessibility || maxWidth < 380.dp) Column {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { ProvideSimoControlScale { title() } }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    dismissButton(); Spacer(Modifier.weight(1f)); confirmButton()
                }
            } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                dismissButton()
                Box(Modifier.weight(1f).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) { ProvideSimoControlScale { title() } }
                confirmButton()
            }
        }
        SimoSeparator()
        Box(Modifier.weight(1f).padding(16.dp)) { text() }
    }
}

@Composable
private fun NetworkAlert(onDismissRequest: () -> Unit, title: @Composable () -> Unit, text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit, dismissButton: @Composable () -> Unit) {
    SimoAlertDialog("", onDismissRequest) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp), contentAlignment = Alignment.Center) { ProvideSimoControlScale { title() } }
        Box(Modifier.fillMaxWidth().heightIn(max = 360.dp).padding(16.dp)) { text() }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { confirmButton() }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { dismissButton() }
    }
}

private fun sourceAddress(source: NetworkSource): String = if (source.kind == SourceKind.HTTP && source.directHttpPath != null) {
    source.endpoint.toHttpUrl().newBuilder().apply { source.directHttpPath.split('/').forEach(::addPathSegment) }.build().toString()
} else source.endpoint

private fun draftSource(original: NetworkSource?, id: String, name: String, kind: SourceKind, address: String, credentialReference: String?, allowsHttp: Boolean, encryption: Boolean): NetworkSource {
    val raw = address.trim()
    val parsed = try { URI(raw) } catch (_: Exception) { throw NetworkAccessException(NetworkFailure.INVALID_ADDRESS) }
    if (parsed.rawUserInfo != null || parsed.rawQuery != null || parsed.rawFragment != null) throw NetworkAccessException(NetworkFailure.INVALID_ADDRESS)
    // Validate the original input before a URL builder could normalize traversal.
    validateNetworkSource(NetworkSource(id, name = name.trim(), kind = kind, endpoint = raw, allowsInsecureHttp = allowsHttp))
    val endpoint: String
    val direct: String?
    if (kind == SourceKind.HTTP) {
        val url = raw.toHttpUrl()
        direct = url.pathSegments.lastOrNull()?.takeIf { it.isNotEmpty() && it.substringAfterLast('.', "").lowercase() in setOf("mp3", "m4a", "wav") }
            ?: throw NetworkAccessException(NetworkFailure.INVALID_ADDRESS)
        endpoint = url.newBuilder().removePathSegment(url.pathSegments.lastIndex).addPathSegment("").build().toString()
    } else { endpoint = raw; direct = null }
    return NetworkSource(id, original?.librarySourceId ?: 0, name.trim(), kind, endpoint, credentialReference, allowsHttp, direct, true, kind == SourceKind.SMB && encryption)
        .also(::validateNetworkSource)
}
