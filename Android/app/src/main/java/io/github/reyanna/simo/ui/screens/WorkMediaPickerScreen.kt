package io.github.reyanna.simo.ui.screens

import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import kotlinx.coroutines.*
import java.io.File
import java.nio.file.Files
import java.util.UUID

data class WorkMediaCandidate(val id: String, val workId: Long, val title: String, val detail: String?, val video: Boolean,
    val coverPath: String? = null, val attachmentId: Long? = null, val trackId: Long? = null)

/** Registered artwork only. Merely opening this picker never scans a folder or contacts a NAS. */
object WorkMediaCatalog {
    fun candidates(work: WorkRecord, library: LibrarySnapshot, allowsVideo: Boolean): List<WorkMediaCandidate> = buildList {
        (work.coverAssetPath ?: work.coverPath)?.takeIf(String::isNotBlank)?.let { add(WorkMediaCandidate("cover", work.id, "作品封面", null, false, coverPath = it)) }
        library.attachments.filter { it.workId == work.id && (it.kind == "image" || allowsVideo && it.kind == "video") && (it.assetRelativePath == null || it.assetRelativePath != work.coverAssetPath) }.forEach {
            add(WorkMediaCandidate("attachment:${it.id}", work.id, it.fileName, it.relativePath.takeIf { path -> path != it.fileName }, it.kind == "video", attachmentId = it.id))
        }
        // The Android importer records videos as typed track rows; these are equally registered local media.
        if (allowsVideo) library.tracks.filter { it.workId == work.id && it.isVideo }.forEach {
            add(WorkMediaCandidate("track:${it.id}", work.id, it.displayTitle, it.relativePath, true, trackId = it.id))
        }
    }
}

@Composable
fun WorkMediaPickerScreen(repository: SimoRepository, library: LibrarySnapshot, workIds: List<Long>?, allowsVideo: Boolean,
    onSelect: (String, Boolean) -> Unit, onDismiss: () -> Unit, onError: (String) -> Unit) {
    val text = LocalStrings.current; val context = LocalContext.current; val scope = rememberCoroutineScope()
    val works = library.works.filter { workIds == null || it.id in workIds }
    var selected by remember(workIds) { mutableStateOf(works.singleOrNull()?.id) }
    var copying by remember { mutableStateOf<Job?>(null) }
    var generation by remember { mutableLongStateOf(0) }
    val work = works.firstOrNull { it.id == selected }
    val candidates = work?.let { WorkMediaCatalog.candidates(it, library, allowsVideo) }.orEmpty()
    fun dismiss() { generation++; copying?.cancel(); copying = null; onDismiss() }
    BackHandler { if (copying != null || works.size <= 1 || selected == null) dismiss() else selected = null }
    DisposableEffect(Unit) { onDispose { generation++; copying?.cancel() } }
    SimoPage { Column(Modifier.fillMaxSize()) {
        NavigationBar(text.text("从作品内选择"), { if (copying != null || works.size <= 1 || selected == null) dismiss() else selected = null })
        if (copying != null) {
            SimoText(text.text("正在复制媒体…"), Modifier.padding(20.dp)); SimoPillButton(text.text("取消"), ::dismiss, Modifier.padding(16.dp))
        } else LazyColumn(Modifier.fillMaxSize()) {
            if (work == null) {
                if (works.isEmpty()) item { SimoText(text.text("没有可选择的作品"), Modifier.padding(20.dp)) }
                items(works, key = { it.id }) { record -> SimoActionRow(record.title, onClick = { selected = record.id }) }
            } else {
                item { SimoText(work.title, Modifier.padding(16.dp)) }
                if (candidates.isEmpty()) item { SimoText(text.text("作品内没有可用的图片或视频"), Modifier.padding(20.dp)) }
                items(candidates, key = { it.id }) { candidate -> SimoActionRow(if (candidate.id == "cover") text.text(candidate.title) else candidate.title,
                    subtitle = candidate.detail, onClick = {
                        if (copying == null) {
                            val token = ++generation
                            copying = scope.launch {
                                var staged: String? = null; var delivered = false
                                try {
                                    staged = copyWorkMedia(context, repository, candidate)
                                    ensureActive()
                                    if (token == generation) { onSelect(staged, candidate.video); delivered = true }
                                } catch (cancelled: CancellationException) { throw cancelled }
                                catch (failure: Exception) { if (token == generation) onError(text.text(failure.message ?: "无法读取所选媒体。")) }
                                finally { if (!delivered) staged?.let { withContext(NonCancellable + Dispatchers.IO) { repository.ownedAsset(it).delete() } }; if (token == generation) copying = null }
                            }
                        }
                    }) }
            }
        }
    } }
}

internal suspend fun copyWorkMedia(context: android.content.Context, repository: SimoRepository, candidate: WorkMediaCandidate): String {
    val uri = when {
        candidate.attachmentId != null -> Uri.parse(repository.attachmentUri(candidate.attachmentId))
        candidate.trackId != null -> Uri.parse(repository.queueItems(listOf(MediaRef.Track(candidate.trackId))).first().uri ?: error("无法读取所选媒体。"))
        candidate.coverPath != null -> {
            val path = candidate.coverPath
            when { path.startsWith("content://") || path.startsWith("file://") -> Uri.parse(path)
                path.startsWith('/') -> Uri.fromFile(File(path))
                else -> { val file = repository.ownedAsset(path); val original = File(file.parentFile, file.nameWithoutExtension + ".source.jpg"); Uri.fromFile(if (original.isFile) original else file) }
            }
        }
        else -> error("无法读取所选媒体。")
    }
    require(uri.scheme in setOf("content", "file")) { "请先关联作品的本地文件。" }
    val relative = "Selections/${UUID.randomUUID()}${if (candidate.video) ".video" else ".image"}"
    val output = repository.ownedAsset(relative)
    try {
        withContext(Dispatchers.IO) {
            check(output.parentFile!!.mkdirs() || output.parentFile!!.isDirectory)
            if (uri.scheme == "file") { val source = File(uri.path!!); require(source.isFile && !Files.isSymbolicLink(source.toPath())) { "所选媒体不存在或不可读取。" } }
            val limit = if (candidate.video) 512L * 1024 * 1024 else 50L * 1024 * 1024
            context.contentResolver.openInputStream(uri)?.use { input -> output.outputStream().use { destination ->
                val buffer = ByteArray(128 * 1024); var total = 0L
                while (true) { ensureActive(); val count = input.read(buffer); if (count < 0) break
                    total += count; require(total <= limit) { "所选媒体超过大小上限。" }
                    require(output.parentFile!!.usableSpace > 64L * 1024 * 1024 + count) { "存储空间不足。" }; destination.write(buffer, 0, count)
                }
            } } ?: error("无法读取所选媒体。")
            if (candidate.video) { val reader = MediaMetadataRetriever(); try { reader.setDataSource(output.path); require(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes") { "所选文件没有视频画面。" } } finally { reader.release() } }
            else { val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(output.path, info); require(info.outWidth > 0 && info.outHeight > 0) { "无法读取所选图片。" } }
            ensureActive()
        }
        currentCoroutineContext().ensureActive()
        return relative
    } catch (failure: Throwable) { withContext(NonCancellable + Dispatchers.IO) { output.delete() }; throw failure }
}
