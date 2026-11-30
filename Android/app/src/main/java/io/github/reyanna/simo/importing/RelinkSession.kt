package io.github.reyanna.simo.importing

import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.core.MediaClassification

data class RelinkEntry(val ref: MediaRef, val title: String, val relativePath: String, val fileType: String,
    val attachmentKind: String? = null) {
    fun accepts(file: ImportCandidate): Boolean = if (ref is MediaRef.Track || attachmentKind == "other") file.type.equals(fileType, true)
        else (file.type.lowercase() in MediaClassification.attachmentTypes || file.type.lowercase() in MediaClassification.videoTypes) && attachmentKind(file.type) == attachmentKind
    companion object {
        fun attachmentKind(type: String): String = MediaClassification.attachmentKind(type)
        fun externalMedia(tracks: List<TrackRecord>, attachments: List<AttachmentRecord>): List<RelinkEntry> =
            tracks.filter { it.assetRelativePath == null }.map { RelinkEntry(it.mediaRef, it.displayTitle, it.relativePath ?: it.fileName, it.fileType) } +
            attachments.filter { it.assetRelativePath == null }.map { RelinkEntry(it.mediaRef, it.fileName, it.relativePath, it.fileName.substringAfterLast('.'), it.kind) }
    }
}

/** Owned by the persistent relink host, never by a file-choice subpage. A new
 * explicit folder result has a new revision; reappearance cannot re-preselect.
 */
data class RelinkSession(val loadingRevision: String? = null, val loadedRevision: String? = null,
    val preview: ImportPreview? = null, val selections: Map<MediaRef, String> = emptyMap()) {
    val loading get() = loadingRevision != null
    fun begin(revision: String): RelinkSession = if (revision == loadingRevision || revision == loadedRevision) this
        else copy(loadingRevision = revision, preview = null, selections = emptyMap())
    fun accepts(revision: String) = loadingRevision == revision
    fun complete(revision: String, loaded: ImportPreview, entries: List<RelinkEntry>): RelinkSession {
        if (!accepts(revision)) return this
        val used = mutableSetOf<String>(); val chosen = linkedMapOf<MediaRef, String>()
        entries.forEach { entry ->
            val compatible = loaded.candidates.filter(entry::accepts)
            val samePath = compatible.singleOrNull { it.relativePath == entry.relativePath }
            val sameName = compatible.filter { it.name == entry.relativePath.substringAfterLast('/') }.singleOrNull()
            (samePath ?: sameName)?.takeIf { used.add(it.relativePath) }?.let { chosen[entry.ref] = it.relativePath }
        }
        return copy(loadingRevision = null, loadedRevision = revision, preview = loaded, selections = chosen)
    }
    fun fail(revision: String): RelinkSession = if (accepts(revision)) copy(loadingRevision = null) else this
    fun choose(entry: RelinkEntry, path: String?): RelinkSession {
        check(!loading && preview != null)
        if (path == null) return copy(selections = selections - entry.ref)
        require(preview.candidates.singleOrNull { it.relativePath == path }?.let(entry::accepts) == true)
        require(selections.none { (ref, selected) -> ref != entry.ref && selected == path }) { "同一个文件不能重复配对。" }
        return copy(selections = selections + (entry.ref to path))
    }
    fun ready(entries: List<RelinkEntry>) = !loading && preview != null && entries.isNotEmpty() && selections.keys == entries.map { it.ref }.toSet() &&
        selections.values.distinct().size == entries.size && entries.all { entry -> preview.candidates.singleOrNull { it.relativePath == selections[entry.ref] }?.let(entry::accepts) == true }
}
