package io.github.reyanna.simo.importing

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.core.SubtitleParser
import io.github.reyanna.simo.core.ScriptImportPlan
import io.github.reyanna.simo.core.MediaClassification
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipInputStream
import java.security.MessageDigest

data class ImportProgress(val active: Boolean = false, val completed: Int = 0, val name: String = "", val error: String? = null)
data class ImportCandidate(val name: String, val relativePath: String, val uri: String, val size: Long?, val type: String)
data class ImportPreview(val id: String, val title: String, val library: LibraryKind,
    val candidates: List<ImportCandidate>, val stagingDirectory: File? = null, val externalTree: String? = null,
    val archiveSha256: List<String> = emptyList(), val selectedNames: List<String> = emptyList())
data class ImportScriptPreview(val sidecarMatchedTracks: Int = 0, val pdfMatchedTracks: Int = 0,
    val pdfNeedsReview: List<String> = emptyList(), val unmatchedSubtitleFiles: List<String> = emptyList(),
    val notes: Map<String, String> = emptyMap())

/** No DB write occurs while the system picker, archive reader or scanner is still running. */
class ImportCoordinator(private val context: Context, private val repository: SimoRepository) {
    private val mutableProgress = MutableStateFlow(ImportProgress())
    val progress = mutableProgress.asStateFlow()
    suspend fun prepareDocuments(uris: List<Uri>, library: LibraryKind, allowAttachments: Boolean = false): ImportPreview = withContext(Dispatchers.IO) {
        require(uris.isNotEmpty())
        val id = UUID.randomUUID().toString()
        val staging = File(context.cacheDir, "imports/$id").apply { mkdirs() }
        mutableProgress.value = ImportProgress(active = true)
        try {
            val candidates = mutableListOf<ImportCandidate>()
            val archives = mutableListOf<String>()
            val selectedNames = mutableListOf<String>()
            for ((index, uri) in uris.withIndex()) {
                ensureActive()
                val name = displayName(uri)
                selectedNames += name
                mutableProgress.value = ImportProgress(true, index, name)
                val target = uniqueFile(staging, name)
                context.contentResolver.openInputStream(uri)?.use { copyBounded(it, target) }
                    ?: error("无法读取文件：$name")
                if (target.extension.equals("zip", true)) {
                    val digest = MessageDigest.getInstance("SHA-256")
                    target.inputStream().use { input -> val buffer = ByteArray(65536); while (true) { ensureActive(); val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) } }
                    archives += digest.digest().joinToString("") { "%02x".format(it) }
                    val extracted = File(staging, target.nameWithoutExtension + "-unpacked").apply { mkdirs() }
                    extractZip(target, extracted)
                    extracted.walkTopDown().filter { it.isFile }.forEach { file ->
                        candidates += candidate(file, staging)
                    }
                    target.delete()
                } else candidates += candidate(target, staging)
            }
            require(candidates.any { it.type in mediaTypes || allowAttachments && it.type in attachmentTypes }) { "没有找到可导入的音频、视频或附件。" }
            ImportPreview(id, if (uris.size == 1) displayName(uris.first()).substringBeforeLast('.') else "导入作品", library, candidates, staging, archiveSha256 = archives, selectedNames = selectedNames)
        } catch (failure: Throwable) {
            staging.deleteRecursively()
            throw failure
        } finally { mutableProgress.value = ImportProgress() }
    }

    suspend fun prepareFolder(tree: Uri, library: LibraryKind, forRelink: Boolean = false): ImportPreview = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(context, tree) ?: error("无法访问选定文件夹。")
        val candidates = mutableListOf<ImportCandidate>()
        mutableProgress.value = ImportProgress(true)
        try {
            suspend fun scan(folder: DocumentFile, prefix: String, depth: Int) {
                ensureActive(); require(depth <= 64) { "文件夹层级过深。" }
                for (entry in folder.listFiles().sortedBy { it.name?.lowercase() }) {
                    ensureActive()
                    require(candidates.size < 200_000) { "文件数量超出本次导入上限。" }
                    val name = entry.name ?: continue
                    val relative = if (prefix.isEmpty()) name else "$prefix/$name"
                    if (entry.isDirectory) scan(entry, relative, depth + 1)
                    else if (entry.isFile) {
                        candidates += ImportCandidate(name, relative, entry.uri.toString(), entry.length(), name.substringAfterLast('.', "").lowercase())
                        mutableProgress.value = ImportProgress(true, candidates.size, relative)
                    }
                }
            }
            scan(root, "", 0)
            require(candidates.any { it.type in mediaTypes || forRelink && it.type in attachmentTypes }) { if (forRelink) "文件夹内没有可重新关联的音轨或附件。" else "文件夹内没有可导入的音频或视频。" }
            ImportPreview(UUID.randomUUID().toString(), root.name ?: "作品", library, candidates, externalTree = tree.toString(), selectedNames = listOf(root.name ?: "作品"))
        } finally { mutableProgress.value = ImportProgress() }
    }

    fun grouped(preview: ImportPreview, grouping: ImportGrouping): Map<String, List<ImportCandidate>> {
        return MediaImportRules.groups(preview, grouping)
    }

    /** Uses the same ownership rules and actual documents as commit, before any library write. */
    suspend fun scriptPreview(preview: ImportPreview, grouping: ImportGrouping): ImportScriptPreview = withContext(Dispatchers.IO) {
        val summaries = grouped(preview, grouping).map { (key, files) ->
            ensureActive()
            val media = if (grouping == ImportGrouping.EACH_FILE) files else MediaImportRules.chosenVariants(files, key, automaticRootClassification = grouping == ImportGrouping.AUTOMATIC)
            val tracks = media.map { TrackRecord(fileName = it.name, filePath = it.relativePath, relativePath = it.relativePath, fileType = it.type, isVideo = it.type in videoTypes) }
            automaticScripts(files, tracks, companions(preview, grouping, key, files), if (grouping == ImportGrouping.EACH_FILE) key.substringBeforeLast('/', "") else key) { it.uri }.summary
        }
        ImportScriptPreview(summaries.sumOf { it.sidecarMatchedTracks }, summaries.sumOf { it.pdfMatchedTracks },
            summaries.flatMap { it.pdfNeedsReview }.distinct(), summaries.flatMap { it.unmatchedSubtitleFiles }.distinct(),
            summaries.flatMap { it.notes.entries }.associate { it.toPair() })
    }

    private fun companions(preview: ImportPreview, grouping: ImportGrouping, key: String, files: List<ImportCandidate>): List<ImportCandidate> =
        if (grouping == ImportGrouping.EACH_FILE) MediaImportRules.companions(files.single(), preview.candidates)
        else preview.candidates.filter { key.isEmpty() || it.relativePath.startsWith("$key/") }

    private data class AutomaticScripts(val byFile: Map<String, List<ScriptAssignment>>, val summary: ImportScriptPreview)
    private suspend fun automaticScripts(allMedia: List<ImportCandidate>, tracks: List<TrackRecord>, companions: List<ImportCandidate>, workRoot: String,
                                         resolve: (ImportCandidate) -> String): AutomaticScripts {
        // These temporary IDs only identify assignments within this plan; the DB assigns durable IDs at commit.
        val planningTracks = tracks.mapIndexed { index, track -> track.copy(id = -(index + 1L), filePath = track.relativePath ?: track.fileName) }
        val byFile = linkedMapOf<String, MutableList<ScriptAssignment>>(); val notes = linkedMapOf<String, String>(); val used = mutableSetOf<String>()
        val subtitles = companions.filter { it.type in subtitleTypes }.associateBy { it.relativePath }
        val matches = AutomaticSidecars.matches(allMedia.map { it.relativePath }, subtitles.keys.toList(), planningTracks.mapNotNull { it.relativePath }.toSet())
        val parsed = mutableMapOf<String, List<SubtitleCue>>()
        fun parse(path: String): List<SubtitleCue> = parsed.getOrPut(path) {
            val source = subtitles.getValue(path); val location = resolve(source)
            val input = if (location.startsWith("content:") || location.startsWith("file:")) context.contentResolver.openInputStream(Uri.parse(location)) else File(location).inputStream()
            val bytes = input?.use { it.readBounded(32 * 1024 * 1024) } ?: error("无法读取字幕：${source.name}")
            val result = SubtitleParser.parse(bytes, source.type)
            if (result.cues.isEmpty()) error("没有读到可用字幕，已保留在作品附件中。")
            result.cues
        }
        for (track in planningTracks) {
            currentCoroutineContext().ensureActive()
            val path = track.relativePath ?: continue; val match = matches[path] ?: continue
            val pair = AutomaticSidecars.pair(match, subtitles.keys.toList())
            try {
                val primary = parse(pair.primary.path)
                val secondary = pair.secondary?.let { companion ->
                    try { parse(companion.path).also { used += companion.path } }
                    catch (failure: Exception) { if (failure is CancellationException) throw failure; notes[companion.path] = failure.message ?: "无法读取译文字幕。"; null }
                }
                val cues = secondary?.let { AutomaticSidecars.merge(primary, it) } ?: primary
                used += pair.primary.path
                byFile.getOrPut(path) { mutableListOf() } += ScriptAssignment(0, pair.primary.path, cues, language = pair.primary.language, kind = "sidecar", prefersTimedSidecar = false)
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                notes[pair.primary.path] = failure.message ?: "无法读取字幕，已保留在作品附件中。"
            }
        }
        val importer = ScriptDocumentImporter(context)
        val pdfs = AutomaticPDFScripts.read(companions, planningTracks, workRoot) { candidate, scoped ->
            val location = resolve(candidate)
            val uri = if (location.startsWith("content:") || location.startsWith("file:")) Uri.parse(location) else Uri.fromFile(File(location))
            importer.readNamed(uri, candidate.relativePath, scoped, AutomaticPDFScripts.MAXIMUM_BYTES)
        }
        for (document in pdfs.documents) for (assignment in document.assignments) {
            val track = planningTracks.first { it.id == assignment.trackId }
            val label = document.relativePath + " · " + (assignment.section.trackNumber?.let { "第${it}轨" } ?: "整份台本")
            val cues = ScriptImportPlan.cues(assignment.section, track.durationMs)
            if (cues.isNotEmpty()) byFile.getOrPut(track.relativePath!!) { mutableListOf() } += ScriptAssignment(0, label, cues, kind = "script", prefersTimedSidecar = true)
        }
        notes.putAll(pdfs.reasons)
        val unmatched = subtitles.keys.filterNot { it in used }
        unmatched.forEach { notes.putIfAbsent(it, "未能唯一确定对应音轨，已保留为附件，可手动导入。") }
        return AutomaticScripts(byFile, ImportScriptPreview(byFile.values.count { rows -> rows.any { it.kind == "sidecar" } },
            byFile.values.count { rows -> rows.any { it.kind == "script" } }, pdfs.forReview.toList(), unmatched, notes))
    }

    suspend fun commit(preview: ImportPreview, grouping: ImportGrouping, titleOverride: String? = null, creatorId: Long? = null,
        independentCopy: Boolean = false, copyTitleTemplate: String = "{#0} · 副本 {#1}"): List<Long> = withContext(Dispatchers.IO) {
        val groups = grouped(preview, grouping)
        require(groups.isNotEmpty())
        mutableProgress.value = ImportProgress(true)
        var owned: File? = null
        val committed = mutableListOf<Long>()
        try {
            repository.awaitReady()
            if (preview.stagingDirectory != null) {
                val destination = File(context.filesDir, "WorkAssets/Imported/${preview.id}")
                require(!destination.exists()) { "这份导入已提交，请返回媒体库。" }
                destination.parentFile?.mkdirs()
                check(preview.stagingDirectory.renameTo(destination)) { "无法保存导入文件。" }
                owned = destination
            }
            val root = owned?.absolutePath ?: preview.externalTree ?: error("导入来源不可用。")
            val plans = mutableListOf<SourceScanWork>()
            for ((groupIndex, entry) in groups.entries.withIndex()) {
                ensureActive()
                val metadata = MediaImportRules.metadata(if (entry.key.isBlank()) preview.title else entry.key.substringAfterLast('/').let { if (grouping == ImportGrouping.EACH_FILE) it.substringBeforeLast('.') else it })
                val title = if (groups.size == 1 && !titleOverride.isNullOrBlank()) titleOverride else metadata.title
                mutableProgress.value = ImportProgress(true, groupIndex, title)
                fun resolve(candidate: ImportCandidate): String = owned?.let { File(it, candidate.relativePath).absolutePath } ?: candidate.uri
                val media = if (grouping == ImportGrouping.EACH_FILE) entry.value else MediaImportRules.chosenVariants(entry.value, entry.key, automaticRootClassification = grouping == ImportGrouping.AUTOMATIC)
                val tracks = media.mapIndexed { index, candidate ->
                    ensureActive()
                    val uri = resolve(candidate)
                    TrackRecord(fileName = candidate.name, filePath = uri, relativePath = candidate.relativePath,
                        fileType = candidate.type, isVideo = candidate.type in videoTypes, trackIndex = index,
                        title = MediaImportRules.title(candidate.name), category = MediaImportRules.category(if (entry.key.isBlank() && grouping == ImportGrouping.AUTOMATIC) candidate.name else candidate.relativePath.removePrefix(entry.key.takeIf { it.isNotBlank() }?.plus("/") ?: "")),
                        durationMs = if (owned != null && candidate.type in audioTypes) LocalAudioImportProbe.durationMs(File(uri)) else duration(uri), fileSize = candidate.size, sortOrder = index,
                        assetRelativePath = owned?.let { "Imported/${preview.id}/${candidate.relativePath}" })
                }
                val companions = companions(preview, grouping, entry.key, entry.value)
                val attachments = companions.filter { it.type in attachmentTypes }.mapIndexed { index, item ->
                    AttachmentRecord(relativePath = item.relativePath,
                        kind = MediaClassification.attachmentKind(item.type),
                        byteCount = item.size ?: 0, sortOrder = index,
                        assetRelativePath = owned?.let { "Imported/${preview.id}/${item.relativePath}" })
                }
                val cover = MediaImportRules.cover(companions)
                val work = WorkRecord(title = title, sourceId = 0,
                    libraryKind = preview.library, creatorId = if (preview.library == LibraryKind.PERSONAL) creatorId else null, folderPath = if (entry.key.isBlank()) root else "$root/${entry.key}",
                    folderRelativePath = entry.key, rjCode = metadata.code, circleName = metadata.circle, seiyuuNames = metadata.performers,
                    coverPath = cover?.let(::resolve), coverAssetPath = cover?.let { item -> owned?.let { "Imported/${preview.id}/${item.relativePath}" } })
                val scripts = automaticScripts(entry.value, tracks, companions,
                    if (grouping == ImportGrouping.EACH_FILE) entry.key.substringBeforeLast('/', "") else entry.key, ::resolve).byFile
                plans += SourceScanWork(work, tracks, attachments,
                    if (owned == null) preview.candidates.associate { it.relativePath to it.uri } else emptyMap(), scripts)
            }
            ensureActive()
            withContext(NonCancellable) { committed += repository.commitSourceScan(LibrarySource(name = preview.title, rootPath = root, grouping = grouping.raw), plans,
                preview.archiveSha256.takeIf { it.isNotEmpty() }?.let { ArchiveImportReceipt(it, preview.library, independentCopy, copyTitleTemplate) }) }
            committed
        } catch (failure: Throwable) {
            // A source scan commits atomically; no failed scan may delete referenced files.
            if (committed.isEmpty() && owned != null) owned.deleteRecursively()
            throw failure
        } finally { mutableProgress.value = ImportProgress() }
    }

    suspend fun cancel(preview: ImportPreview) = withContext(Dispatchers.IO) { preview.stagingDirectory?.deleteRecursively(); Unit }
    suspend fun append(preview: ImportPreview, workId: Long) = withContext(Dispatchers.IO) {
        val target = File(repository.assetsDirectory, "Imported/${preview.id}")
        var committed = false
        var created = false
        try {
            target.parentFile?.mkdirs(); check(!target.exists()) { "这份导入已提交，请返回媒体库。" }
            if (preview.stagingDirectory != null) { check(preview.stagingDirectory.renameTo(target)) { "无法保存导入文件。" }; created = true }
            else {
                check(target.mkdirs()) { "无法建立媒体副本。" }
                created = true
                for (item in preview.candidates.filter { it.type in mediaTypes || it.type in attachmentTypes }) {
                    ensureActive(); SimoRepository.validateAssetPath(item.relativePath)
                    val copy = File(target, item.relativePath).apply { parentFile?.mkdirs() }
                    context.contentResolver.openInputStream(Uri.parse(item.uri))?.use { copyBounded(it, copy) } ?: error("无法读取文件：${item.name}")
                }
            }
            fun path(item: ImportCandidate) = File(target, item.relativePath).absolutePath
            val tracks = preview.candidates.filter { it.type in mediaTypes }.map { item ->
                TrackRecord(workId = workId, fileName = item.name, filePath = path(item), relativePath = "Imported/${preview.id}/${item.relativePath}",
                    fileType = item.type, isVideo = item.type in videoTypes, durationMs = if (item.type in audioTypes) LocalAudioImportProbe.durationMs(File(path(item))) else duration(path(item)), fileSize = item.size,
                    assetRelativePath = "Imported/${preview.id}/${item.relativePath}")
            }
            val attachments = preview.candidates.filter { it.type in attachmentTypes }.map { item ->
                AttachmentRecord(workId = workId, relativePath = "Imported/${preview.id}/${item.relativePath}", kind = MediaClassification.attachmentKind(item.type),
                    byteCount = item.size ?: 0, assetRelativePath = "Imported/${preview.id}/${item.relativePath}")
            }
            ensureActive()
            withContext(NonCancellable) {
                repository.appendMedia(workId, tracks, attachments)
                committed = true
            }
        } finally { if (created && !committed) target.deleteRecursively() }
    }
    private fun candidate(file: File, root: File) = ImportCandidate(file.name, file.relativeTo(root).invariantSeparatorsPath,
        file.absolutePath, file.length(), file.extension.lowercase())
    private fun uniqueFile(folder: File, proposed: String): File {
        val clean = proposed.replace('/', '_').replace('\\', '_').take(180).ifBlank { "导入文件" }
        var target = File(folder, clean); var index = 2
        while (target.exists()) { target = File(folder, "${File(clean).nameWithoutExtension}-${index++}.${File(clean).extension}") }
        return target
    }
    private fun displayName(uri: Uri): String = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: uri.lastPathSegment ?: "导入文件"
    private suspend fun copyBounded(input: InputStream, target: File) {
        var bytes = 0L
        target.outputStream().use { output ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer); if (count < 0) break
                bytes += count
                require(bytes < 512L * 1024 * 1024 * 1024 && target.parentFile!!.usableSpace > 256L * 1024 * 1024) { "本机可用空间不足。" }
                output.write(buffer, 0, count)
            }
        }
    }
    private suspend fun extractZip(archive: File, folder: File) {
        val names = mutableSetOf<String>(); var files = 0
        ZipInputStream(archive.inputStream().buffered()).use { zip ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = zip.nextEntry ?: break
                val name = entry.name.replace('\\', '/')
                require(name.isNotBlank() && !name.startsWith('/') && !Regex("^[A-Za-z]:").containsMatchIn(name) && name.split('/').none { it == ".." }) { "ZIP 包含不安全路径。" }
                require(names.add(name.lowercase())) { "ZIP 包含重复或冲突的目标路径。" }
                require(++files <= 200_000) { "ZIP 文件数量超出上限。" }
                val target = File(folder, name).canonicalFile
                require(target.path.startsWith(folder.canonicalPath + File.separator)) { "ZIP 路径越界。" }
                if (entry.isDirectory) target.mkdirs() else { target.parentFile?.mkdirs(); copyBounded(zip, target) }
                zip.closeEntry()
            }
        }
    }
    private fun duration(location: String): Long? = runCatching {
        MediaMetadataRetriever().use { retriever ->
            if (location.startsWith("content:")) retriever.setDataSource(context, Uri.parse(location)) else retriever.setDataSource(location)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        }
    }.getOrNull()
    companion object {
        val videoTypes = MediaClassification.videoTypes
        val audioTypes = MediaClassification.audioTypes
        val mediaTypes = MediaClassification.mediaTypes
        val imageTypes = MediaClassification.imageTypes
        val subtitleTypes = MediaClassification.subtitleTypes
        val documentTypes = MediaClassification.documentTypes
        val attachmentTypes = MediaClassification.attachmentTypes
    }
}
