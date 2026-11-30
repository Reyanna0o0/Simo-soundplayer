package io.github.reyanna.simo.data

import org.json.JSONArray
import org.json.JSONObject

internal object JsonCodec {
    fun strings(json: String?): List<String> = if (json.isNullOrBlank()) emptyList() else JSONArray(json).let { a -> List(a.length()) { a.getString(it) } }
    fun stringMap(json: String?): Map<String, String> = if (json.isNullOrBlank()) emptyMap() else JSONObject(json).let { o -> o.keys().asSequence().associateWith { o.getString(it) } }
    fun categories(json: String?): List<WorkCategory> = if (json.isNullOrBlank()) emptyList() else JSONArray(json).let { a -> List(a.length()) {
        val o = a.getJSONObject(it); WorkCategory(o.getString("key"), o.getString("title"), o.optInt("sortOrder", it), o.optBoolean("isBuiltin"))
    } }
    fun categories(values: List<WorkCategory>) = JSONArray().apply { values.forEach { put(JSONObject().put("key", it.key).put("title", it.title).put("sortOrder", it.sortOrder).put("isBuiltin", it.isBuiltin)) } }.toString()
    fun cue(c: SubtitleCue) = JSONObject().put("identity", c.identity).put("index", c.index).put("startMs", c.startMs)
        .put("endMs", c.endMs).put("text", c.text).put("translatedText", c.translatedText ?: JSONObject.NULL)
        .put("speaker", c.speaker ?: JSONObject.NULL).put("status", c.status.raw)
    fun cue(o: JSONObject) = SubtitleCue(o.getInt("index"), o.getLong("startMs"), o.getLong("endMs"), o.getString("text"),
        o.nullableString("translatedText"), o.nullableString("speaker"), CueStatus.from(o.getString("status")), o.getString("identity"))
    fun clip(snapshot: ClipSubtitleSnapshot) = JSONObject().put("durationMs", snapshot.durationMs).put("sourceStartMs", snapshot.sourceStartMs)
        .put("language", snapshot.language ?: JSONObject.NULL).put("cues", JSONArray().apply { snapshot.cues.forEach { put(cue(it)) } }).toString()
    fun clip(json: String): ClipSubtitleSnapshot = JSONObject(json).let { o -> val a = o.getJSONArray("cues")
        ClipSubtitleSnapshot(List(a.length()) { cue(a.getJSONObject(it)) }, o.optLong("sourceStartMs"), o.getLong("durationMs"), o.nullableString("language")) }
    private fun framing(f: CallFraming) = JSONObject().put("zoom", f.zoom).put("offsetX", f.offsetX).put("offsetY", f.offsetY)
        .put("fillMode", f.fillMode).put("contentMode", f.contentMode ?: JSONObject.NULL).put("spatialEffectEnabled", f.spatialEffectEnabled ?: JSONObject.NULL)
    private fun framing(o: JSONObject) = CallFraming(o.optDouble("zoom", 1.0), o.optDouble("offsetX"), o.optDouble("offsetY"), o.optString("fillMode", "black"),
        o.nullableString("contentMode"), if (o.isNull("spatialEffectEnabled") || !o.has("spatialEffectEnabled")) null else o.getBoolean("spatialEffectEnabled"))
    fun profile(p: CallProfile) = JSONObject().put("roleName", p.roleName).put("avatarMode", p.avatarMode).put("avatarAssetPath", p.avatarAssetPath ?: JSONObject.NULL)
        .put("avatarFraming", framing(p.avatarFraming)).put("backgroundMode", p.backgroundMode).put("backgroundAssetPath", p.backgroundAssetPath ?: JSONObject.NULL)
        .put("backgroundKind", p.backgroundKind).put("backgroundFraming", framing(p.backgroundFraming)).put("prefersWorkVideo", p.prefersWorkVideo).toString()
    fun profile(json: String): CallProfile = JSONObject(json).let { o -> CallProfile(o.optString("roleName"), o.optString("avatarMode", "inherit"), o.nullableString("avatarAssetPath"),
        framing(o.optJSONObject("avatarFraming") ?: JSONObject()), o.optString("backgroundMode", "inherit"), o.nullableString("backgroundAssetPath"), o.optString("backgroundKind", "image"),
        framing(o.optJSONObject("backgroundFraming") ?: JSONObject()), o.optBoolean("prefersWorkVideo", true)) }
    fun network(s: NetworkSource): JSONObject = JSONObject().put("librarySourceID", s.librarySourceId).put("name", s.name)
        .put("connection", JSONObject().put("id", s.id).put("kind", if (s.kind == SourceKind.WEBDAV) "webDAV" else s.kind.raw).put("endpoint", s.endpoint)
            .put("credentialReference", s.credentialReference?.let { JSONObject().put("id", it) } ?: JSONObject.NULL).put("allowsInsecureHTTP", s.allowsInsecureHttp))
        .put("directHTTPPath", s.directHttpPath ?: JSONObject.NULL).put("enabled", s.enabled).put("requiresSMBEncryption", s.requiresSmbEncryption).put("revision", s.revision)
    fun network(o: JSONObject): NetworkSource { val c = o.getJSONObject("connection")
        return NetworkSource(c.getString("id"), o.getLong("librarySourceID"), o.getString("name"), SourceKind.from(c.getString("kind").lowercase()),
            c.getString("endpoint"), c.optJSONObject("credentialReference")?.nullableString("id"), c.optBoolean("allowsInsecureHTTP"), o.nullableString("directHTTPPath"),
            o.optBoolean("enabled", true), o.optBoolean("requiresSMBEncryption"), o.getString("revision")) }
    fun networks(json: String?): List<NetworkSource> = if (json == null) emptyList() else JSONArray(json).let { a -> List(a.length()) { network(a.getJSONObject(it)) } }
    fun networks(s: List<NetworkSource>) = JSONArray().apply { s.forEach { put(network(it)) } }.toString()
    fun resource(r: NetworkTrackResource): String = JSONObject().put("sourceID", r.sourceId).put("path", r.relativePath).put("byteCount", r.byteCount ?: JSONObject.NULL)
        .put("expectedRevision", r.expectedRevision?.let { JSONObject().put("size", it.size ?: JSONObject.NULL).put("etag", it.etag ?: JSONObject.NULL)
            .put("modifiedAtMs", it.modifiedAtMs ?: JSONObject.NULL).put("contentHash", it.contentHash ?: JSONObject.NULL) } ?: JSONObject.NULL).toString()
    fun resource(json: String): NetworkTrackResource = JSONObject(json).let { o -> NetworkTrackResource(o.getString("sourceID"), o.getString("path"),
        o.optJSONObject("expectedRevision")?.let { ResourceRevision(it.nullableLong("size"), it.nullableString("etag"), it.nullableLong("modifiedAtMs"), it.nullableString("contentHash")) }, o.nullableLong("byteCount")) }
}
internal fun JSONObject.nullableString(key: String): String? = if (!has(key) || isNull(key)) null else getString(key)
internal fun JSONObject.nullableLong(key: String): Long? = if (!has(key) || isNull(key)) null else getLong(key)
