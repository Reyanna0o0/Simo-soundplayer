package io.github.reyanna.simo.data

import android.database.sqlite.SQLiteDatabase

/** A receipt is committed in the same transaction as the imported works. */
data class ArchiveImportReceipt(val sha256: List<String>, val libraryKind: LibraryKind,
    val independentCopy: Boolean = false, val copyTitleTemplate: String = "{#0} · 副本 {#1}")
data class DirectLinkImport(val site: String, val url: String, val metadataJson: String)

internal fun SQLiteDatabase.hasImportedArchive(digest: String, library: LibraryKind): Boolean {
    val keys = listOf("importedZIP.${library.raw}.$digest", "importedZIPCopies.${library.raw}.$digest")
    return keys.flatMap { SimoRepository.settingDb(this, it).orEmpty().split(',').mapNotNull(String::toLongOrNull) }.distinct().any { source ->
        rows("SELECT id FROM work WHERE source_id=? AND library_kind=? LIMIT 1", listOf(source, library.raw)) { it.long("id")!! }.isNotEmpty()
    }
}
suspend fun SimoRepository.hasImportedArchive(digest: String, library: LibraryKind): Boolean = readDomain { it.hasImportedArchive(digest, library) }
suspend fun SimoRepository.workForDirectLink(site: String, url: String, libraryKind: LibraryKind): WorkRecord? {
    val id = readDomain { db -> db.rows("SELECT w.id FROM work_direct_link l JOIN work w ON w.id=l.work_id WHERE l.site=? AND l.source_url=? AND w.library_kind=? LIMIT 1",
        listOf(site, url, libraryKind.raw)) { it.long("id")!! }.firstOrNull() }
    return id?.let { work(it) }
}
