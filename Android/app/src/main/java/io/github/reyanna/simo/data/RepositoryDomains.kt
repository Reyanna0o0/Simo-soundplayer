package io.github.reyanna.simo.data

import android.database.sqlite.SQLiteDatabase
import io.github.reyanna.simo.core.ListeningCheckpoint
import io.github.reyanna.simo.data.SimoRepository.Companion.NETWORK_SOURCES
import io.github.reyanna.simo.data.SimoRepository.Companion.cv
import io.github.reyanna.simo.data.SimoRepository.Companion.now
import io.github.reyanna.simo.data.SimoRepository.Companion.requireName
import io.github.reyanna.simo.data.SimoRepository.Companion.requireUpdated
import io.github.reyanna.simo.data.SimoRepository.Companion.settingDb
import io.github.reyanna.simo.data.SimoRepository.Companion.validateAssetPath
import org.json.JSONArray
import java.net.URI
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

internal object ProfileData {
    private fun validateOwner(db: SQLiteDatabase, owner: ProfileOwner) {
        require(owner.kind in setOf("work", "creator", "localUser"))
        if (owner.kind == "localUser") require(owner.id == 0L)
        else if (db.scalar("SELECT 1 FROM ${owner.kind} WHERE id=?", owner.id) != 1L) throw SimoDataException("通话资料所属的作品或创作者已不存在。")
    }
    fun get(db: SQLiteDatabase, owner: ProfileOwner): CallProfile {
        validateOwner(db, owner)
        val json = db.rows("SELECT profile_json FROM call_profile WHERE owner_kind=? AND owner_id=?", listOf(owner.kind, owner.id)) { it.text("profile_json")!! }.firstOrNull()
        return json?.let(JsonCodec::profile) ?: when (owner.kind) {
            "creator" -> CallProfile(backgroundMode = "none")
            "localUser" -> CallProfile(avatarMode = "none", backgroundMode = "none")
            else -> CallProfile()
        }
    }
    fun save(db: SQLiteDatabase, owner: ProfileOwner, profile: CallProfile) {
        validateOwner(db, owner)
        require(profile.avatarMode in setOf("inherit", "custom", "none") && profile.backgroundMode in setOf("inherit", "custom", "none", "avatar"))
        require(profile.backgroundKind in setOf("image", "video"))
        listOf(profile.avatarFraming, profile.backgroundFraming).forEach { f ->
            require(f.zoom.isFinite() && f.zoom in 0.25..5.0 && f.offsetX.isFinite() && f.offsetX in -1.0..1.0 && f.offsetY.isFinite() && f.offsetY in -1.0..1.0)
            require(f.fillMode in setOf("black", "blur") && (f.contentMode == null || f.contentMode in setOf("fit", "fill")))
        }
        profile.avatarAssetPath?.let(::validateAssetPath); profile.backgroundAssetPath?.let(::validateAssetPath)
        require(profile.avatarMode != "custom" || profile.avatarAssetPath != null) { "请选择通话头像。" }
        require(profile.backgroundMode != "custom" || profile.backgroundAssetPath != null) { "请选择通话背景。" }
        val values = cv("profile_json" to JsonCodec.profile(profile), "updated_at" to now())
        if (db.update("call_profile", values, "owner_kind=? AND owner_id=?", arrayOf(owner.kind, owner.id.toString())) == 0)
            db.insertOrThrow("call_profile", null, values.apply { put("owner_kind", owner.kind); put("owner_id", owner.id) })
    }
    fun effective(db: SQLiteDatabase, work: WorkRecord, creator: CreatorRecord?): CallProfile {
        val workProfile = get(db, ProfileOwner("work", work.id))
        val author = creator?.takeIf { work.libraryKind == LibraryKind.PERSONAL }
        val creatorProfile = author?.let { get(db, ProfileOwner("creator", it.id)) }
        val parentAvatar = when (creatorProfile?.avatarMode) { "none" -> null; "custom" -> creatorProfile.avatarAssetPath; else -> author?.avatarAssetPath }
        val workCover = work.coverAssetPath ?: work.coverPath
        val avatar = when (workProfile.avatarMode) { "none" -> null; "custom" -> workProfile.avatarAssetPath; else -> if (work.libraryKind == LibraryKind.COLLECTION) workCover else parentAvatar }
        val inheritsCover = work.libraryKind == LibraryKind.COLLECTION && workProfile.backgroundMode == "inherit"
        val backgroundProfile = if (workProfile.backgroundMode == "inherit" && !inheritsCover) creatorProfile else workProfile
        val background = if (inheritsCover) workCover else when (backgroundProfile?.backgroundMode) {
            "custom" -> backgroundProfile.backgroundAssetPath; "avatar" -> if (workProfile.backgroundMode == "inherit") parentAvatar else avatar; else -> null
        }
        val names = (if (work.libraryKind == LibraryKind.PERSONAL) listOfNotNull(author?.name) else work.seiyuuNames).map(String::trim).filter(String::isNotEmpty)
        val displayName = workProfile.roleName.trim().ifEmpty { names.singleOrNull() ?: work.title.trim().ifEmpty { "通话中" } }
        return workProfile.copy(roleName = displayName,
            avatarAssetPath = avatar, backgroundAssetPath = background,
            avatarFraming = if (workProfile.avatarMode == "inherit" && work.libraryKind == LibraryKind.PERSONAL) creatorProfile?.avatarFraming ?: CallFraming() else workProfile.avatarFraming,
            backgroundFraming = backgroundProfile?.backgroundFraming ?: CallFraming(),
            backgroundKind = if (inheritsCover || backgroundProfile?.backgroundMode == "avatar") "image" else backgroundProfile?.backgroundKind ?: "image")
    }
}

