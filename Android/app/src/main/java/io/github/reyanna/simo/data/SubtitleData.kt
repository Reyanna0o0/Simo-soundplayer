package io.github.reyanna.simo.data

import android.database.sqlite.SQLiteDatabase
import io.github.reyanna.simo.data.SimoRepository.Companion.cv
import io.github.reyanna.simo.data.SimoRepository.Companion.now
import io.github.reyanna.simo.data.SimoRepository.Companion.requireUpdated

internal object SubtitleData {
    fun tracks(db: SQLiteDatabase, trackId: Long): List<SubtitleTrack> = db.rows("""SELECT s.*,
        (SELECT COUNT(*) FROM subtitle_version v WHERE v.subtitle_track_id=s.id) AS version_count,
        (SELECT id FROM subtitle_version v WHERE v.subtitle_track_id=s.id ORDER BY version_no DESC,id DESC LIMIT 1) AS latest_version_id,
        (SELECT cue_count FROM subtitle_version v WHERE v.subtitle_track_id=s.id ORDER BY version_no DESC,id DESC LIMIT 1) AS active_cue_count
        FROM subtitle_track s WHERE track_id=? ORDER BY created_at,id""", listOf(trackId)) { c ->
        SubtitleTrack(c.long("id")!!, c.long("track_id")!!, c.text("kind")!!, c.text("language"), c.text("label") ?: "", c.bool("is_active"),
            c.bool("prefers_timed_sidecar"), c.long("created_at")!!, c.long("version_count")!!.toInt(), (c.long("active_cue_count") ?: 0L).toInt(), c.long("latest_version_id")) }
    fun versions(db: SQLiteDatabase, subtitleTrackId: Long): List<SubtitleVersion> = db.rows("SELECT * FROM subtitle_version WHERE subtitle_track_id=? ORDER BY version_no,id", listOf(subtitleTrackId)) { c ->
        SubtitleVersion(c.long("id")!!, c.long("subtitle_track_id")!!, c.long("version_no")!!.toInt(), c.text("note") ?: "", c.bool("is_baseline"), c.bool("is_pinned"), c.long("cue_count")!!.toInt(), c.long("created_at")!!) }
    fun cues(db: SQLiteDatabase, versionId: Long): List<SubtitleCue> = db.rows("SELECT * FROM subtitle_cue WHERE version_id=? ORDER BY cue_index,id", listOf(versionId)) { c ->
        SubtitleCue(c.long("cue_index")!!.toInt(), c.long("start_ms")!!, c.long("end_ms")!!, c.text("source_text")!!,
            c.text("translated_text"), c.text("speaker"), CueStatus.from(c.text("status")!!), "db:${c.long("id")}") }
    fun activeCues(db: SQLiteDatabase, trackId: Long): List<SubtitleCue> = tracks(db, trackId).firstOrNull { it.isActive }?.latestVersionId?.let { cues(db, it) }.orEmpty()
    fun activate(db: SQLiteDatabase, trackId: Long, subtitleTrackId: Long?) {
        if (subtitleTrackId != null && db.scalar("SELECT 1 FROM subtitle_track WHERE id=? AND track_id=?", subtitleTrackId, trackId) != 1L) throw SimoDataException("这份字幕不属于当前音轨。")
        db.update("subtitle_track", cv("is_active" to false), "track_id=?", arrayOf(trackId.toString()))
        if (subtitleTrackId != null) db.update("subtitle_track", cv("is_active" to true, "prefers_timed_sidecar" to false), "id=?", arrayOf(subtitleTrackId.toString()))
    }
    fun import(db: SQLiteDatabase, assignments: List<ScriptAssignment>, activate: Boolean): List<Long> {
        require(assignments.isNotEmpty()); require(assignments.map { it.trackId to it.label }.distinct().size == assignments.size) { "同一台本重复指定音轨。" }
        val activated = mutableSetOf<Long>()
        return assignments.map { assignment ->
            validateCues(assignment.cues)
            val existing = tracks(db, assignment.trackId)
            val same = existing.firstOrNull { s -> s.label == assignment.label && s.kind == assignment.kind &&
                versions(db, s.id).firstOrNull()?.let { baseline -> equivalent(cues(db, baseline.id), assignment.cues) } == true }
            val shouldActivate = existing.isEmpty() || (activate && assignment.trackId !in activated)
            val id = same?.id ?: db.insertOrThrow("subtitle_track", null, cv("track_id" to assignment.trackId, "kind" to assignment.kind,
                "language" to assignment.language, "label" to assignment.label, "is_active" to false, "prefers_timed_sidecar" to assignment.prefersTimedSidecar, "created_at" to now())).also { id ->
                insertVersion(db, id, assignment.cues, "导入台本", baseline = true)
            }
            if (shouldActivate) { activate(db, assignment.trackId, id); activated += assignment.trackId
                if (assignment.prefersTimedSidecar) db.update("subtitle_track", cv("prefers_timed_sidecar" to true), "id=?", arrayOf(id.toString())) }
            id
        }
    }
    /** A changed NAS subtitle may supersede only our own unedited automatic versions.
     * Selection, including a disabled track, is never changed when refreshing an existing source. */
    fun importNetworkSidecar(db: SQLiteDatabase, assignment: ScriptAssignment): Long? {
        require(assignment.kind == "sidecar")
        val prior = tracks(db, assignment.trackId).firstOrNull { it.kind == "sidecar" && it.label == assignment.label }
            ?: return importScanned(db, listOf(assignment)).single()
        val versions = versions(db, prior.id)
        if (versions.isEmpty()) return null
        if (equivalent(cues(db, versions.last().id), assignment.cues)) return prior.id
        if (versions.any { it.isPinned || it.note !in setOf("导入作品时自动配对", "NAS 字幕更新") }) return null
        validateCues(assignment.cues)
        insertVersion(db, prior.id, assignment.cues, "NAS 字幕更新", false)
        return prior.id
    }

