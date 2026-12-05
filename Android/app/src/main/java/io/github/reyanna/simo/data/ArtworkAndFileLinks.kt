package io.github.reyanna.simo.data

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject

data class SubtitleCoverCrop(val zoom: Float = 1f, val panX: Float = 0f, val panY: Float = 0f, val turns: Int = 0) {
    fun validate() { require(zoom.isFinite() && zoom in 1f..5f && panX.isFinite() && panX in -1f..1f && panY.isFinite() && panY in -1f..1f && turns in 0..3) }
}
data class SubtitleCoverProfile(val mode: String = "inherit", val assetPath: String? = null,
    val inheritedCrop: SubtitleCoverCrop? = null, val customCrop: SubtitleCoverCrop? = null)

internal object SubtitleCoverData {
    private fun crop(value: JSONObject?): SubtitleCoverCrop? = value?.let {
        SubtitleCoverCrop(it.getDouble("zoom").toFloat(), it.getDouble("panX").toFloat(), it.getDouble("panY").toFloat(), it.optInt("turns")).also(SubtitleCoverCrop::validate)
    }
    private fun json(crop: SubtitleCoverCrop?): Any = crop?.let {
        JSONObject().put("zoom", it.zoom).put("panX", it.panX).put("panY", it.panY).put("turns", it.turns)
    } ?: JSONObject.NULL
    fun get(db: SQLiteDatabase, workId: Long): SubtitleCoverProfile {
        val raw = db.rows("SELECT profile_json FROM subtitle_cover WHERE work_id=?", listOf(workId)) { it.text("profile_json")!! }.singleOrNull()
            ?: return SubtitleCoverProfile()
        val o = JSONObject(raw)
        return SubtitleCoverProfile(o.getString("mode"), o.optString("assetPath").takeUnless { it.isBlank() || it == "null" }, crop(o.optJSONObject("inheritedCrop")), crop(o.optJSONObject("customCrop"))).also(::validate)
    }
    fun validate(profile: SubtitleCoverProfile) {
        require(profile.mode in setOf("inherit", "custom"))
        profile.assetPath?.let(SimoRepository::validateAssetPath)
        require(profile.mode != "custom" || profile.assetPath != null) { "请选择全屏字幕封面。" }
        profile.inheritedCrop?.validate(); profile.customCrop?.validate()
    }
    fun save(db: SQLiteDatabase, workId: Long, profile: SubtitleCoverProfile) {
        validate(profile)
        val json = JSONObject().put("mode", profile.mode).put("assetPath", profile.assetPath ?: JSONObject.NULL)
            .put("inheritedCrop", json(profile.inheritedCrop)).put("customCrop", json(profile.customCrop)).toString()
        db.execSQL("INSERT INTO subtitle_cover(work_id,profile_json) VALUES (?,?) ON CONFLICT(work_id) DO UPDATE SET profile_json=excluded.profile_json", arrayOf(workId,json))
    }
}

data class IndividualFileLinkSnapshot(val workId: Long, val sourceId: Long, val folder: String,
    val track: TrackRecord?, val attachment: AttachmentRecord?, val previousUri: String?) {
    val ref: MediaRef get() = track?.mediaRef ?: requireNotNull(attachment).mediaRef
    val name: String get() = track?.displayTitle ?: requireNotNull(attachment).fileName
    fun accepts(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return if (track != null) ext == track.fileType.lowercase()
        else if (attachment?.kind == "other") ext == attachment.relativePath.substringAfterLast('.', "").lowercase()
        else io.github.reyanna.simo.core.MediaClassification.attachmentKind(ext) == attachment?.kind
    }
}

internal object IndividualFileLinkData {
    fun kind(ref: MediaRef): String = when(ref) { is MediaRef.Track -> "track"; is MediaRef.Attachment -> "attachment"; else -> error("请选择音轨或附件。") }
    fun uri(db: SQLiteDatabase, ref: MediaRef): String? = db.rows("SELECT file_path FROM media_file_link WHERE kind=? AND media_id=?", listOf(kind(ref),ref.id)) { it.text("file_path")!! }.singleOrNull()
    fun remove(db: SQLiteDatabase, ref: MediaRef) { db.delete("media_file_link","kind=? AND media_id=?",arrayOf(kind(ref),ref.id.toString())) }
    fun save(db: SQLiteDatabase, expected: IndividualFileLinkSnapshot, uri: String, fileName: String) {
        require(uri.startsWith("content://") && expected.accepts(fileName)) { "请选择与原音轨或附件类型相同的文件。" }
        val used = db.rows("SELECT kind,media_id FROM media_file_link WHERE file_path=?",listOf(uri)) { it.text("kind")!! to it.long("media_id")!! }
        require(used.all { it == kind(expected.ref) to expected.ref.id }) { "这个文件已关联到另一条音轨或附件，请检查选择。" }
        // Same table as iOS, with the SAF URI as the platform-specific grant reference.
        db.execSQL("INSERT INTO media_file_link(kind,media_id,work_id,file_path,bookmark) VALUES (?,?,?,?,?) ON CONFLICT(kind,media_id) DO UPDATE SET file_path=excluded.file_path,bookmark=excluded.bookmark",
            arrayOf(kind(expected.ref),expected.ref.id,expected.workId,uri,uri.toByteArray(Charsets.UTF_8)))
    }
}
