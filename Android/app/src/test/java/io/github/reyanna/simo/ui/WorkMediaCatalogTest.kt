package io.github.reyanna.simo.ui

import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.screens.WorkMediaCatalog
import org.junit.Assert.*
import org.junit.Test

class WorkMediaCatalogTest {
    private val work = WorkRecord(id = 1, title = "one", sourceId = 1, coverAssetPath = "Covers/one.jpg")
    private val snapshot = LibrarySnapshot(works = listOf(work), attachments = listOf(
        AttachmentRecord(id = 10, workId = 1, relativePath = "cover.jpg", kind = "image", assetRelativePath = "Covers/one.jpg"),
        AttachmentRecord(id = 11, workId = 1, relativePath = "image.jpg", kind = "image"),
        AttachmentRecord(id = 12, workId = 1, relativePath = "movie.mp4", kind = "video"),
        AttachmentRecord(id = 13, workId = 1, relativePath = "script.pdf", kind = "pdf"),
        AttachmentRecord(id = 14, workId = 2, relativePath = "other.jpg", kind = "image")),
        tracks = listOf(TrackRecord(id = 20, workId = 1, fileName = "registered.mp4", filePath = "content://provider/video", fileType = "mp4", isVideo = true),
            TrackRecord(id = 21, workId = 1, fileName = "audio.m4a", filePath = "simo-network://track/21", fileType = "m4a")))
    @Test fun imageTargetsExcludeVideosDocumentsAndOtherWorks() {
        val items = WorkMediaCatalog.candidates(work, snapshot, false)
        assertEquals(listOf("cover", "attachment:11"), items.map { it.id })
        assertTrue(items.none { it.video })
    }
    @Test fun backgroundsIncludeBothRegisteredAndroidVideoRepresentations() {
        assertEquals(listOf("cover", "attachment:11", "attachment:12", "track:20"), WorkMediaCatalog.candidates(work, snapshot, true).map { it.id })
    }
    @Test fun unregisteredFilesAreNeverInvented() {
        assertTrue(WorkMediaCatalog.candidates(work.copy(coverAssetPath = null), LibrarySnapshot(), true).isEmpty())
    }
}