    /** Rescans may discover new sources, but never choose over a user's selection or rewrite edited versions. */
    fun importScanned(db: SQLiteDatabase, assignments: List<ScriptAssignment>, uniqueLegacyLabels: Set<String> = emptySet()): List<Long> {
        require(assignments.map { it.trackId to it.label }.distinct().size == assignments.size)
        return assignments.map { assignment ->
            validateCues(assignment.cues)
            val existing = tracks(db, assignment.trackId)
            val basename = assignment.label.substringAfterLast('/')
            val legacyLabelIsUnique = basename in uniqueLegacyLabels
            val matchesLabel: (SubtitleTrack) -> Boolean = { source -> source.label == assignment.label ||
                (legacyLabelIsUnique && source.label == basename) }
            if (assignment.kind == "sidecar") {
                val prior = existing.firstOrNull { it.kind == "sidecar" && matchesLabel(it) }
                if (prior != null) return@map prior.id
            }
            val note = if (assignment.kind == "sidecar") "导入作品时自动配对" else when {
                assignment.cues.any { it.status == CueStatus.PROVISIONAL } -> "从作品 PDF 初步对齐 · 采用印刷起点，结束待校准"
                assignment.cues.any { it.status == CueStatus.OK && it.hasTiming } -> "从作品 PDF 导入 · 采用完整印刷时间"
                else -> "从作品 PDF 自动识别 · 尚未设置时间"
            }
            if (assignment.kind == "script") {
                val prior = existing.firstOrNull { it.kind == "script" && matchesLabel(it) &&
                    versions(db, it.id).firstOrNull()?.note in automaticPdfNotes }
                if (prior != null) {
                    val baseline = versions(db, prior.id).first()
                    if (prior.versionCount == 1 && !baseline.isPinned) {
                        if (!equivalent(cues(db, baseline.id), assignment.cues)) {
                            db.delete("subtitle_cue", "version_id=?", arrayOf(baseline.id.toString()))
                            insertCues(db, baseline.id, assignment.cues)
                        }
                        db.update("subtitle_version", cv("cue_count" to assignment.cues.size, "note" to note), "id=?", arrayOf(baseline.id.toString()))
                    }
                    return@map prior.id
                }
                val equivalentExisting = existing.firstOrNull { it.kind == assignment.kind && matchesLabel(it) &&
                    versions(db, it.id).firstOrNull()?.let { v -> equivalent(cues(db, v.id), assignment.cues) } == true }
                if (equivalentExisting != null) return@map equivalentExisting.id
            }
            val active = existing.firstOrNull { it.isActive }
            // Older Android sidecars incorrectly carried this flag. Only an untouched automatic PDF may yield to a timed sidecar.
            val shouldActivate = existing.isEmpty() || (assignment.kind == "sidecar" && active?.kind == "script" && active.prefersTimedSidecar && active.versionCount == 1)
            val id = db.insertOrThrow("subtitle_track", null, cv("track_id" to assignment.trackId, "kind" to assignment.kind,
                "language" to assignment.language, "label" to assignment.label, "is_active" to false,
                "prefers_timed_sidecar" to (assignment.kind == "script" && shouldActivate), "created_at" to now()))
            insertVersion(db, id, assignment.cues, note, baseline = true)
            if (shouldActivate) {
                activate(db, assignment.trackId, id)
                if (assignment.kind == "script") db.update("subtitle_track", cv("prefers_timed_sidecar" to true), "id=?", arrayOf(id.toString()))
            }
            id
        }
    }
    private val automaticPdfNotes = setOf("从作品 PDF 自动识别 · 尚未设置时间", "从作品 PDF 初步对齐 · 采用印刷起点，结束待校准", "从作品 PDF 导入 · 采用完整印刷时间")