internal object StatisticsData {
    fun splitDelta(delta: ListeningSessionDelta, endedAtMs: Long, work: WorkRecord?): ListeningCheckpoint {
        require(delta.seconds > 0 && delta.seconds <= Long.MAX_VALUE / 1000)
        val zone = ZoneId.of(delta.startTimeZoneId)
        var cursor = Math.subtractExact(endedAtMs, delta.seconds * 1000)
        var remainderMs = 0L
        val buckets = mutableListOf<ListeningBucket>()
        while (cursor < endedAtMs) {
            val time = Instant.ofEpochMilli(cursor).atZone(zone)
            val next = time.withMinute(0).withSecond(0).withNano(0).plusHours(1).toInstant().toEpochMilli()
            val end = minOf(endedAtMs, maxOf(next, cursor + 1))
            val elapsed = end - cursor + remainderMs; val seconds = elapsed / 1000; remainderMs = elapsed % 1000
            if (seconds > 0) buckets += ListeningBucket(time.toLocalDate().toString(), time.hour, delta.workId, seconds,
                delta.workTitle, work?.circleName, work?.seiyuuNames.orEmpty(), delta.libraryKind, delta.creatorId, delta.creatorName)
            cursor = end
        }
        return ListeningCheckpoint(buckets, delta)
    }
    fun record(db: SQLiteDatabase, checkpoint: ListeningCheckpoint) {
        val detail = checkpoint.session
        require(checkpoint.buckets.all { it.seconds > 0 && it.hour in 0..23 && it.workId >= 0 })
        require(detail == null || detail.seconds == checkpoint.buckets.sumOf { it.seconds }) { "统计桶与会话增量不一致。" }
        for (bucket in checkpoint.buckets) {
            LocalDate.parse(bucket.dateKey)
            val values = cv("date_key" to bucket.dateKey, "hour_slot" to bucket.hour, "work_id" to bucket.workId,
                "seconds" to bucket.seconds, "title" to bucket.title, "circle_name" to bucket.circleName, "seiyuu_names" to JSONArray(bucket.seiyuuNames).toString(),
                "library_kind" to bucket.libraryKind?.raw, "creator_id" to bucket.creatorId, "creator_name" to bucket.creatorName)
            val current = db.scalar("SELECT seconds FROM play_statistic WHERE date_key=? AND hour_slot=? AND work_id=?", bucket.dateKey, bucket.hour, bucket.workId)
            if (current == null) db.insertOrThrow("play_statistic", null, values)
            else { values.put("seconds", Math.addExact(current, bucket.seconds)); db.update("play_statistic", values, "date_key=? AND hour_slot=? AND work_id=?", arrayOf(bucket.dateKey, bucket.hour.toString(), bucket.workId.toString())) }
        }
        if (detail != null && detail.seconds > 0) {
            require(detail.workId >= 0); LocalDate.parse(detail.startDateKey); ZoneId.of(detail.startTimeZoneId)
            val existing = db.rows("SELECT * FROM play_history WHERE session_id=?", listOf(detail.sessionId)) { c ->
                Triple(c.long("work_id")!!, c.long("track_id")!!, c.long("seconds")!!) }.firstOrNull()
            if (existing != null) {
                require(existing.first == detail.workId && existing.second == detail.trackId) { "不能复用其他媒体的收听会话身份。" }
                db.update("play_history", cv("seconds" to Math.addExact(existing.third, detail.seconds)), "session_id=?", arrayOf(detail.sessionId))
            } else db.insertOrThrow("play_history", null, cv("session_id" to detail.sessionId, "started_at" to detail.startedAtMs,
                "start_date_key" to detail.startDateKey, "start_time_zone_id" to detail.startTimeZoneId, "work_id" to detail.workId, "track_id" to detail.trackId,
                "work_title" to detail.workTitle, "track_title" to detail.trackTitle, "is_saved_clip" to detail.isSavedClip, "seconds" to detail.seconds,
                "library_kind" to detail.libraryKind?.raw, "creator_id" to detail.creatorId, "creator_name" to detail.creatorName))
        }
    }
    fun history(db: SQLiteDatabase, query: StatisticsQuery, limit: Int): List<ListeningSessionDelta> {
        require(limit in 1..100_000)
        val clauses = mutableListOf<String>(); val args = mutableListOf<Any?>()
        query.fromDate?.let { LocalDate.parse(it); clauses += "start_date_key>=?"; args += it }
        query.throughDate?.let { LocalDate.parse(it); clauses += "start_date_key<=?"; args += it }
        query.libraryKind?.let { clauses += "library_kind=?"; args += it.raw }
        return db.rows("SELECT * FROM play_history ${if (clauses.isEmpty()) "" else "WHERE " + clauses.joinToString(" AND ")} ORDER BY started_at DESC,session_id LIMIT $limit", args) { c ->
            ListeningSessionDelta(c.text("session_id")!!, c.long("started_at")!!, c.text("start_date_key")!!, c.text("start_time_zone_id")!!,
                c.long("work_id")!!, c.long("track_id")!!, c.text("work_title")!!, c.text("track_title")!!, c.bool("is_saved_clip"), c.long("seconds")!!,
                c.text("library_kind")?.let(LibraryKind::from), c.long("creator_id"), c.text("creator_name")) }
    }
}

