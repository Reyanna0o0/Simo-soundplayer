package io.github.reyanna.simo.data

import io.github.reyanna.simo.catalog.*
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import io.github.reyanna.simo.core.ListeningCheckpoint
import io.github.reyanna.simo.core.StatsAggregator
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.net.URI
import java.time.LocalDate
import java.util.UUID

/** Persistent library. Every read/write is serialized off the main thread.
 * State is published only after committed transactions, never with half an import.
 * Media I/O belongs to import/playback/export services, outside database transactions.
 */
class SimoRepository(context: Context) : Closeable {
    private val app = context.applicationContext
    private val helper = SimoDatabase(app)
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow(LibrarySnapshot())
    val state: StateFlow<LibrarySnapshot> = mutableState.asStateFlow()
    val assetsDirectory = File(app.filesDir, "WorkAssets")
    val clipsDirectory = File(app.filesDir, "SavedClips")
    val databaseFile: File get() = app.getDatabasePath("hibiki.db")
    private val initialized = scope.async {
        mutex.withLock {
            try { publish(helper.writableDatabase) }
            catch (error: Exception) { mutableState.value = mutableState.value.copy(loading = false, error = error.message); throw error }
        }
    }
    suspend fun awaitReady() { initialized.await() }
    suspend fun refresh() = read { publish(it) }
    fun snapshot(): LibrarySnapshot = state.value
    override fun close() { scope.cancel(); helper.close() }