    fun saveVersion(db: SQLiteDatabase, subtitleTrackId: Long, cues: List<SubtitleCue>, note: String, expectedLatestVersionId: Long?): Long {
        val prior = versions(db, subtitleTrackId).lastOrNull() ?: throw SimoDataException("字幕来源已不存在。")
        if (expectedLatestVersionId != null && prior.id != expectedLatestVersionId) throw SimoDataException("字幕已被其他编辑更新，请重新打开。")
        return insertVersion(db, subtitleTrackId, cues, note, false)
    }
    private fun insertVersion(db: SQLiteDatabase, subtitleTrackId: Long, cues: List<SubtitleCue>, note: String, baseline: Boolean): Long {
        validateCues(cues)
        val number = (db.scalar("SELECT MAX(version_no) FROM subtitle_version WHERE subtitle_track_id=?", subtitleTrackId) ?: 0L) + 1
        val id = db.insertOrThrow("subtitle_version", null, cv("subtitle_track_id" to subtitleTrackId, "version_no" to number, "note" to note,
            "is_baseline" to baseline, "is_pinned" to false, "cue_count" to cues.size, "created_at" to now()))
        insertCues(db, id, cues)
        return id
    }
    private fun insertCues(db: SQLiteDatabase, id: Long, cues: List<SubtitleCue>) {
        db.compileStatement("INSERT INTO subtitle_cue(version_id,cue_index,start_ms,end_ms,source_text,translated_text,speaker,status) VALUES(?,?,?,?,?,?,?,?)").use { statement ->
            cues.forEachIndexed { index, cue ->
                statement.clearBindings(); statement.bindLong(1, id); statement.bindLong(2, index.toLong()); statement.bindLong(3, cue.startMs); statement.bindLong(4, cue.endMs)
                statement.bindString(5, cue.text); cue.translatedText?.let { statement.bindString(6, it) } ?: statement.bindNull(6)
                cue.speaker?.let { statement.bindString(7, it) } ?: statement.bindNull(7); statement.bindString(8, cue.status.raw); statement.executeInsert()
            }
        }
    }
    fun restore(db: SQLiteDatabase, versionId: Long, trackId: Long): Long {
        val sourceId = db.scalar("SELECT s.id FROM subtitle_track s JOIN subtitle_version v ON v.subtitle_track_id=s.id WHERE v.id=? AND s.track_id=?", versionId, trackId)
            ?: throw SimoDataException("这份版本不属于当前音轨。")
        val number = db.scalar("SELECT version_no FROM subtitle_version WHERE id=?", versionId)!!
        val id = insertVersion(db, sourceId, cues(db, versionId), "从 v$number 恢复", false)
        activate(db, trackId, sourceId); return id
    }
    fun cleanupSummary(db: SQLiteDatabase, protected: Set<Long>): SubtitleCleanupSummary {
        val candidates = db.rows("""SELECT v.id,v.cue_count,
            (SELECT COALESCE(SUM(length(CAST(source_text AS BLOB))+length(CAST(COALESCE(translated_text,'') AS BLOB))+length(CAST(COALESCE(speaker,'') AS BLOB))),0)
             FROM subtitle_cue c WHERE c.version_id=v.id) AS byte_count
            FROM subtitle_version v WHERE v.is_baseline=0 AND v.is_pinned=0
              AND v.id NOT IN(SELECT id FROM subtitle_version x WHERE x.subtitle_track_id=v.subtitle_track_id ORDER BY version_no DESC,id DESC LIMIT 1)
            ORDER BY v.id""") { Triple(it.long("id")!!, it.long("cue_count")!!, it.long("byte_count")!!) }.filter { it.first !in protected }
        return SubtitleCleanupSummary(candidates.map { it.first }, candidates.sumOf { it.second }, candidates.sumOf { it.third })
    }
    fun cleanup(db: SQLiteDatabase, preview: SubtitleCleanupSummary, protected: Set<Long>): SubtitleCleanupSummary {
        val actual = cleanupSummary(db, protected)
        if (actual != preview) throw SimoDataException("可清理版本已变化，请重新确认。")
        actual.versionIds.forEach { db.delete("subtitle_version", "id=?", arrayOf(it.toString())) }; return actual
    }
    fun deleteVersion(db: SQLiteDatabase, versionId: Long, protected: Set<Long>) {
        if (versionId !in cleanupSummary(db, protected).versionIds) throw SimoDataException("原始、当前、固定或编辑中引用的版本不能删除。")
        requireUpdated(db.delete("subtitle_version", "id=?", arrayOf(versionId.toString())))
    }
    private fun validateCues(cues: List<SubtitleCue>) {
        require(cues.isNotEmpty() && cues.size <= 100_000) { "字幕内容为空或过大。" }
        require(cues.all { it.startMs >= 0 && it.endMs >= 0 && (it.status in setOf(CueStatus.UNTIMED, CueStatus.UNALIGNED) || it.endMs > it.startMs) }) { "字幕时间无效。" }
    }
    private fun equivalent(a: List<SubtitleCue>, b: List<SubtitleCue>) = a.size == b.size && a.zip(b).all { (x, y) ->
        x.startMs == y.startMs && x.endMs == y.endMs && x.text == y.text && x.translatedText == y.translatedText && x.speaker == y.speaker && x.status == y.status }
}