internal object NetworkData {
    fun validatePath(path: String, allowRoot: Boolean = false) {
        if (path.isEmpty() && allowRoot) return
        validateAssetPath(path)
    }
    private fun validateSource(s: NetworkSource) {
        requireName(s.name); UUID.fromString(s.id); UUID.fromString(s.revision)
        require(s.kind in setOf(SourceKind.HTTP, SourceKind.WEBDAV, SourceKind.SMB))
        val uri = URI(s.endpoint)
        require(uri.userInfo == null && uri.rawQuery == null && uri.rawFragment == null) { "来源地址不能包含账户、查询参数或片段。" }
        require(!uri.host.isNullOrEmpty()) { "请输入有效服务器地址。" }
        when (s.kind) {
            SourceKind.SMB -> require(uri.scheme.equals("smb", true) && uri.path.trim('/').isNotEmpty()) { "SMB 地址应包含共享名。" }
            else -> { require(uri.scheme.lowercase() in setOf("http", "https")); require(uri.scheme.lowercase() != "http" || s.allowsInsecureHttp) { "HTTP 需要为该来源明确启用。" } }
        }
        require(!uri.path.contains('\\') && !uri.path.contains('\u0000') && uri.path.split('/').none { it == "." || it == ".." })
        s.directHttpPath?.let { require(s.kind == SourceKind.HTTP); validatePath(it) }
    }
    fun saveSource(db: SQLiteDatabase, input: NetworkSource, allowAddressChange: Boolean = false): NetworkSource {
        validateSource(input)
        val existing = JsonCodec.networks(settingDb(db, NETWORK_SOURCES)).toMutableList()
        val old = existing.firstOrNull { it.id == input.id }
        if (old != null && old.librarySourceId != input.librarySourceId) throw SimoDataException("来源编号不能改变。")
        if (old != null && !allowAddressChange && (old.endpoint != input.endpoint || old.directHttpPath != input.directHttpPath || old.kind != input.kind)) {
            val hasTracks = SimoRepository.settingsDb(db).filterKeys { it.startsWith("networkTrack.") }.values.any { JsonCodec.resource(it).sourceId == old.id }
            if (hasTracks) throw SimoDataException("请先核对原音轨，再确认重新绑定。")
        }
        val values = cv("name" to input.name.trim(), "type" to input.kind.raw, "root_path" to input.endpoint, "enabled" to input.enabled, "grouping" to "wholeFolder")
        val sourceId = if (old == null) {
            require(input.librarySourceId == 0L) { "新网络来源不能占用已有来源。" }; values.put("created_at", now()); db.insertOrThrow("source", null, values)
        } else { requireUpdated(db.update("source", values, "id=?", arrayOf(old.librarySourceId.toString()))); old.librarySourceId }
        val saved = input.copy(librarySourceId = sourceId, name = input.name.trim(), revision = UUID.randomUUID().toString())
        existing.removeAll { it.id == input.id }; existing += saved
        settingDb(db, NETWORK_SOURCES, JsonCodec.networks(existing)); return saved
    }
    /** Credential deletion itself belongs to the platform credential service. */
    fun disable(db: SQLiteDatabase, sourceId: String): String? {
        val sources = JsonCodec.networks(settingDb(db, NETWORK_SOURCES))
        val old = sources.firstOrNull { it.id == sourceId } ?: throw SimoDataException("来源不存在。")
        val updated = old.copy(enabled = false, credentialReference = null, revision = UUID.randomUUID().toString())
        settingDb(db, NETWORK_SOURCES, JsonCodec.networks(sources.map { if (it.id == sourceId) updated else it }))
        requireUpdated(db.update("source", cv("enabled" to false), "id=?", arrayOf(old.librarySourceId.toString())))
        return old.credentialReference
    }
}