    private suspend fun <T> read(block: (SQLiteDatabase) -> T): T {
        initialized.await()
        return withContext(Dispatchers.IO) { mutex.withLock { block(helper.writableDatabase) } }
    }
    private suspend fun <T> write(notify: Boolean = true, recoverPublicationFailure: Boolean = false, block: (SQLiteDatabase) -> T): T = read { db ->
        val result: T
        db.beginTransaction()
        try { result = block(db); db.setTransactionSuccessful() } finally { db.endTransaction() }
        if (notify) try { publish(db) } catch (failure: Exception) {
            // An owned-file replacement is committed already; its caller must retain the new file.
            if (!recoverPublicationFailure) throw failure
            mutableState.value = mutableState.value.copy(error = failure.localizedMessage, revision = mutableState.value.revision + 1)
        }
        result
    }
    private fun publish(db: SQLiteDatabase) {
        val settings = settingsDb(db).toMutableMap()
        db.rows("SELECT id FROM work WHERE title_override IS NOT NULL") { it.long("id")!! }.forEach { id ->
            settings.putIfAbsent("catalog.manual.$id","title,circle,voices")
        }
        var problem: String? = null
        val network = try { JsonCodec.networks(settings[NETWORK_SOURCES]) }
        catch (_: Exception) { problem = "网络来源配置无法读取，已保留原配置。"; emptyList() }
        mutableState.value = LibrarySnapshot(false, problem, state.value.revision + 1,
            worksDb(db), tracksDb(db), attachmentsDb(db), creatorsDb(db), sourcesDb(db),
            favoritesDb(db), db.rows("SELECT work_id,group_id FROM favorite_membership") { it.long("work_id")!! to it.long("group_id")!! }
                .groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }, groupsDb(db), entriesDb(db), network, settings,
            StatsAggregator.aggregate(bucketsDb(db, StatisticsQuery())),
            db.rows("SELECT work_id,kind,relative_path FROM excluded_work_file") {
                it.long("work_id")!! to (it.text("kind")!! to it.text("relative_path")!!)
            }.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() },
            NasCompanions.mounted(db, settings))
    }

    suspend fun sources(): List<LibrarySource> = read(::sourcesDb)
    suspend fun saveSource(source: LibrarySource): Long = write { db ->
        requireName(source.name)
        val values = cv("name" to source.name.trim(), "type" to source.kind.raw, "root_path" to source.rootPath,
            "enabled" to source.enabled, "grouping" to source.grouping)
        if (source.id > 0) { requireUpdated(db.update("source", values, "id=?", arrayOf(source.id.toString()))); source.id }
        else { values.put("created_at", source.createdAtMs); db.insertOrThrow("source", null, values) }
    }
    suspend fun ensureLocalSource(name: String, rootPath: String, grouping: String = "automatic"): Long = write { db ->
        db.scalar("SELECT id FROM source WHERE type='local' AND root_path=?", rootPath) ?: db.insertOrThrow("source", null,
            cv("name" to name, "type" to "local", "root_path" to rootPath, "enabled" to true, "grouping" to grouping, "created_at" to now()))
    }
    suspend fun setSourceEnabled(id: Long, enabled: Boolean) = write { db -> requireUpdated(db.update("source", cv("enabled" to enabled), "id=?", arrayOf(id.toString()))) }
    suspend fun works(libraryKind: LibraryKind? = null, filter: WorkFilter = WorkFilter.ALL, sort: WorkSort = WorkSort.ADDED_RECENTLY,
                      query: String = ""): List<WorkRecord> = read { db ->
        val all = worksDb(db).filter { w -> (libraryKind == null || w.libraryKind == libraryKind) && when (filter) {
            WorkFilter.ALL -> true; WorkFilter.FAVORITE -> w.favorite; WorkFilter.LISTENING -> w.hasResumePoint && !w.listened
            WorkFilter.UNLISTENED -> !w.listened; WorkFilter.LISTENED -> w.listened
        } && (query.isBlank() || listOf(w.title, w.rjCode.orEmpty(), w.subtitle).any { it.contains(query, true) }) }
        when (sort) { WorkSort.TITLE -> all.sortedBy { it.title.lowercase() }; WorkSort.ADDED_RECENTLY -> all.sortedByDescending { it.createdAtMs }
            WorkSort.RECENTLY_PLAYED -> all.sortedByDescending { it.lastPlayedAtMs ?: 0 }; WorkSort.CUSTOM -> {
                val order = JsonCodec.strings(settingDb(db, "library.customWorkOrder.${libraryKind?.raw ?: "all"}")).withIndex().associate { it.value to it.index }
                all.sortedWith(compareBy<WorkRecord> { order[it.id.toString()] ?: Int.MAX_VALUE }.thenByDescending { it.createdAtMs })
            } }
    }
    suspend fun work(id: Long): WorkRecord? = read { worksDb(it, id).firstOrNull() }
    suspend fun tracks(workId: Long): List<TrackRecord> = read { tracksDb(it, workId) }
    suspend fun track(id: Long): TrackRecord? = read { it.rows("SELECT * FROM track WHERE id=?", listOf(id), ::trackRow).firstOrNull() }
    suspend fun attachments(workId: Long): List<AttachmentRecord> = read { attachmentsDb(it, workId) }
    suspend fun saveWork(work: WorkRecord): Long = write { saveWorkDb(it, work) }
    suspend fun saveWorkWithCallProfile(work: WorkRecord, profile: CallProfile, subtitleCover: SubtitleCoverProfile? = null, official:Purchase? = null): Long = write { db ->
        val current = if (work.id > 0) worksDb(db, work.id).singleOrNull() ?: error("作品已不存在。") else null
        val metadata = if (current == null) work else work.copy(favorite = current.favorite, listened = current.listened, rating = current.rating,
            customCategories = current.customCategories, categoryOrder = current.categoryOrder, categoryTitleOverrides = current.categoryTitleOverrides)
        val id = saveWorkDb(db, metadata)
        val manual=if(official!=null && official.code==CatalogIdentity.code(work.rjCode)) buildList {
            if (work.title!=official.title) add("title")
            if (work.circleName!=official.circle) add("circle")
            if (work.seiyuuNames!=official.voices) add("voices")
        }.joinToString(",") else "title,circle,voices"
        settingDb(db,"catalog.manual.$id",manual)
        ProfileData.save(db, ProfileOwner("work", id), profile)
        subtitleCover?.let { cover ->
            val old = SubtitleCoverData.get(db, id)
            if (cover.mode == "custom" && cover.assetPath != old.assetPath) require(ownedAsset(requireNotNull(cover.assetPath)).isFile) { "无法读取或保存全屏字幕封面，请重新选择图片或调整裁剪。原有设置已保留。" }
            SubtitleCoverData.save(db, id, cover)
        }
        id
    }
    suspend fun subtitleCover(workId: Long): SubtitleCoverProfile = read { SubtitleCoverData.get(it, workId) }
    private fun individualFileSnapshot(db: SQLiteDatabase, workId: Long, ref: MediaRef): IndividualFileLinkSnapshot {
        val work = worksDb(db, workId).singleOrNull() ?: error("作品已不存在。")
        require(sourcesDb(db).first { it.id == work.sourceId }.kind == SourceKind.LOCAL) { "网络来源请在 NAS 与网络来源中重新连接。" }
        val track = if (ref is MediaRef.Track) tracksDb(db, workId).singleOrNull { it.id == ref.id } else null
        val attachment = if (ref is MediaRef.Attachment) attachmentsDb(db, workId).singleOrNull { it.id == ref.id } else null
        require(track != null || attachment != null) { "这条音轨或附件已不存在，请返回后重新选择。" }
        return IndividualFileLinkSnapshot(workId, work.sourceId, work.folderPath, track, attachment, IndividualFileLinkData.uri(db, ref))
    }
    suspend fun individualFileLinkSnapshot(workId: Long, ref: MediaRef): IndividualFileLinkSnapshot = read { individualFileSnapshot(it,workId,ref) }
    suspend fun saveIndividualFileLink(expected: IndividualFileLinkSnapshot, uri: String, fileName: String) = write { db ->
        require(individualFileSnapshot(db,expected.workId,expected.ref) == expected) { "文件资料在选择期间发生了变化，本次未更改关联，请重新选择。" }
        IndividualFileLinkData.save(db,expected,uri,fileName)
    }
    suspend fun localMediaReferences(workId: Long): Map<MediaRef,String?> = read { db ->
        val work = worksDb(db, workId).singleOrNull() ?: return@read emptyMap()
        if (sourcesDb(db).firstOrNull { it.id == work.sourceId }?.kind != SourceKind.LOCAL) return@read emptyMap()
        buildMap {
            tracksDb(db, workId).forEach { put(it.mediaRef, runCatching { resolveTrackPath(db,work,it) }.getOrNull()) }
            attachmentsDb(db, workId).forEach { entry -> put(entry.mediaRef, runCatching {
                IndividualFileLinkData.uri(db,entry.mediaRef) ?: entry.assetRelativePath?.let { Uri.fromFile(ownedAsset(it)).toString() } ?: resolveRelativePath(db,work,entry.relativePath)
            }.getOrNull()) }
        }
    }
    suspend fun importWork(work: WorkRecord, tracks: List<TrackRecord>, attachments: List<AttachmentRecord> = emptyList(), documentUris: Map<String, String> = emptyMap(), scriptsByFile: Map<String, List<ScriptAssignment>> = emptyMap(), directLink: DirectLinkImport? = null): Long = write { db ->
        require(work.id == 0L) { "Import creates a new work; relinking uses existing IDs." }
        directLink?.let { link ->
            JSONObject(link.metadataJson)
            require(link.site.isNotBlank() && link.url.isNotBlank())
            require(db.rows("SELECT w.id FROM work_direct_link l JOIN work w ON w.id=l.work_id WHERE l.site=? AND l.source_url=? AND w.library_kind=? LIMIT 1",
                listOf(link.site, link.url, work.libraryKind.raw)) { it.long("id")!! }.isEmpty()) { "这个作品链接已导入当前媒体库，已有作品没有改动。" }
        }
        require(tracks.isNotEmpty() || attachments.isNotEmpty()) { "请选择媒体文件。" }
        val id = saveWorkDb(db, work)
        tracks.forEachIndexed { index, track ->
            val trackId = saveTrackDb(db, track.copy(id = 0, workId = id, trackIndex = index, sortOrder = index))
            scriptsByFile[track.relativePath ?: track.fileName]?.takeIf { it.isNotEmpty() }?.let { scripts -> SubtitleData.importScanned(db, scripts.map { it.copy(trackId = trackId) }, uniqueScriptBasenames(scriptsByFile, attachments)) }
        }
        attachments.forEachIndexed { index, attachment -> saveAttachmentDb(db, attachment.copy(id = 0, workId = id, sortOrder = tracks.size + index)) }
        directLink?.let { link -> db.insertOrThrow("work_direct_link", null, cv("work_id" to id, "site" to link.site,
            "source_url" to link.url, "metadata_json" to link.metadataJson, "created_at" to now())) }
        documentUris.forEach { (path, uri) -> validateAssetPath(path); require(uri.startsWith("content://")); settingDb(db, "android.document.$id.$path", uri) }
        id
    }
    /** Rescan only an exactly matched source. Missing/renamed old files abort the
     * entire transaction before adding anything; a rescan never guesses relinks.
     * New content editions are appended while all existing identities survive.
     */
    suspend fun commitSourceScan(source: LibrarySource, scans: List<SourceScanWork>, archive: ArchiveImportReceipt? = null): List<Long> = write { db ->
        require(source.kind == SourceKind.LOCAL && !source.rootPath.isNullOrBlank() && scans.isNotEmpty())
        archive?.let { receipt ->
            require("{#0}" in receipt.copyTitleTemplate && "{#1}" in receipt.copyTitleTemplate)
            require(receipt.sha256.isNotEmpty() && receipt.sha256.all { it.matches(Regex("[0-9a-f]{64}")) })
            require(scans.all { it.work.libraryKind == receipt.libraryKind })
            require(receipt.independentCopy || receipt.sha256.none { db.hasImportedArchive(it, receipt.libraryKind) }) {
                "这个 ZIP 已导入当前媒体库，已有作品没有改动。"
            }
        }
        val reservedTitles = worksDb(db).filter { archive == null || it.libraryKind == archive.libraryKind }.map { it.title }.toMutableSet()
        require(scans.map { it.work.folderRelativePath }.distinct().size == scans.size) { "作品路径重复，请重新选择导入方式。" }
        require(scans.flatMap { it.tracks }.map { it.filePath }.distinct().size == scans.sumOf { it.tracks.size }) { "同一音频不能同时导入为多个作品。" }
        val matches = sourcesDb(db).filter { it.kind == SourceKind.LOCAL && it.rootPath == source.rootPath }
        require(matches.size <= 1) { "这个文件夹有多个已有来源，请先核对来源，未修改现有资料。" }
        val existingSource = matches.singleOrNull()
        val existingWorks = existingSource?.let { old -> worksDb(db).filter { it.sourceId == old.id } }.orEmpty()
        require(existingSource == null || existingWorks.isEmpty() || existingSource.grouping == source.grouping) { "这个来源已有作品，请使用原来的作品划分方式重新扫描。" }
        val hiddenWorks = existingSource?.let { old -> db.rows("SELECT folder_rel FROM excluded_source_work WHERE source_id=?", listOf(old.id)) { it.text("folder_rel")!! }.toSet() }.orEmpty()
        val byFolder = scans.associateBy { it.work.folderRelativePath }
        fun missing(name: String): Nothing = throw SimoDataException("检测到「$name」可能已改名或移动。本次未更新，已有资料已保留，请重新关联文件夹。")
        existingWorks.filter { it.folderRelativePath !in hiddenWorks }.forEach { old ->
            val tracks = tracksDb(db, old.id).filter { it.assetRelativePath == null && IndividualFileLinkData.uri(db,it.mediaRef) == null }
            val attachments = attachmentsDb(db, old.id).filter { it.assetRelativePath == null && IndividualFileLinkData.uri(db,it.mediaRef) == null }
            val scan = byFolder[old.folderRelativePath]
            if (scan == null) { if (tracks.isNotEmpty() || attachments.isNotEmpty()) missing(old.title) }
            else {
                require(scan.work.libraryKind == old.libraryKind) { "这个文件夹已经在另一个媒体库中，请在原媒体库重新扫描。" }
                val newTracks = scan.tracks.groupBy { it.relativePath ?: it.fileName }
                val newAttachments = scan.attachments.groupBy { it.relativePath }
                tracks.forEach { track ->
                    val found = newTracks[track.relativePath ?: track.fileName]?.singleOrNull()
                    if (found == null || found.fileType.lowercase() != track.fileType.lowercase() || found.isVideo != track.isVideo) missing(track.displayTitle)
                }
                attachments.forEach { attachment -> if (newAttachments[attachment.relativePath]?.singleOrNull()?.kind != attachment.kind) missing(attachment.fileName) }
            }
        }
        val sourceId = existingSource?.id ?: db.insertOrThrow("source", null, cv("name" to source.name, "type" to "local", "root_path" to source.rootPath,
            "enabled" to true, "grouping" to source.grouping, "created_at" to source.createdAtMs))
        val result = mutableListOf<Long>()
        scans.filter { it.work.folderRelativePath !in hiddenWorks }.forEach { scan ->
            val old = existingWorks.singleOrNull { it.folderRelativePath == scan.work.folderRelativePath }
            var draft = scan.work.copy(id = 0, sourceId = sourceId)
            if (old == null && archive?.independentCopy == true) {
                var number = 1
                fun copyTitle() = archive.copyTitleTemplate.replace("{#0}", draft.title).replace("{#1}", number.toString())
                var title = copyTitle()
                while (title in reservedTitles) { number++; title = copyTitle() }
                draft = draft.copy(title = title)
            }
            reservedTitles += draft.title
            val id = old?.id ?: saveWorkDb(db, draft)
            val existingTracks = tracksDb(db, id); val existingAttachments = attachmentsDb(db, id)
            val hiddenTracks = db.rows("SELECT relative_path FROM excluded_work_file WHERE work_id=? AND kind='track'", listOf(id)) { it.text("relative_path")!! }.toSet()
            val hiddenAttachments = db.rows("SELECT relative_path FROM excluded_work_file WHERE work_id=? AND kind='attachment'", listOf(id)) { it.text("relative_path")!! }.toSet()
            var order = nextMediaOrder(db, id).toInt()
            scan.tracks.filter { (it.relativePath ?: it.fileName) !in hiddenTracks }.forEach { track ->
                val key = track.relativePath ?: track.fileName
                val prior = existingTracks.singleOrNull { it.filePath == track.filePath }
                    ?: existingTracks.filter { it.assetRelativePath == null && (it.relativePath ?: it.fileName) == key }.singleOrNull()
                val trackId = if (prior != null) {
                    // Scanner metadata only: never rewrite title_override, group,
                    // sort order, subtitle versions or playback attribution.
                    if (prior.assetRelativePath == null && IndividualFileLinkData.uri(db,prior.mediaRef) == null) requireUpdated(db.update("track", cv("file_name" to track.fileName, "file_path" to track.filePath,
                        "relative_path" to track.relativePath, "file_rel" to track.relativePath, "file_type" to track.fileType,
                        "duration_ms" to (track.durationMs ?: prior.durationMs), "file_size" to track.fileSize, "file_mtime" to track.fileMtimeMs,
                        "title" to track.title, "category" to track.category), "id=?", arrayOf(prior.id.toString())))
                    prior.id
                } else saveTrackDb(db, track.copy(id = 0, workId = id, trackIndex = order, sortOrder = order++))
                scan.scriptsByFile[key]?.takeIf { it.isNotEmpty() }?.let { assignments ->
                    SubtitleData.importScanned(db, assignments.map { it.copy(trackId = trackId) }, uniqueScriptBasenames(scan.scriptsByFile, scan.attachments))
                }
            }
            scan.attachments.filter { it.relativePath !in hiddenAttachments }.forEach { attachment ->
                val prior = existingAttachments.singleOrNull { it.relativePath == attachment.relativePath }
                if (prior == null) saveAttachmentDb(db, attachment.copy(id = 0, workId = id, sortOrder = order++))
                else if (prior.assetRelativePath == null && IndividualFileLinkData.uri(db,prior.mediaRef) == null) db.update("work_attachment", cv("byte_count" to attachment.byteCount), "id=?", arrayOf(prior.id.toString()))
            }
            scan.documentUris.forEach { (path, uri) -> validateAssetPath(path); require(uri.startsWith("content://")); settingDb(db, "android.document.$id.$path", uri) }
            result += id
        }
        archive?.let { receipt -> receipt.sha256.distinct().forEach { digest ->
            val key = "${if (receipt.independentCopy) "importedZIPCopies" else "importedZIP"}.${receipt.libraryKind.raw}.$digest"
            val ids = settingDb(db, key).orEmpty().split(',').mapNotNull(String::toLongOrNull).toMutableSet().apply { add(sourceId) }
            settingDb(db, key, ids.joinToString(","))
        } }
        result
    }
    private fun uniqueScriptBasenames(scripts: Map<String, List<ScriptAssignment>>, attachments: List<AttachmentRecord>): Set<String> {
        val uniqueFiles = attachments.groupBy { it.fileName }.filterValues { it.map { a -> a.relativePath }.distinct().size == 1 }.keys
        return scripts.values.flatten().map { it.label }.distinct().groupBy { it.substringAfterLast('/') }
            .filter { (basename, labels) -> labels.size == 1 && basename.substringBefore(" · ") in uniqueFiles }.keys
    }
    private fun saveWorkDb(db: SQLiteDatabase, w: WorkRecord): Long {
        requireName(w.title); require(w.sourceId > 0 && w.rating in 0..5)
        val values = cv("library_kind" to w.libraryKind.raw, "creator_id" to if (w.libraryKind == LibraryKind.PERSONAL) w.creatorId else null,
            "player_cover_mode" to w.playerCoverMode.raw, "rating" to w.rating, "favorite" to w.favorite, "listened" to w.listened,
            "cover_asset_path" to w.coverAssetPath, "custom_categories" to JsonCodec.categories(w.customCategories),
            "category_order" to JSONArray(w.categoryOrder).toString(), "category_title_overrides" to JSONObject(w.categoryTitleOverrides).toString(), "updated_at" to now())
        w.coverAssetPath?.let(::validateAssetPath)
        if (w.id > 0) {
            values.put("title_override", w.title.trim()); values.put("rj_code_override", w.rjCode)
            values.put("circle_name_override", w.circleName); values.put("seiyuu_names_override", JSONArray(w.seiyuuNames).toString())
            requireUpdated(db.update("work", values, "id=?", arrayOf(w.id.toString()))); return w.id
        }
        values.putAll(cv("title" to w.title.trim(), "source_id" to w.sourceId, "rj_code" to w.rjCode, "circle_name" to w.circleName,
            "seiyuu_name" to w.seiyuuNames.joinToString(" · "), "seiyuu_names_override" to JSONArray(w.seiyuuNames).toString(),
            "cover_path" to w.coverPath, "folder_path" to w.folderPath, "folder_rel" to w.folderRelativePath,
            "script_path" to w.scriptPath, "created_at" to w.createdAtMs))
        val id = db.insertOrThrow("work", null, values)
        if (w.favorite) db.insertWithOnConflict("favorite_membership", null, cv("work_id" to id, "group_id" to 1), SQLiteDatabase.CONFLICT_IGNORE)
        return id
    }
    suspend fun saveTrack(track: TrackRecord): Long = write { saveTrackDb(it, track) }
    private fun saveTrackDb(db: SQLiteDatabase, t: TrackRecord): Long {
        requireName(t.fileName); require(t.filePath.isNotEmpty()); require(t.durationMs == null || t.durationMs >= 0)
        t.assetRelativePath?.let(::validateAssetPath)
        val values = cv("work_id" to t.workId, "file_name" to t.fileName, "file_path" to t.filePath, "relative_path" to t.relativePath,
            "file_rel" to t.relativePath, "file_type" to t.fileType.lowercase(), "is_video" to t.isVideo, "track_index" to t.trackIndex,
            "duration_ms" to t.durationMs, "file_size" to t.fileSize, "file_mtime" to t.fileMtimeMs,
            "category" to t.category, "category_override" to t.categoryOverride, "sort_order" to t.sortOrder, "asset_relative_path" to t.assetRelativePath)
        if (t.id > 0) { values.put("title_override", t.title); requireUpdated(db.update("track", values, "id=? AND work_id=?", arrayOf(t.id.toString(), t.workId.toString()))); return t.id }
        values.put("title", t.title); values.put("created_at", t.createdAtMs)
        return db.insertOrThrow("track", null, values)
    }
    suspend fun saveAttachment(attachment: AttachmentRecord): Long = write { saveAttachmentDb(it, attachment) }
    suspend fun appendMedia(workId: Long, tracks: List<TrackRecord>, attachments: List<AttachmentRecord>, documentUris: Map<String, String> = emptyMap()) = write { db ->
        require(worksDb(db, workId).isNotEmpty()) { "作品已不存在。" }
        var order = nextMediaOrder(db, workId).toInt()
        tracks.forEach { saveTrackDb(db, it.copy(id = 0, workId = workId, sortOrder = order++, trackIndex = order)) }
        attachments.forEach { saveAttachmentDb(db, it.copy(id = 0, workId = workId, sortOrder = order++)) }
        documentUris.forEach { (path, uri) -> validateAssetPath(path); require(uri.startsWith("content://")); settingDb(db, "android.document.$workId.$path", uri) }
    }
    private fun boundAttachment(db:SQLiteDatabase, id:Long):Pair<NetworkSource,NetworkTrackResource>? {
        val encoded=settingDb(db,"networkAttachment.$id") ?: return null
        val value=JSONObject(encoded)
        val resource=JsonCodec.resource(encoded)
        val source=JsonCodec.networks(settingDb(db,NETWORK_SOURCES)).singleOrNull { it.id==resource.sourceId && it.enabled }
            ?: throw SimoDataException("网络来源暂时不可用，请检查连接。")
        if (source.catalogScope()!=value.getString("scope")) throw SimoDataException("来源已变化，请重新确认。")
        val linked=db.scalar("SELECT a.id FROM work_attachment a JOIN work w ON a.work_id=w.id WHERE a.id=? AND a.relative_path=? AND w.source_id=?",
            id,resource.relativePath,source.librarySourceId)
        require(linked==id)
        return source to resource
    }
    suspend fun networkAttachmentResource(id:Long):NetworkTrackResource? = read { boundAttachment(it,id)?.second }
    suspend fun attachmentUri(id: Long): String {
        val (uri,binding)=read { db ->
            val a=db.rows("SELECT * FROM work_attachment WHERE id=?",listOf(id),::attachmentRow).singleOrNull()
                ?: throw SimoDataException("附件已不存在。")
            val work=worksDb(db,a.workId).single()
            val local=IndividualFileLinkData.uri(db,a.mediaRef) ?: a.assetRelativePath?.let { Uri.fromFile(ownedAsset(it)).toString() }
            val remote=if (local==null) boundAttachment(db,id) else null
            (if (remote==null) local ?: resolveRelativePath(db,work,a.relativePath) else null) to remote
        }
        if (binding==null) return requireNotNull(uri)
        val cached=NasFiles.local(app,binding.first,binding.second)
        if (!read { boundAttachment(it,id)==binding }) throw SimoDataException("来源已变化，请重新确认。")
        return cached
    }

    /** One transaction for all editions and attachments. Refresh never overwrites edits, progress, subtitle or track IDs. */
    suspend fun importCatalogWork(source:NetworkSource, item:NasWork, mainFolder:String?, official:Purchase?=null,
                                  existingId:Long?=null, attachmentsOnly:Boolean=false, update:ContentUpdate?=null,
                                  notify:Boolean = !attachmentsOnly):Long = write(notify = notify) { db ->
        require(update == null || (update.workId == existingId && update.source == source && update.item == item && update.applicable))
        val approved = update?.let { (it.added + it.revised).toHashSet() }
        val current=JsonCodec.networks(settingDb(db,NETWORK_SOURCES)).singleOrNull { it.id==source.id }
        require(current==source && source.enabled && item.matches(source) && item.checked) { "来源已变化，请重新确认。" }
        require(official==null || official.confirmed && official.code==item.code)
        require(item.files.size in 1..50000 && item.files.distinctBy { it.path }.size==item.files.size)
        NetworkData.validatePath(item.root,true)
        item.files.forEach { f-> NetworkData.validatePath(f.path);require(f.path.inside(item.root)) }
        val existing=existingId?.let { worksDb(db,it).single() }
        // Backfilling many works must not repeatedly parse the entire library's network settings.
        val settings=if (attachmentsOnly) emptyMap() else settingsDb(db)
        fun bound(key:String)=if (attachmentsOnly) settingDb(db,key) else settings[key]
        if (existing!=null) {
            require(existing.sourceId==source.librarySourceId && existing.folderPath.startsWith("network-work:"))
            val binding=bound("catalog.root.$existingId")
            if (binding!=null) require(binding==item.id) { "来源已变化，请重新确认。" }
            else {
                val original=tracksDb(db,existing.id).mapNotNull { bound("networkTrack."+it.id)?.let(JsonCodec::resource) }
                val paths=item.audio.map { it.path }.toHashSet()
                require(original.isNotEmpty() && original.all { it.sourceId==source.id && it.relativePath in paths }) { "无法确认原作品目录，已保留原记录" }
            }
        } else {
            require(!attachmentsOnly && (item.audio.isEmpty() || mainFolder in item.versions))
            require(settings.none { it.key.startsWith("catalog.root.") && it.value==item.id }) { "这部作品已在媒体库中" }
        }
        val occupied=settings.asSequence().filter { it.key.startsWith("networkTrack.") }.map { JsonCodec.resource(it.value) }
            .filter { it.sourceId==source.id }.map { it.relativePath }.toHashSet()
        val mainPath = if(existingId == null) mainFolder else bound("catalog.main.$existingId")
        val versions=if (attachmentsOnly) emptyList() else item.versions
        val groups=versions.filter { it!=mainPath }.mapIndexed { index,path ->
            WorkCategory("custom_"+UUID.randomUUID().toString(),item.versionTitle(path),index+7)
        }
        val byFolder=versions.filter { it!=mainPath }.zip(groups).toMap()
        val key="network-work:"+UUID.randomUUID()
        val workId=existingId ?: saveWorkDb(db, WorkRecord(title=official?.title ?: item.name,sourceId=source.librarySourceId,
            rjCode=item.code,circleName=official?.circle,seiyuuNames=official?.voices.orEmpty(),folderPath=key,folderRelativePath=key,
            customCategories=groups,categoryOrder=listOf("main")+groups.map { it.key }+"attachments"))
        val excluded=db.rows("SELECT kind,relative_path FROM excluded_work_file WHERE work_id=?",listOf(workId)) {
            it.text("kind") to it.text("relative_path")
        }.toHashSet()
        val oldTracks=if (attachmentsOnly) emptyList() else tracksDb(db,workId)
        val existingTracks=oldTracks.mapNotNull { it.relativePath }.toSet()
        val knownFolders=oldTracks.groupBy { it.relativePath?.parentPath() }
        val extraGroups = if (existing==null) emptyList() else groups.filter { group ->
            val path = byFolder.entries.first { it.value==group }.key
            path !in knownFolders && existing.customCategories.none { it.title==group.title } &&
                item.audio.any { it.folder==path && ("track" to it.path) !in excluded && (approved==null || it.path in approved) }
        }
        if (existing!=null && extraGroups.isNotEmpty()) {
            val order=existing.categoryOrder.toMutableList()
            val at=order.indexOf("attachments").takeIf { it >= 0 } ?: order.size
            order.addAll(at,extraGroups.map { it.key })
            requireUpdated(db.update("work",cv("custom_categories" to JsonCodec.categories(existing.customCategories+extraGroups),
                "category_order" to JSONArray(order).toString()),"id=?",arrayOf(workId.toString())))
        }
        var order=nextMediaOrder(db,workId).toInt()
        if (!attachmentsOnly) for (file in item.audio) {
            if (approved!=null && file.path !in approved) continue
            if (file.path in existingTracks || ("track" to file.path) in excluded) continue
            require(file.path !in occupied) { "所选文件已有作品，请保留原作品或取消选择。" }
            val category=if(existing==null) byFolder[file.folder]?.key else if(file.folder==mainPath) "main" else
                knownFolders[file.folder]?.firstOrNull()?.effectiveCategoryKey
                    ?: existing.customCategories.firstOrNull { it.title==item.versionTitle(file.folder) }?.key
                    ?: byFolder[file.folder]?.key ?: "other"
            val id=saveTrackDb(db,TrackRecord(workId=workId,fileName=file.name,fileType=file.type,
                filePath="network-track:"+UUID.randomUUID().toString(),relativePath=file.path,fileSize=file.size,fileMtimeMs=file.modified,
                categoryOverride=category,sortOrder=order,trackIndex=order++))
            settingDb(db,"networkTrack.$id",JsonCodec.resource(file.resource(source)))
        }
        val known=attachmentsDb(db,workId).associateBy { it.relativePath }
        for (file in item.files) {
            if (file.audio || ("attachment" to file.path) in excluded || (approved!=null && file.path !in approved)) continue
            val old=known[file.path]
            val previous=old?.let { bound("networkAttachment."+it.id) }
            if(old!=null && (old.assetRelativePath!=null || previous==null)) continue
            val id=old?.id ?: saveAttachmentDb(db,AttachmentRecord(workId=workId,relativePath=file.path,kind=file.kind,
                byteCount=file.size ?: 0,sortOrder=order++))
            if(old!=null && file.size!=null && file.size!=old.byteCount)
                db.update("work_attachment",cv("byte_count" to file.size),"id=?",arrayOf(id.toString()))
            val value=JSONObject(JsonCodec.resource(file.resource(source))).put("scope",item.scope)
            if (previous!=value.toString()) settingDb(db,"networkAttachment.$id",value.toString())
        }
        if (existingId == null && mainFolder != null) settingDb(db, "catalog.main.$workId", mainFolder)
        if (bound("catalog.root.$workId")!=item.id) settingDb(db,"catalog.root.$workId",item.id)
        workId
    }

    private fun saveAttachmentDb(db: SQLiteDatabase, a: AttachmentRecord): Long {
        validateAssetPath(a.relativePath); a.assetRelativePath?.let(::validateAssetPath)
        val values = cv("work_id" to a.workId, "relative_path" to a.relativePath, "kind" to a.kind, "byte_count" to a.byteCount,
            "asset_relative_path" to a.assetRelativePath, "category_key" to a.categoryKey, "sort_order" to a.sortOrder)
        if (a.id > 0) { requireUpdated(db.update("work_attachment", values, "id=? AND work_id=?", arrayOf(a.id.toString(), a.workId.toString()))); return a.id }
        return db.insertOrThrow("work_attachment", null, values)
    }
    suspend fun setFavorite(workId: Long, favorite: Boolean) = write { db -> requireUpdated(db.update("work", cv("favorite" to favorite), "id=?", arrayOf(workId.toString()))) }
    suspend fun setListened(workId: Long, listened: Boolean) = write { db -> requireUpdated(db.update("work", cv("listened" to listened), "id=?", arrayOf(workId.toString()))) }
    /** Returns owned asset references for a service to garbage-collect after checking all surviving references. */
    suspend fun removeWork(id: Long): List<String> = write { db ->
        val work = worksDb(db, id).firstOrNull() ?: throw SimoDataException("作品已不存在。")
        val tracks = tracksDb(db, id); val attachments = attachmentsDb(db, id)
        val owned = listOfNotNull(work.coverAssetPath) + tracks.mapNotNull { it.assetRelativePath } + attachments.mapNotNull { it.assetRelativePath }
        db.execSQL("DELETE FROM playlist_entry WHERE clip_filename IS NULL AND track_id IN (SELECT id FROM track WHERE work_id=?)", arrayOf(id))
        tracks.forEach { db.delete("app_setting", "key=?", arrayOf("networkTrack.${it.id}")) }
        attachments.forEach { settingDb(db, "networkAttachment."+it.id, null) }
        settingDb(db,"catalog.root.$id",null)
        settingDb(db,"catalog.main.$id",null)
        settingDb(db,"catalog.matched.$id",null)
        settingDb(db,"catalog.manual.$id",null)
        db.insertWithOnConflict("excluded_source_work", null, cv("source_id" to work.sourceId, "folder_rel" to work.folderRelativePath), SQLiteDatabase.CONFLICT_IGNORE)
        db.delete("work", "id=?", arrayOf(id.toString())); owned
    }
    suspend fun removeMedia(workId: Long, ref: MediaRef) = write { db ->
        val table = when (ref) { is MediaRef.Track -> "track"; is MediaRef.Attachment -> "work_attachment"; else -> throw SimoDataException("请从摘选列表移除独立片段。") }
        val pathColumn = if (ref is MediaRef.Track) "COALESCE(file_rel,relative_path,file_name)" else "relative_path"
        val path = db.rows("SELECT $pathColumn AS path FROM $table WHERE id=? AND work_id=?", listOf(ref.id, workId)) { it.text("path")!! }.firstOrNull()
            ?: throw SimoDataException("条目已变化。")
        db.insertWithOnConflict("excluded_work_file", null, cv("work_id" to workId, "kind" to if (ref is MediaRef.Track) "track" else "attachment", "relative_path" to path), SQLiteDatabase.CONFLICT_IGNORE)
        if (ref is MediaRef.Track) { db.delete("playlist_entry", "track_id=? AND clip_filename IS NULL", arrayOf(ref.id.toString())); db.delete("app_setting", "key=?", arrayOf("networkTrack.${ref.id}")) }
        if (ref is MediaRef.Attachment) settingDb(db,"networkAttachment."+ref.id,null)
        requireUpdated(db.delete(table, "id=? AND work_id=?", arrayOf(ref.id.toString(), workId.toString())))
    }
    suspend fun reorderWorks(libraryKind: LibraryKind, expectedIds: List<Long>, orderedIds: List<Long>) = write { db ->
        requireSameIds(expectedIds, orderedIds)
        val current = worksDb(db).filter { it.libraryKind == libraryKind }.map { it.id }.toSet()
        if (!current.containsAll(expectedIds)) throw SimoDataException("作品列表已变化，请重新调整。")
        val prior = JsonCodec.strings(settingDb(db, "library.customWorkOrder.${libraryKind.raw}")).mapNotNull(String::toLongOrNull)
        val remaining = (prior + current).distinct().filter { it !in orderedIds && it in current }
        settingDb(db, "library.customWorkOrder.${libraryKind.raw}", JSONArray((orderedIds + remaining).map(Long::toString)).toString())
    }
    suspend fun reorderMedia(workId: Long, expected: List<MediaRef>, ordered: List<MediaRef>) = write { db ->
        requireSameIds(expected, ordered)
        val current = (tracksDb(db, workId).map { it.mediaRef } + attachmentsDb(db, workId).map { it.mediaRef }).toSet()
        if (!current.containsAll(expected)) throw SimoDataException("曲目内容已变化，请重新调整。")
        ordered.forEachIndexed { index, ref -> val table = if (ref is MediaRef.Track) "track" else "work_attachment"
            require(ref !is MediaRef.Clip); requireUpdated(db.update(table, cv("sort_order" to index), "id=? AND work_id=?", arrayOf(ref.id.toString(), workId.toString()))) }
    }
    suspend fun moveMedia(workId: Long, refs: List<MediaRef>, categoryKey: String) = write { db ->
        require(categoryKey.isNotBlank()); require(refs.distinct().size == refs.size)
        var order = nextMediaOrder(db, workId)
        refs.forEach { ref -> when (ref) {
            is MediaRef.Track -> requireUpdated(db.update("track", cv("category_override" to categoryKey, "sort_order" to order++), "id=? AND work_id=?", arrayOf(ref.id.toString(), workId.toString())))
            is MediaRef.Attachment -> requireUpdated(db.update("work_attachment", cv("category_key" to categoryKey, "sort_order" to order++), "id=? AND work_id=?", arrayOf(ref.id.toString(), workId.toString())))
            is MediaRef.Clip -> throw SimoDataException("摘选不属于作品内分组。")
        } }
    }
    suspend fun relinkExternalWork(workId: Long, sourceName: String, rootUri: String,
                                   tracks: Map<Long, RelinkLocation>, attachments: Map<Long, RelinkLocation>) = write { db ->
        require(rootUri.startsWith("content://")) { "请重新选择本地文件夹。" }
        val old = worksDb(db, workId).firstOrNull() ?: throw SimoDataException("作品已不存在。")
        val oldSource = sourcesDb(db).first { it.id == old.sourceId }
        require(oldSource.kind == SourceKind.LOCAL) { "网络来源请在 NAS 与网络来源中重新连接。" }
        val destinations = sourcesDb(db).filter { it.kind == SourceKind.LOCAL && it.rootPath == rootUri }
        require(destinations.size <= 1) { "这个文件夹有多个已有来源，未修改现有资料。" }
        val destination = destinations.singleOrNull()
        require(destination == null || worksDb(db).none { it.sourceId == destination.id && it.id != workId && it.folderRelativePath.isBlank() }) { "这个位置已经关联到其他作品。" }
        val sourceId = destination?.id ?: db.insertOrThrow("source", null, cv("name" to sourceName, "type" to "local", "root_path" to rootUri,
            "enabled" to true, "grouping" to "wholeFolder", "created_at" to now()))
        relinkWorkDb(db, workId, sourceId, rootUri, "", tracks, attachments)
    }

    private fun relinkWorkDb(db: SQLiteDatabase, workId: Long, sourceId: Long, folderPath: String, folderRelativePath: String,
                            mappings: Map<Long, RelinkLocation>, attachmentMappings: Map<Long, RelinkLocation>) {
        val old = worksDb(db, workId).firstOrNull() ?: throw SimoDataException("作品已不存在。")
        val originalTracks = tracksDb(db, workId).filter { it.assetRelativePath == null }
        val originalAttachments = attachmentsDb(db, workId).filter { it.assetRelativePath == null }
        require(mappings.keys == originalTracks.map { it.id }.toSet() && attachmentMappings.keys == originalAttachments.map { it.id }.toSet()) { "请为每个外部音轨和附件选择对应文件。" }
        val all = mappings.values + attachmentMappings.values
        all.forEach { validateAssetPath(it.relativePath); require(it.uri.startsWith("content://")) { "文件位置无效。" }; require(it.relativePath.substringAfterLast('.', "").equals(it.fileType, true)) { "文件类型与路径不一致。" } }
        require(all.map { it.relativePath }.distinct().size == all.size && all.map { it.uri }.distinct().size == all.size) { "同一个文件不能重复配对。" }
        originalTracks.forEach { track -> require(mappings.getValue(track.id).fileType.equals(track.fileType, true)) { "请选择与原音轨相同类型的文件。" } }
        originalAttachments.forEach { entry ->
            val type = attachmentMappings.getValue(entry.id).fileType
            require(if (entry.kind == "other") type.equals(entry.fileName.substringAfterLast('.'), true) else io.github.reyanna.simo.core.MediaClassification.attachmentKind(type) == entry.kind) { "请选择与原附件相同类型的文件。" }
        }
        val originalIds = originalTracks.map { it.id }.toSet()
        all.forEach { location ->
            val occupied = db.rows("SELECT id FROM track WHERE file_path=?", listOf(location.uri)) { it.long("id")!! }
            require(occupied.all { it in originalIds }) { "这个文件已经关联到其他作品或音频。" }
        }
        require(worksDb(db).none { it.id != workId && it.sourceId == sourceId && it.folderRelativePath == folderRelativePath }) { "这个位置已经关联到其他作品。" }
        val oldToNewUri = originalAttachments.mapNotNull { entry ->
            val oldUri = settingDb(db, "android.document.$workId.${entry.relativePath}") ?: entry.relativePath
            attachmentMappings[entry.id]?.let { oldUri to it.uri }
        }.toMap()
        val token = UUID.randomUUID().toString()
        originalTracks.forEach { db.update("track", cv("file_path" to "__relink/$token/${it.id}"), "id=?", arrayOf(it.id.toString())) }
        originalAttachments.forEach { db.update("work_attachment", cv("relative_path" to "__relink/$token/${it.id}"), "id=?", arrayOf(it.id.toString())) }
        mappings.forEach { (id, location) ->
            IndividualFileLinkData.remove(db,MediaRef.Track(id))
            requireUpdated(db.update("track", cv("file_path" to location.uri, "relative_path" to location.relativePath, "file_rel" to location.relativePath), "id=?", arrayOf(id.toString())))
            db.delete("excluded_work_file", "work_id=? AND kind='track' AND relative_path=?", arrayOf(workId.toString(), location.relativePath))
        }
        attachmentMappings.forEach { (id, location) ->
            IndividualFileLinkData.remove(db,MediaRef.Attachment(id))
            requireUpdated(db.update("work_attachment", cv("relative_path" to location.relativePath), "id=?", arrayOf(id.toString())))
            settingDb(db, "android.document.$workId.${location.relativePath}", location.uri)
            db.delete("excluded_work_file", "work_id=? AND kind='attachment' AND relative_path=?", arrayOf(workId.toString(), location.relativePath))
        }
        val cover = old.coverPath?.let { oldToNewUri[it] ?: it }
        val script = old.scriptPath?.let { oldToNewUri[it] ?: it }
        requireUpdated(db.update("work", cv("source_id" to sourceId, "folder_path" to folderPath, "folder_rel" to folderRelativePath,
            "cover_path" to cover, "script_path" to script, "updated_at" to now()), "id=?", arrayOf(workId.toString())))
        if (sourceId != old.sourceId || folderRelativePath != old.folderRelativePath) db.insertWithOnConflict("excluded_source_work", null,
            cv("source_id" to old.sourceId, "folder_rel" to old.folderRelativePath), SQLiteDatabase.CONFLICT_IGNORE)
        db.delete("excluded_source_work", "source_id=? AND folder_rel=?", arrayOf(sourceId.toString(), folderRelativePath))
    }

    suspend fun creators(): List<CreatorRecord> = read(::creatorsDb)
    suspend fun saveCreator(creator: CreatorRecord): Long = write { db -> saveCreatorDb(db, creator) }
    suspend fun saveCreatorWithCallProfile(creator: CreatorRecord, profile: CallProfile): Long = write { db ->
        val id = saveCreatorDb(db, creator)
        ProfileData.save(db, ProfileOwner("creator", id), profile)
        id
    }
    private fun saveCreatorDb(db: SQLiteDatabase, creator: CreatorRecord): Long {
        requireName(creator.name); require(creator.coverMode in setOf("none", "avatar", "image"))
        creator.avatarAssetPath?.let(::validateAssetPath); creator.coverAssetPath?.let(::validateAssetPath)
        val values = cv("name" to creator.name.trim(), "avatar_asset_path" to creator.avatarAssetPath, "cover_mode" to creator.coverMode,
            "cover_asset_path" to creator.coverAssetPath, "note" to creator.note, "updated_at" to now())
        return if (creator.id > 0) { requireUpdated(db.update("creator", values, "id=?", arrayOf(creator.id.toString()))); creator.id }
        else { values.put("created_at", creator.createdAtMs); db.insertOrThrow("creator", null, values) }
    }
    suspend fun removeCreator(id: Long) = write { db ->
        // Preserve listening snapshots before ON DELETE SET NULL updates work relationships.
        db.execSQL("UPDATE play_statistic SET creator_name=(SELECT name FROM creator WHERE id=?) WHERE creator_id=?", arrayOf(id, id))
        db.execSQL("UPDATE play_history SET creator_name=(SELECT name FROM creator WHERE id=?) WHERE creator_id=?", arrayOf(id, id))
        requireUpdated(db.delete("creator", "id=?", arrayOf(id.toString())))
    }
    suspend fun reorderDirectory(kind: String, orderedKeys: List<String>) = write { db ->
        require(kind in setOf("creator", "circle", "seiyuu")); require(orderedKeys.distinct().size == orderedKeys.size)
        settingDb(db, "library.directoryOrder.$kind", JSONArray(orderedKeys).toString())
    }
    suspend fun favoriteGroups(): List<FavoriteGroup> = read(::favoritesDb)
    suspend fun saveFavoriteGroup(name: String, id: Long = 0): Long = write { db ->
        requireName(name)
        if (id > 0) { requireUpdated(db.update("favorite_group", cv("name" to name.trim()), "id=?", arrayOf(id.toString()))); id }
        else db.insertOrThrow("favorite_group", null, cv("name" to name.trim(), "sort_order" to (db.scalar("SELECT MAX(sort_order) FROM favorite_group") ?: -1L) + 1))
    }
    suspend fun setFavoriteMembership(workId: Long, groupIds: Set<Long>) = write { db ->
        db.delete("favorite_membership", "work_id=?", arrayOf(workId.toString()))
        groupIds.forEach { db.insertOrThrow("favorite_membership", null, cv("work_id" to workId, "group_id" to it)) }
        requireUpdated(db.update("work", cv("favorite" to groupIds.isNotEmpty()), "id=?", arrayOf(workId.toString())))
    }
    suspend fun removeFavoriteGroup(id: Long) = write { db ->
        require(id != 1L) { "默认收藏不可删除。" }
        val affected = db.rows("SELECT work_id FROM favorite_membership WHERE group_id=?", listOf(id)) { it.long("work_id")!! }
        requireUpdated(db.delete("favorite_group", "id=?", arrayOf(id.toString())))
        affected.forEach { workId -> db.execSQL("UPDATE work SET favorite=EXISTS(SELECT 1 FROM favorite_membership WHERE work_id=?) WHERE id=?", arrayOf(workId, workId)) }
    }

    suspend fun playlistGroups(isClips: Boolean? = null): List<PlaylistGroup> = read { groupsDb(it).filter { g -> isClips == null || g.isClips == isClips } }
    suspend fun playlistEntries(groupId: Long? = null): List<PlaylistEntry> = read { entriesDb(it, groupId) }
    suspend fun savePlaylistGroup(name: String, isClips: Boolean, id: Long = 0): Long = write { db ->
        requireName(name)
        if (id > 0) { requireUpdated(db.update("playlist_group", cv("name" to name.trim()), "id=? AND is_clips=?", arrayOf(id.toString(), if (isClips) "1" else "0"))); id }
        else db.scalar("SELECT id FROM playlist_group WHERE name=? AND is_clips=?", name.trim(), if (isClips) 1 else 0)
            ?: db.insertOrThrow("playlist_group", null, cv("name" to name.trim(), "is_clips" to isClips, "sort_order" to (db.scalar("SELECT MAX(sort_order) FROM playlist_group WHERE is_clips=?", if (isClips) 1 else 0) ?: -1L) + 1))
    }
    suspend fun addWholeMedia(groupId: Long, ref: MediaRef): Long = write { db ->
        requireGroup(db, groupId, false); require(ref !is MediaRef.Clip)
        val item = queueItemDb(db, ref)
        val column = if (ref is MediaRef.Track) "track_id" else "attachment_id"
        db.scalar("SELECT id FROM playlist_entry WHERE group_id=? AND $column=? AND clip_filename IS NULL", groupId, ref.id)
            ?: db.insertOrThrow("playlist_entry", null, cv("group_id" to groupId, column to ref.id, "title" to item.trackTitle, "work_title" to item.workTitle, "created_at" to now()))
    }
    suspend fun saveClip(groupId: Long, trackId: Long, title: String, workTitle: String,
                         startMs: Long, endMs: Long, filename: String, subtitles: ClipSubtitleSnapshot? = null): Long = write { db ->
        requireGroup(db, groupId, true); requireName(title); require(startMs >= 0 && endMs > startMs); validateAssetPath(filename)
        if (db.scalar("SELECT id FROM playlist_entry WHERE group_id=? AND track_id=? AND start_ms=? AND end_ms=? AND clip_filename IS NOT NULL", groupId, trackId, startMs, endMs) != null)
            throw SimoDataException("该分类已有同一范围的摘选。")
        val id = db.insertOrThrow("playlist_entry", null, cv("group_id" to groupId, "track_id" to trackId, "title" to title.trim(), "work_title" to workTitle,
            "start_ms" to startMs, "end_ms" to endMs, "clip_filename" to filename, "created_at" to now()))
        subtitles?.let { db.insertOrThrow("playlist_clip_subtitle", null, cv("entry_id" to id, "snapshot_json" to JsonCodec.clip(it))) }; id
    }
    suspend fun saveMergedClip(groupId: Long, title: String, workTitle: String, durationMs: Long,
                               filename: String, coverWorkId: Long? = null, subtitles: ClipSubtitleSnapshot? = null): Long = write { db ->
        requireGroup(db, groupId, true); requireName(title); require(durationMs > 0); validateAssetPath(filename)
        val id = db.insertOrThrow("playlist_entry", null, cv("group_id" to groupId, "title" to title.trim(), "work_title" to workTitle, "merged_ms" to durationMs,
            "clip_filename" to filename, "cover_work_id" to coverWorkId, "created_at" to now()))
        subtitles?.let { db.insertOrThrow("playlist_clip_subtitle", null, cv("entry_id" to id, "snapshot_json" to JsonCodec.clip(it))) }; id
    }
    suspend fun clipSubtitles(entryId: Long): ClipSubtitleSnapshot? = read { db -> db.rows("SELECT snapshot_json FROM playlist_clip_subtitle WHERE entry_id=?", listOf(entryId)) { JsonCodec.clip(it.text("snapshot_json")!!) }.firstOrNull() }
    suspend fun movePlaylistEntry(entryId: Long, targetGroupId: Long) = write { db ->
        val entry = entriesDb(db).firstOrNull { it.id == entryId } ?: throw SimoDataException("条目已不存在。")
        requireGroup(db, targetGroupId, entry.isClip)
        if (entry.groupId != targetGroupId) {
            if (!entry.isClip && db.scalar("SELECT id FROM playlist_entry WHERE group_id=? AND ${if (entry.attachmentId != null) "attachment_id" else "track_id"}=? AND clip_filename IS NULL", targetGroupId, entry.attachmentId ?: entry.trackId) != null)
                throw SimoDataException("目标分类中已存在这首曲目或视频。")
            db.update("playlist_entry", cv("group_id" to targetGroupId, "sort_order" to (db.scalar("SELECT MAX(sort_order) FROM playlist_entry WHERE group_id=?", targetGroupId) ?: -1L) + 1), "id=?", arrayOf(entryId.toString()))
        }
    }
    suspend fun reorderPlaylistEntries(groupId: Long, expected: List<Long>, ordered: List<Long>) = write { db ->
        requireSameIds(expected, ordered)
        if (entriesDb(db, groupId).map { it.id }.toSet() != expected.toSet()) throw SimoDataException("列表内容已变化，请重新调整。")
        ordered.forEachIndexed { index, id -> db.update("playlist_entry", cv("sort_order" to index), "id=? AND group_id=?", arrayOf(id.toString(), groupId.toString())) }
    }
    suspend fun renamePlaylistEntry(entryId: Long, title: String) = write { db -> requireName(title); requireUpdated(db.update("playlist_entry", cv("title" to title.trim()), "id=?", arrayOf(entryId.toString()))) }
    suspend fun removePlaylistEntry(entryId: Long): String? = write { db ->
        val entry = entriesDb(db).firstOrNull { it.id == entryId } ?: throw SimoDataException("条目已不存在。")
        db.delete("playlist_entry", "id=?", arrayOf(entryId.toString())); entry.clipFilename
    }
    suspend fun removePlaylistGroup(id: Long) = write { db ->
        require(id !in listOf(1L, 2L)) { "默认分类不可删除。" }
        val group = groupsDb(db).firstOrNull { it.id == id } ?: throw SimoDataException("分类不存在。")
        val target = if (group.isClips) 2L else 1L
        for (entry in entriesDb(db, id)) {
            if (!entry.isClip) {
                val column = if (entry.attachmentId != null) "attachment_id" else "track_id"
                if (db.scalar("SELECT id FROM playlist_entry WHERE group_id=? AND $column=? AND clip_filename IS NULL", target, entry.attachmentId ?: entry.trackId) != null) {
                    db.delete("playlist_entry", "id=?", arrayOf(entry.id.toString())); continue
                }
            }
            db.update("playlist_entry", cv("group_id" to target, "sort_order" to (db.scalar("SELECT MAX(sort_order) FROM playlist_entry WHERE group_id=?", target) ?: -1L) + 1), "id=?", arrayOf(entry.id.toString()))
        }
        db.delete("playlist_group", "id=?", arrayOf(id.toString()))
    }

    suspend fun queueItems(refs: List<MediaRef>): List<QueueItem> = read { db -> refs.map { queueItemDb(db, it) } }
    private fun queueItemDb(db: SQLiteDatabase, ref: MediaRef): QueueItem = when (ref) {
        is MediaRef.Track -> {
            val (track, saved) = db.rows("SELECT t.*, p.position_ms AS resume_ms FROM track t LEFT JOIN audio_playback_position p ON p.track_id=t.id WHERE t.id=?", listOf(ref.id)) {
                trackRow(it) to (it.long("resume_ms") ?: 0L)
            }.firstOrNull() ?: throw SimoDataException("曲目已不存在。")
            val work = worksDb(db, track.workId).first()
            val network = settingDb(db, "networkTrack.${track.id}")?.let(JsonCodec::resource)
            val uri = if (network != null) "simo-network://track/${track.id}" else resolveTrackPath(db, work, track)
            QueueItem(ref, work.id, work.title, track.displayTitle, uri, track.fileType, track.durationMs, work.subtitle, track.effectiveCategoryKey, network?.sourceId, savedPositionMs = saved)
        }
        is MediaRef.Attachment -> {
            val attachment = db.rows("SELECT * FROM work_attachment WHERE id=?", listOf(ref.id), ::attachmentRow).firstOrNull() ?: throw SimoDataException("附件已不存在。")
            require(attachment.kind == "video") { "此附件不是视频。" }
            val work = worksDb(db, attachment.workId).first()
            val uri = IndividualFileLinkData.uri(db,attachment.mediaRef) ?: attachment.assetRelativePath?.let { Uri.fromFile(ownedAsset(it)).toString() }
                ?: boundAttachment(db,attachment.id)?.let { "simo-network://attachment/"+attachment.id } ?: resolveRelativePath(db, work, attachment.relativePath)
            QueueItem(ref, work.id, work.title, attachment.fileName, uri, attachment.fileName.substringAfterLast('.', ""), subtitle = work.subtitle, category = attachment.categoryKey)
        }
        is MediaRef.Clip -> {
            val clip = entriesDb(db).firstOrNull { it.id == ref.id && it.isClip } ?: throw SimoDataException("摘选已不存在。")
            val filename = clip.clipFilename!!; validateAssetPath(filename)
            QueueItem(ref, clip.workId ?: 0L, clip.workTitle, clip.title, Uri.fromFile(File(clipsDirectory, filename)).toString(), filename.substringAfterLast('.', ""), clip.clipDurationMs)
        }
    }
    fun ownedAsset(relativePath: String): File { validateAssetPath(relativePath); return File(assetsDirectory, relativePath) }
    private fun resolveTrackPath(db: SQLiteDatabase, work: WorkRecord, track: TrackRecord): String {
        IndividualFileLinkData.uri(db,track.mediaRef)?.let { return it }
        track.assetRelativePath?.let { return Uri.fromFile(ownedAsset(it)).toString() }
        if (track.filePath.startsWith("content://") || track.filePath.startsWith("file://")) return track.filePath
        if (track.filePath.startsWith('/')) return Uri.fromFile(File(track.filePath)).toString()
        return resolveRelativePath(db, work, track.relativePath ?: track.filePath)
    }
    private fun resolveRelativePath(db: SQLiteDatabase, work: WorkRecord, path: String): String {
        validateAssetPath(path)
        val root = sourcesDb(db).firstOrNull { it.id == work.sourceId }?.rootPath
        if (root?.startsWith("content://") == true) {
            // A SAF child document URI is recorded by the importer, never guessed by path concatenation.
            return settingDb(db, "android.document.${work.id}.$path") ?: throw SimoDataException("请重新关联外部文件夹位置。")
        }
        val directory = if (!root.isNullOrEmpty()) File(root.removePrefix("file://"), work.folderRelativePath) else File(work.folderPath)
        return Uri.fromFile(File(directory, path)).toString()
    }
    suspend fun savePlaybackPosition(ref: MediaRef, positionMs: Long) = write(notify = false) { db ->
        val position = positionMs.coerceAtLeast(0)
        when (ref) {
            is MediaRef.Track -> db.execSQL("UPDATE work SET last_played_track_id=?,last_played_position=?,last_played_at=? WHERE id=(SELECT work_id FROM track WHERE id=?)", arrayOf(ref.id, position, now(), ref.id))
            is MediaRef.Attachment -> upsertByKey(db, "video_playback_position", "attachment_id", ref.id, cv("position_ms" to position, "updated_at" to now()))
            is MediaRef.Clip -> settingDb(db, "android.clip.position.${ref.id}", position.toString())
        }
    }
    suspend fun playbackPosition(ref: MediaRef): Long = read { db -> when (ref) {
        is MediaRef.Track -> db.scalar("SELECT position_ms FROM audio_playback_position WHERE track_id=?", ref.id) ?: 0L
        is MediaRef.Attachment -> db.scalar("SELECT position_ms FROM video_playback_position WHERE attachment_id=?", ref.id) ?: 0L
        is MediaRef.Clip -> settingDb(db, "android.clip.position.${ref.id}")?.toLongOrNull() ?: 0L
    } }

    suspend fun subtitleTracks(trackId: Long): List<SubtitleTrack> = read { SubtitleData.tracks(it, trackId) }
    suspend fun subtitleVersions(subtitleTrackId: Long): List<SubtitleVersion> = read { SubtitleData.versions(it, subtitleTrackId) }
    suspend fun subtitleCues(versionId: Long): List<SubtitleCue> = read { SubtitleData.cues(it, versionId) }
    suspend fun activeSubtitleCues(trackId: Long): List<SubtitleCue> = read { SubtitleData.activeCues(it, trackId) }
    suspend fun importScripts(assignments: List<ScriptAssignment>, activate: Boolean = true): List<Long> = write { SubtitleData.import(it, assignments, activate) }
    suspend fun saveSubtitleVersion(subtitleTrackId: Long, cues: List<SubtitleCue>, note: String = "", expectedLatestVersionId: Long? = null): Long =
        write { SubtitleData.saveVersion(it, subtitleTrackId, cues, note, expectedLatestVersionId) }
    suspend fun activateSubtitleTrack(trackId: Long, subtitleTrackId: Long?) = write { SubtitleData.activate(it, trackId, subtitleTrackId) }
    suspend fun restoreSubtitleVersion(versionId: Long, trackId: Long): Long = write { SubtitleData.restore(it, versionId, trackId) }
    suspend fun pinSubtitleVersion(versionId: Long, pinned: Boolean) = write { db -> requireUpdated(db.update("subtitle_version", cv("is_pinned" to pinned), "id=?", arrayOf(versionId.toString()))) }
    suspend fun subtitleCleanupPreview(protectedVersionIds: Set<Long> = emptySet()): SubtitleCleanupSummary = read { SubtitleData.cleanupSummary(it, protectedVersionIds) }
    suspend fun cleanupSubtitleHistory(preview: SubtitleCleanupSummary, protectedVersionIds: Set<Long> = emptySet()): SubtitleCleanupSummary = write { SubtitleData.cleanup(it, preview, protectedVersionIds) }
    suspend fun clearTrackSubtitles(trackId: Long) = write { db ->
        require(db.scalar("SELECT id FROM track WHERE id=?", trackId) == trackId) { "音轨已不存在。" }
        db.delete("subtitle_track", "track_id=?", arrayOf(trackId.toString()))
    }
    suspend fun removeSubtitleTrack(subtitleTrackId: Long) = write { db -> requireUpdated(db.delete("subtitle_track", "id=?", arrayOf(subtitleTrackId.toString()))) }
    suspend fun deleteSubtitleVersion(versionId: Long, protectedVersionIds: Set<Long> = emptySet()) = write { SubtitleData.deleteVersion(it, versionId, protectedVersionIds) }
    suspend fun saveSubtitleReadingPosition(subtitleTrackId: Long, payload: String) = write(notify = false) { db ->
        JSONObject(payload); upsertByKey(db, "subtitle_reading_position", "subtitle_track_id", subtitleTrackId, cv("payload" to payload, "updated_at" to now())) }
    suspend fun subtitleReadingPosition(subtitleTrackId: Long): String? = read { db -> db.rows("SELECT payload FROM subtitle_reading_position WHERE subtitle_track_id=?", listOf(subtitleTrackId)) { it.text("payload")!! }.firstOrNull() }
    suspend fun saveAttachmentReadingPosition(attachmentId: Long, kind: String, payload: String) = write(notify = false) { db ->
        if (attachmentId==0L) return@write
        require(kind in setOf("pdf", "text")); JSONObject(payload)
        val values = cv("payload" to payload, "updated_at" to now())
        if (db.update("attachment_reading_position", values, "attachment_id=? AND kind=?", arrayOf(attachmentId.toString(), kind)) == 0)
            db.insertOrThrow("attachment_reading_position", null, values.apply { put("attachment_id", attachmentId); put("kind", kind) })
    }
    suspend fun attachmentReadingPosition(attachmentId: Long, kind: String): String? = read { db -> db.rows("SELECT payload FROM attachment_reading_position WHERE attachment_id=? AND kind=?", listOf(attachmentId, kind)) { it.text("payload")!! }.firstOrNull() }

    suspend fun callProfile(owner: ProfileOwner): CallProfile = read { ProfileData.get(it, owner) }
    suspend fun saveCallProfile(owner: ProfileOwner, profile: CallProfile) = write { ProfileData.save(it, owner, profile) }
    suspend fun effectiveCallProfile(workId: Long): CallProfile = read { db ->
        val work = worksDb(db, workId).firstOrNull() ?: throw SimoDataException("作品已不存在。")
        ProfileData.effective(db, work.copy(coverAssetPath = callOriginalImagePath(work.coverAssetPath)), creatorsDb(db).firstOrNull { it.id == work.creatorId })
    }
    /** Call framing starts from a preserved original cover, independently of library cropping. */
    fun callOriginalImagePath(path: String?): String? {
        if (path == null || path.startsWith('/') || "://" in path) return path
        val source = path.substringBeforeLast('.') + ".source.jpg"
        return source.takeIf { ownedAsset(it).isFile } ?: path
    }
    suspend fun recordListening(checkpoint: ListeningCheckpoint) = write(notify = false) { StatisticsData.record(it, checkpoint) }
    /** Compatibility with a service that has already accumulated audible whole-second deltas.
     * endedAtMs is the wall-clock timestamp of that checkpoint, not database completion time.
     * Pass delta seconds, never a session's running total.
     */
    suspend fun recordListening(delta: ListeningSessionDelta, endedAtMs: Long = System.currentTimeMillis()) = write(notify = false) { db ->
        if (delta.seconds > 0) {
            val work = worksDb(db, delta.workId).firstOrNull()
            StatisticsData.record(db, StatisticsData.splitDelta(delta, endedAtMs, work))
        }
    }
    suspend fun statistics(query: StatisticsQuery = StatisticsQuery()): StatisticsSnapshot = read { StatsAggregator.aggregate(bucketsDb(it, query)) }
    suspend fun listeningBuckets(query: StatisticsQuery = StatisticsQuery()): List<ListeningBucket> = read { bucketsDb(it, query) }
    suspend fun listeningHistory(query: StatisticsQuery = StatisticsQuery(), limit: Int = 1000): List<ListeningSessionDelta> = read { StatisticsData.history(it, query, limit) }

    suspend fun networkSources(): List<NetworkSource> = read { JsonCodec.networks(settingDb(it, NETWORK_SOURCES)) }
    suspend fun networkTrackResource(trackId: Long): NetworkTrackResource? = read { db -> settingDb(db, "networkTrack.$trackId")?.let(JsonCodec::resource) }
    suspend fun saveNetworkSource(source: NetworkSource): NetworkSource = write { NetworkData.saveSource(it, source) }
    suspend fun disableNetworkSource(sourceId: String) = write { NetworkData.disable(it, sourceId) }
    suspend fun importNetworkWork(sourceId: String, expectedSourceRevision: String, title: String, libraryKind: LibraryKind,
                                  tracks: List<NetworkImportTrack>, creatorId: Long? = null, coverAssetPath: String? = null): Long = write { db ->
        val source = JsonCodec.networks(settingDb(db, NETWORK_SOURCES)).firstOrNull { it.id == sourceId && it.enabled } ?: throw SimoDataException("网络来源不可用。")
        if (source.revision != expectedSourceRevision) throw SimoDataException("操作期间来源已改变，请重新连接。")
        require(tracks.size in 1..500 && tracks.map { it.relativePath }.distinct().size == tracks.size)
        val existing = settingsDb(db).filterKeys { it.startsWith("networkTrack.") }.values.map(JsonCodec::resource)
        for (track in tracks) {
            NetworkData.validatePath(track.relativePath); requireName(track.name)
            require(track.fileType.lowercase() in setOf("mp3", "m4a", "wav") && track.resource.sourceId == sourceId && track.resource.relativePath == track.relativePath)
            if (existing.any { it.sourceId == sourceId && it.relativePath == track.relativePath }) throw SimoDataException("所选文件已有作品，请保留原作品或取消选择。")
        }
        val key = "network-work:${UUID.randomUUID()}"
        val workId = saveWorkDb(db, WorkRecord(title = title, sourceId = source.librarySourceId, libraryKind = libraryKind,
            creatorId = creatorId, coverAssetPath = coverAssetPath, folderPath = key, folderRelativePath = key))
        tracks.forEachIndexed { index, t ->
            val id = saveTrackDb(db, TrackRecord(workId = workId, fileName = t.name, filePath = "network-track:${UUID.randomUUID()}",
                relativePath = t.relativePath, fileType = t.fileType, trackIndex = index, sortOrder = index, fileSize = t.byteCount, fileMtimeMs = t.modifiedAtMs))
            settingDb(db, "networkTrack.$id", JsonCodec.resource(t.resource))
        }; workId
    }
    suspend fun rebindNetworkSource(source: NetworkSource, expectedRevision: String, confirmedResources: Map<Long, NetworkTrackResource>): NetworkSource = write { db ->
        val old = JsonCodec.networks(settingDb(db, NETWORK_SOURCES)).firstOrNull { it.id == source.id } ?: throw SimoDataException("网络来源不存在。")
        if (old.revision != expectedRevision || source.librarySourceId != old.librarySourceId) throw SimoDataException("来源已变化，请重新确认。")
        val imported = settingsDb(db).filterKeys { it.startsWith("networkTrack.") }.mapNotNull { (key, json) ->
            val resource = JsonCodec.resource(json); if (resource.sourceId == old.id) key.substringAfterLast('.').toLong() to resource else null }.toMap()
        if (confirmedResources.keys != imported.keys) throw SimoDataException("必须核对该来源全部已导入音轨。")
        confirmedResources.forEach { (id, resource) -> require(resource.sourceId == old.id); NetworkData.validatePath(resource.relativePath)
            settingDb(db, "networkTrack.$id", JsonCodec.resource(resource)) }
        NetworkData.saveSource(db, source.copy(revision = UUID.randomUUID().toString()), allowAddressChange = true)
    }

    suspend fun preference(key: String): String? = read { settingDb(it, key) }
    suspend fun setPreference(key: String, value: String?) = write { db ->
        require(!key.startsWith("networkTrack.") && !key.startsWith("networkAttachment.") && !key.startsWith("catalog.root.") && key != NETWORK_SOURCES) { "Use the network transaction API for network configuration." }
        settingDb(db, key, value)
    }
    suspend fun preferences(): Map<String, String> = read(::settingsDb)
    suspend fun saveDirectLink(workId: Long, site: String, url: String, metadataJson: String) = write { db ->
        JSONObject(metadataJson); val values = cv("metadata_json" to metadataJson)
        if (db.update("work_direct_link", values, "work_id=? AND site=? AND source_url=?", arrayOf(workId.toString(), site, url)) == 0)
            db.insertOrThrow("work_direct_link", null, values.apply { put("work_id", workId); put("site", site); put("source_url", url); put("created_at", now()) })
    }

    suspend fun workDirectLinks(workId: Long): List<WorkDirectLink> = read { db ->
        db.rows("SELECT site,source_url,metadata_json FROM work_direct_link WHERE work_id=? ORDER BY created_at,rowid", listOf(workId)) {
            WorkDirectLink(it.text("site")!!, it.text("source_url")!!, it.text("metadata_json")!!)
        }
    }

    suspend fun ownedAudioRelinkSnapshot(workId: Long, trackId: Long): OwnedAudioRelinkSnapshot = read { db ->
        val work = worksDb(db, workId).singleOrNull() ?: error("作品已不存在。")
        val track = tracksDb(db, workId).singleOrNull { it.id == trackId } ?: error("音轨已不存在。")
        require(work.libraryKind == LibraryKind.PERSONAL && !track.isVideo) { "请选择个人音声中的音频。" }
        OwnedAudioRelinkSnapshot(work, track)
    }

    suspend fun replaceOwnedAudio(expected: OwnedAudioRelinkSnapshot, replacement: TrackRecord, operationId: String): TrackRecord = write(recoverPublicationFailure = true) { db ->
        require(UUID.fromString(operationId).toString() == operationId)
        val work = worksDb(db, expected.work.id).singleOrNull() ?: error("作品已不存在。")
        val prior = tracksDb(db, work.id).singleOrNull { it.id == expected.track.id } ?: error("音轨已不存在。")
        fun fingerprint(t: TrackRecord) = listOf(t.fileName, t.filePath, t.relativePath, t.fileType, t.isVideo,
            t.durationMs, t.fileSize, t.fileMtimeMs, t.assetRelativePath)
        require(work.libraryKind == LibraryKind.PERSONAL && !prior.isVideo && fingerprint(prior) == fingerprint(expected.track)) { "原音频已变化，请重新选择。" }
        require(replacement.workId == work.id && !replacement.isVideo && replacement.fileType in io.github.reyanna.simo.core.MediaClassification.audioTypes)
        val path = requireNotNull(replacement.assetRelativePath)
        val file = ownedAsset(path)
        require(path != prior.assetRelativePath && file.isFile && file.length() > 0 && file.canonicalPath == File(replacement.filePath).canonicalPath &&
            file.length() == replacement.fileSize && file.lastModified() == replacement.fileMtimeMs && (replacement.durationMs ?: 0) > 0) { "新音频已变化，请重新选择。" }
        require(db.scalar("SELECT COUNT(*) FROM track WHERE asset_relative_path=? OR file_path=?", path, replacement.filePath) == 0L) { "这个文件已被使用。" }
        fun rawRow(table: String, id: Long): JSONObject = db.rows("SELECT * FROM $table WHERE id=?", listOf(id)) { c -> JSONObject().apply {
            for (index in 0 until c.columnCount) put(c.getColumnName(index), when(c.getType(index)) {
                Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
                Cursor.FIELD_TYPE_INTEGER -> c.getLong(index)
                Cursor.FIELD_TYPE_FLOAT -> c.getDouble(index)
                else -> c.getString(index)
            })
        } }.single()
        val history = JSONArray(settingDb(db, "audioRelink.history") ?: "[]")
        require((0 until history.length()).none { history.getJSONObject(it).optString("operationId") == operationId }) { "这个替换操作已保存。" }
        history.put(JSONObject().put("operationId", operationId).put("createdAt", now()).put("work", rawRow("work", work.id))
            .put("track", rawRow("track", prior.id)).put("source", rawRow("source", work.sourceId))
            .put("networkBinding", settingDb(db, "networkTrack.${prior.id}") ?: JSONObject.NULL).put("replacementAsset", path))
        settingDb(db, "audioRelink.history", history.toString())
        if (prior.assetRelativePath == null) db.insertWithOnConflict("excluded_work_file", null,
            cv("work_id" to work.id, "kind" to "track", "relative_path" to (prior.relativePath ?: prior.fileName)), SQLiteDatabase.CONFLICT_IGNORE)
        IndividualFileLinkData.remove(db,prior.mediaRef)
        requireUpdated(db.update("track", cv("file_name" to replacement.fileName, "file_path" to file.absolutePath,
            "relative_path" to path, "file_rel" to path, "file_type" to replacement.fileType,
            "duration_ms" to replacement.durationMs, "file_size" to replacement.fileSize, "file_mtime" to replacement.fileMtimeMs,
            "asset_relative_path" to path), "id=? AND work_id=?", arrayOf(prior.id.toString(), work.id.toString())))
        settingDb(db, "networkTrack.${prior.id}", null)
        tracksDb(db, work.id).single { it.id == prior.id }
    }

    suspend fun createWorkCategory(workId: Long, title: String): WorkCategory = write { db ->
        requireName(title)
        val work = worksDb(db, workId).singleOrNull() ?: error("作品已不存在。")
        require(work.customCategories.none { it.title == title.trim() } && title.trim() !in work.categoryTitleOverrides.values) { "分类名称已存在。" }
        val category = WorkCategory("custom-${UUID.randomUUID()}", title.trim(), (work.customCategories.maxOfOrNull { it.sortOrder } ?: -1) + 1)
        requireUpdated(db.update("work", cv("custom_categories" to JsonCodec.categories(work.customCategories + category), "updated_at" to now()), "id=?", arrayOf(workId.toString())))
        category
    }
    suspend fun renameWorkCategory(workId: Long, key: String, title: String) = write { db ->
        requireName(title)
        val work = worksDb(db, workId).singleOrNull() ?: error("作品已不存在。")
        require(key in workCategoryKeys(db, work)) { "分类已变化，请重新打开。" }
        require(work.customCategories.none { it.key != key && (work.categoryTitleOverrides[it.key] ?: it.title) == title.trim() } &&
            work.categoryTitleOverrides.none { it.key != key && it.value == title.trim() }) { "分类名称已存在。" }
        requireUpdated(db.update("work", cv("category_title_overrides" to JSONObject(work.categoryTitleOverrides + (key to title.trim())).toString(), "updated_at" to now()), "id=?", arrayOf(workId.toString())))
    }
    suspend fun reorderWorkCategories(workId: Long, expected: List<String>, ordered: List<String>) = write { db ->
        val work = worksDb(db, workId).singleOrNull() ?: error("作品已不存在。")
        require(work.categoryOrder == expected && ordered.distinct().size == ordered.size && ordered.toSet() == workCategoryKeys(db, work)) { "分类已变化，请重新打开。" }
        requireUpdated(db.update("work", cv("category_order" to JSONArray(ordered).toString(), "updated_at" to now()), "id=?", arrayOf(workId.toString())))
    }
    private fun workCategoryKeys(db: SQLiteDatabase, work: WorkRecord): Set<String> =
        setOf("main", "bonus", "voiceMessage", "talk", "soundEffect", "other", "attachments") + work.customCategories.map { it.key } +
            tracksDb(db, work.id).map { it.effectiveCategoryKey } + attachmentsDb(db, work.id).map { it.categoryKey }

    suspend fun removeWorkCategory(workId: Long, key: String) = write { db ->
        val work = worksDb(db, workId).singleOrNull() ?: error("作品已不存在。")
        require(work.customCategories.any { it.key == key && !it.isBuiltin }) { "只能移除自定义分组。" }
        db.update("track", cv("category_override" to null), "work_id=? AND category_override=?", arrayOf(workId.toString(), key))
        db.update("work_attachment", cv("category_key" to "attachments"), "work_id=? AND category_key=?", arrayOf(workId.toString(), key))
        requireUpdated(db.update("work", cv("custom_categories" to JsonCodec.categories(work.customCategories.filterNot { it.key == key }),
            "category_order" to JSONArray(work.categoryOrder.filterNot { it == key }).toString(),
            "category_title_overrides" to JSONObject(work.categoryTitleOverrides - key).toString(), "updated_at" to now()), "id=?", arrayOf(workId.toString())))
    }

    suspend fun reorderWorkMedia(workId: Long, expectedCategoryOrder: List<String>, expected: List<WorkMediaOrder>,
                                 categoryOrder: List<String>, ordered: List<WorkMediaOrder>) = write { db ->
        val work = worksDb(db, workId).singleOrNull() ?: error("作品已不存在。")
        val tracks = tracksDb(db, workId)
        val attachments = attachmentsDb(db, workId)
        val actual = tracks.map { WorkMediaOrder(it.mediaRef, it.effectiveCategoryKey, it.sortOrder) } +
            attachments.map { WorkMediaOrder(it.mediaRef, it.categoryKey, it.sortOrder) }
        require(expected.map { it.ref }.distinct().size == expected.size && actual.toSet() == expected.toSet() && work.categoryOrder == expectedCategoryOrder) { "作品内容已变化，请重新拖动。" }
        require(ordered.map { it.ref }.toSet() == actual.map { it.ref }.toSet() && ordered.size == actual.size &&
            categoryOrder.distinct().size == categoryOrder.size && categoryOrder.all { it.isNotBlank() } &&
            ordered.all { it.categoryKey in categoryOrder } && ordered.map { it.sortOrder } == ordered.indices.toList()) { "排序条目不一致。" }
        val known = actual.map { it.categoryKey }.toSet() + work.customCategories.map { it.key } + work.categoryOrder +
            setOf("main", "bonus", "talk", "voiceMessage", "soundEffect", "other", "attachments", "freeTalk", "music")
        require(categoryOrder.all { it in known }) { "分类已变化，请重新拖动。" }
        ordered.forEach { item -> when(val ref = item.ref) {
            is MediaRef.Track -> {
                val prior = tracks.single { it.id == ref.id }
                val values = cv("sort_order" to item.sortOrder)
                if (prior.effectiveCategoryKey != item.categoryKey) values.put("category_override", item.categoryKey)
                requireUpdated(db.update("track", values, "id=? AND work_id=?", arrayOf(ref.id.toString(), workId.toString())))
            }
            is MediaRef.Attachment -> requireUpdated(db.update("work_attachment", cv("category_key" to item.categoryKey, "sort_order" to item.sortOrder), "id=? AND work_id=?", arrayOf(ref.id.toString(), workId.toString())))
            is MediaRef.Clip -> error("请选择作品内音轨或附件。")
        } }
        requireUpdated(db.update("work", cv("category_order" to JSONArray(categoryOrder).toString(), "updated_at" to now()), "id=?", arrayOf(workId.toString())))
    }

    // Focused helpers share this repository's transaction/observer boundary.
    internal suspend fun <T> readDomain(block: (SQLiteDatabase) -> T): T = read(block)
    internal suspend fun <T> writeDomain(notify: Boolean = true, block: (SQLiteDatabase) -> T): T = write(notify, block = block)

    private fun sourcesDb(db: SQLiteDatabase) = db.rows("SELECT * FROM source ORDER BY id") { c ->
        LibrarySource(c.long("id")!!, c.text("name")!!, SourceKind.from(c.text("type")!!), c.text("root_path"), c.bool("enabled"), c.text("grouping") ?: "automatic", c.long("created_at")!!) }
    private fun worksDb(db: SQLiteDatabase, id: Long? = null) = db.rows("""SELECT w.*,
        (SELECT COUNT(*) FROM track t WHERE t.work_id=w.id AND t.is_video=0) AS track_count,
        (SELECT COUNT(*) FROM work_attachment a WHERE a.work_id=w.id AND a.kind='video') AS video_count,
        (SELECT COALESCE(SUM(duration_ms),0) FROM track t WHERE t.work_id=w.id AND t.is_video=0) AS total_duration
        FROM work w ${if (id != null) "WHERE w.id=?" else ""} ORDER BY w.created_at DESC,w.id DESC""", if (id != null) listOf(id) else emptyList()) { c ->
        WorkRecord(c.long("id")!!, c.text("title_override") ?: c.text("title")!!, c.long("source_id")!!,
            LibraryKind.from(c.text("library_kind")), c.long("creator_id"), c.text("rj_code_override") ?: c.text("rj_code"),
            c.text("circle_name_override") ?: c.text("circle_name"), c.text("seiyuu_names_override")?.let(JsonCodec::strings)
                ?: listOfNotNull(c.text("seiyuu_name")?.takeIf { it.isNotBlank() }), c.text("cover_path"), c.text("cover_asset_path"),
            PlayerCoverMode.from(c.text("player_cover_mode")), c.text("folder_path")!!, c.text("folder_rel") ?: "", c.long("rating")!!.toInt(),
            c.bool("favorite"), c.bool("listened"), c.long("play_count")!!.toInt(), c.long("last_played_track_id"), c.long("last_played_position") ?: 0L,
            c.long("last_played_at"), c.text("script_path"), c.long("created_at")!!, c.long("updated_at")!!, c.long("track_count")!!.toInt(),
            c.long("video_count")!!.toInt(), c.long("total_duration") ?: 0L, JsonCodec.categories(c.text("custom_categories")),
            JsonCodec.strings(c.text("category_order")), JsonCodec.stringMap(c.text("category_title_overrides"))) }
    private fun tracksDb(db: SQLiteDatabase, workId: Long? = null) = db.rows("SELECT * FROM track ${if (workId != null) "WHERE work_id=?" else ""} ORDER BY sort_order,track_index,id", if (workId != null) listOf(workId) else emptyList(), ::trackRow)
    private fun trackRow(c: Cursor) = TrackRecord(c.long("id")!!, c.long("work_id")!!, c.text("file_name")!!, c.text("file_path")!!,
        c.text("file_rel") ?: c.text("relative_path"), c.text("file_type")!!, c.bool("is_video"), c.long("track_index")!!.toInt(),
        c.text("title_override") ?: c.text("title"), c.long("duration_ms"), c.long("file_size"), c.long("file_mtime"),
        c.text("category") ?: "main", c.text("category_override"), c.long("sort_order")!!.toInt(), c.text("asset_relative_path"), c.long("created_at")!!)
    private fun attachmentsDb(db: SQLiteDatabase, workId: Long? = null) = db.rows("SELECT * FROM work_attachment ${if (workId != null) "WHERE work_id=?" else ""} ORDER BY sort_order,id", if (workId != null) listOf(workId) else emptyList(), ::attachmentRow)
    private fun attachmentRow(c: Cursor) = AttachmentRecord(c.long("id")!!, c.long("work_id")!!, c.text("relative_path")!!, c.text("kind")!!,
        c.long("byte_count") ?: 0L, c.text("asset_relative_path"), c.text("category_key") ?: "attachments", c.long("sort_order")!!.toInt())
    private fun creatorsDb(db: SQLiteDatabase): List<CreatorRecord> {
        val order = JsonCodec.strings(settingDb(db, "library.directoryOrder.creator")).withIndex().associate { it.value to it.index }
        return db.rows("SELECT * FROM creator ORDER BY name,id") { c -> CreatorRecord(c.long("id")!!, c.text("name")!!, c.text("avatar_asset_path"), c.text("cover_mode")!!,
            c.text("cover_asset_path"), c.text("note") ?: "", c.long("created_at")!!, c.long("updated_at")!!) }.sortedBy { order[it.id.toString()] ?: Int.MAX_VALUE }
    }
    private fun favoritesDb(db: SQLiteDatabase) = db.rows("SELECT * FROM favorite_group ORDER BY sort_order,id") { FavoriteGroup(it.long("id")!!, it.text("name")!!, it.long("sort_order")!!.toInt()) }
    private fun groupsDb(db: SQLiteDatabase) = db.rows("SELECT * FROM playlist_group ORDER BY is_clips,sort_order,id") { PlaylistGroup(it.long("id")!!, it.text("name")!!, it.bool("is_clips"), it.long("sort_order")!!.toInt()) }
    private fun entriesDb(db: SQLiteDatabase, groupId: Long? = null) = db.rows("""SELECT e.*, COALESCE(t.work_id,a.work_id,e.cover_work_id) AS resolved_work_id,
        CASE WHEN e.clip_filename IS NULL THEN COALESCE(t.title_override,e.title) ELSE e.title END AS displayed_title,
        CASE WHEN e.clip_filename IS NULL THEN COALESCE(w.title_override,w.title,e.work_title) ELSE e.work_title END AS displayed_work_title
        FROM playlist_entry e LEFT JOIN track t ON t.id=e.track_id LEFT JOIN work_attachment a ON a.id=e.attachment_id
        LEFT JOIN work w ON w.id=COALESCE(t.work_id,a.work_id,e.cover_work_id)
        ${if (groupId != null) "WHERE e.group_id=?" else ""} ORDER BY e.group_id,e.sort_order,e.id""", if (groupId != null) listOf(groupId) else emptyList()) { c ->
        PlaylistEntry(c.long("id")!!, c.long("group_id")!!, c.text("displayed_title")!!, c.text("displayed_work_title")!!, c.long("track_id"), c.long("attachment_id"), c.long("resolved_work_id"),
            c.long("start_ms"), c.long("end_ms"), c.text("clip_filename"), c.long("merged_ms"), c.long("sort_order")!!.toInt(), c.long("created_at")!!) }
    private fun nextMediaOrder(db: SQLiteDatabase, workId: Long) = maxOf(db.scalar("SELECT MAX(sort_order) FROM track WHERE work_id=?", workId) ?: -1L,
        db.scalar("SELECT MAX(sort_order) FROM work_attachment WHERE work_id=?", workId) ?: -1L) + 1
    private fun requireGroup(db: SQLiteDatabase, groupId: Long, clips: Boolean) {
        if (db.scalar("SELECT 1 FROM playlist_group WHERE id=? AND is_clips=?", groupId, if (clips) 1 else 0) != 1L) throw SimoDataException("请选择对应类型的分类。")
    }

    companion object {
        internal const val NETWORK_SOURCES = "networkLibrary.sources.v1"
        internal fun now() = System.currentTimeMillis()
        internal fun requireName(name: String) { if (name.isBlank()) throw SimoDataException("请输入名称。") }
        internal fun requireUpdated(count: Int) { if (count != 1) throw SimoDataException("资料已变化，请重新打开。") }
        internal fun <T> requireSameIds(expected: List<T>, ordered: List<T>) {
            if (expected.size != expected.distinct().size || ordered.size != ordered.distinct().size || expected.toSet() != ordered.toSet()) throw SimoDataException("排序条目不一致。")
        }
        internal fun validateAssetPath(path: String) {
            require(path.isNotBlank() && !path.startsWith('/') && !path.contains('\\') && !path.contains('\u0000') &&
                path.split('/').all { it.isNotEmpty() && it != "." && it != ".." }) { "文件相对路径无效。" }
        }
        internal fun cv(vararg pairs: Pair<String, Any?>) = ContentValues().apply { pairs.forEach { (key, value) -> when (value) {
            null -> putNull(key); is String -> put(key, value); is Long -> put(key, value); is Int -> put(key, value); is Boolean -> put(key, if (value) 1 else 0)
            is Double -> put(key, value); is Float -> put(key, value); is ByteArray -> put(key, value); else -> error("Unsupported SQL value: ${value.javaClass.simpleName}")
        } } }
        internal fun upsertByKey(db: SQLiteDatabase, table: String, key: String, id: Any, values: ContentValues) {
            if (db.update(table, values, "$key=?", arrayOf(id.toString())) == 0) { val insert = ContentValues(values); insert.putAll(cv(key to id)); db.insertOrThrow(table, null, insert) }
        }
        internal fun settingDb(db: SQLiteDatabase, key: String): String? = db.rows("SELECT value FROM app_setting WHERE key=?", listOf(key)) { it.text("value")!! }.firstOrNull()
        internal fun settingDb(db: SQLiteDatabase, key: String, value: String?) {
            if (value == null) db.delete("app_setting", "key=?", arrayOf(key))
            else upsertByKey(db, "app_setting", "key", key, cv("value" to value, "updated_at" to now()))
        }
        internal fun settingsDb(db: SQLiteDatabase) = db.rows("SELECT key,value FROM app_setting") { it.text("key")!! to it.text("value")!! }.toMap()
        internal fun bucketsDb(db: SQLiteDatabase, query: StatisticsQuery): List<ListeningBucket> {
            val where = mutableListOf<String>(); val args = mutableListOf<Any?>()
            query.fromDate?.let { LocalDate.parse(it); where += "p.date_key>=?"; args += it }
            query.throughDate?.let { LocalDate.parse(it); where += "p.date_key<=?"; args += it }
            query.libraryKind?.let { where += "COALESCE(w.library_kind,p.library_kind)=?"; args += it.raw }
            return db.rows("""SELECT p.*,COALESCE(w.title_override,w.title,p.title) AS shown_title,
                COALESCE(w.circle_name_override,w.circle_name,p.circle_name) AS shown_circle,
                COALESCE(w.seiyuu_names_override,p.seiyuu_names) AS shown_performers,
                COALESCE(w.seiyuu_name,p.scanned_seiyuu) AS shown_scanned_performer,
                COALESCE(w.library_kind,p.library_kind) AS shown_library,
                COALESCE(w.creator_id,p.creator_id) AS shown_creator_id,COALESCE(c.name,p.creator_name) AS shown_creator_name
                FROM play_statistic p LEFT JOIN work w ON w.id=p.work_id LEFT JOIN creator c ON c.id=COALESCE(w.creator_id,p.creator_id)
                ${if (where.isEmpty()) "" else "WHERE " + where.joinToString(" AND ")} ORDER BY p.date_key,p.hour_slot,p.work_id""", args) { c ->
                ListeningBucket(c.text("date_key")!!, c.long("hour_slot")!!.toInt(), c.long("work_id")!!, c.long("seconds")!!, c.text("shown_title"), c.text("shown_circle"),
                    c.text("shown_performers")?.let(JsonCodec::strings) ?: listOfNotNull(c.text("shown_scanned_performer")?.takeIf { it.isNotBlank() }),
                    c.text("shown_library")?.let(LibraryKind::from), c.long("shown_creator_id"), c.text("shown_creator_name")) }
        }
    }
}
