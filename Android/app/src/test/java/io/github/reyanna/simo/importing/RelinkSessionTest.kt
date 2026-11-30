package io.github.reyanna.simo.importing

import io.github.reyanna.simo.data.*
import org.junit.Assert.*
import org.junit.Test

class RelinkSessionTest {
    private val entry = RelinkEntry(MediaRef.Track(11), "01", "SEなし/01.wav", "wav")
    private val second = RelinkEntry(MediaRef.Track(12), "02", "SEなし/02.wav", "wav")
    private val entries = listOf(entry, second)
    private fun preview(vararg paths: String) = ImportPreview("fixture", "作品", LibraryKind.COLLECTION,
        paths.map { ImportCandidate(it.substringAfterLast('/'), it, "content://fixture/$it", 1000, it.substringAfterLast('.')) }, externalTree = "content://fixture/tree")
    private val directory = preview("SEなし/01.wav", "通常版/01.wav", "SEなし/02.wav", "通常版/02.wav")
    @Test fun returningFromFileChoiceDoesNotReapplyOldPaths() {
        val loaded = RelinkSession().begin("folder-1").complete("folder-1", directory, entries)
        assertEquals("SEなし/01.wav", loaded.selections[entry.ref])
        val selected = loaded.choose(entry, "通常版/01.wav")
        assertEquals(selected, selected.begin("folder-1"))
        assertEquals(selected, selected.complete("folder-1", directory, entries))
        assertEquals("通常版/01.wav", selected.selections[entry.ref])
        assertTrue(selected.choose(second, "通常版/02.wav").ready(entries))
    }
    @Test fun temporarilyNoSelectionStaysEmptyAfterReturning() {
        val state = RelinkSession().begin("one").complete("one", directory, entries).choose(entry, null)
        assertFalse(state.ready(entries)); assertFalse(state.begin("one").selections.containsKey(entry.ref))
    }
    @Test fun newFolderResetsChoicesAndOldCompletionCannotFinishIt() {
        val state = RelinkSession().begin("one").complete("one", directory, entries).choose(entry, "通常版/01.wav").begin("two")
        assertTrue(state.loading); assertTrue(state.selections.isEmpty())
        assertEquals(state, state.complete("one", directory, entries)); assertEquals(state, state.fail("one"))
        assertEquals("SEなし/01.wav", state.complete("two", directory, entries).selections[entry.ref])
    }
    @Test fun failedFolderCanRetryAndDuplicateMappingsAreRejected() {
        val failed = RelinkSession().begin("one").fail("one")
        assertFalse(failed.loading); assertTrue(failed.begin("one").loading)
        val ready = failed.begin("one").complete("one", directory, entries)
        assertThrows(IllegalArgumentException::class.java) { ready.choose(second, "SEなし/01.wav") }
        assertEquals(ready, ready.begin("one"))
    }
    @Test fun ownedCopiesDoNotRequireExternalRelinking() {
        val tracks = listOf(TrackRecord(id = 1, fileName = "01.wav", filePath = "content://external/1", fileType = "wav"),
            TrackRecord(id = 2, fileName = "own.wav", filePath = "/private/own.wav", fileType = "wav", assetRelativePath = "Audio/own.wav"))
        val attachments = listOf(AttachmentRecord(id = 3, relativePath = "cover.png", kind = "image"),
            AttachmentRecord(id = 4, relativePath = "own.png", kind = "image", assetRelativePath = "Images/own.png"))
        assertEquals(listOf(MediaRef.Track(1), MediaRef.Attachment(3)), RelinkEntry.externalMedia(tracks, attachments).map { it.ref })
    }
    @Test fun preselectionRequiresExactPathOrUniqueNameAndCompatibleType() {
        val unknown = entry.copy(relativePath = "lost/01.wav")
        val ambiguous = RelinkSession().begin("one").complete("one", directory, listOf(unknown))
        assertTrue(ambiguous.selections.isEmpty())
        val single = RelinkSession().begin("one").complete("one", preview("new/01.wav", "other/01.mp3"), listOf(unknown))
        assertEquals("new/01.wav", single.selections[unknown.ref])
        assertThrows(IllegalArgumentException::class.java) { single.choose(unknown, "other/01.mp3") }
    }
    @Test fun importedDocumentKindsRemainSelectableDuringFolderRelinking() {
        for (extension in io.github.reyanna.simo.core.MediaClassification.documentTypes) {
            val document = RelinkEntry(MediaRef.Attachment(22), "正文.$extension", "lost/正文.$extension", extension, "document")
            val loaded = RelinkSession().begin(extension).complete(extension, preview("new/正文.$extension"), listOf(document))
            assertTrue(extension, loaded.ready(listOf(document)))
            assertEquals("document", RelinkEntry.attachmentKind(extension.uppercase()))
            assertFalse(extension, document.accepts(ImportCandidate("cover.png", "cover.png", "content://cover", 1, "png")))
        }
    }

}
