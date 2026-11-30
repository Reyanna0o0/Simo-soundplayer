package io.github.reyanna.simo.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class WorkDetailMutationAndroidTest {
    private suspend fun repository(): SimoRepository {
        val context = ApplicationProvider.getApplicationContext<Application>()
        context.deleteDatabase("hibiki.db")
        return SimoRepository(context).also { it.awaitReady() }
    }
    @Test fun crossGroupReorderIsAtomicAndPreservesIdentitiesAndOriginalCategories() = runBlocking<Unit> {
        repository().use { repo ->
            val source = repo.saveSource(LibrarySource(name = "文件夹"))
            val id = repo.importWork(WorkRecord(title = "作品", sourceId = source), listOf(
                TrackRecord(fileName = "a.wav", filePath = "/a.wav", fileType = "wav", category = "main"),
                TrackRecord(fileName = "b.wav", filePath = "/b.wav", fileType = "wav", category = "bonus")),
                listOf(AttachmentRecord(relativePath = "notes.md", kind = "document")))
            val tracks = repo.tracks(id); val attachment = repo.attachments(id).single()
            val expected = tracks.map { WorkMediaOrder(it.mediaRef, it.effectiveCategoryKey, it.sortOrder) } + WorkMediaOrder(attachment.mediaRef, attachment.categoryKey, attachment.sortOrder)
            val sourceId = repo.importScripts(listOf(ScriptAssignment(tracks[0].id, "台本", listOf(SubtitleCue(startMs = 0, endMs = 1000, text = "句"))))).single()
            val version = repo.subtitleVersions(sourceId).single()
            val categories = listOf("bonus", "main", "talk", "attachments")
            val ordered = listOf(WorkMediaOrder(tracks[1].mediaRef, "bonus", 0), WorkMediaOrder(attachment.mediaRef, "bonus", 1), WorkMediaOrder(tracks[0].mediaRef, "main", 2))
            repo.reorderWorkMedia(id, emptyList(), expected, categories, ordered)
            assertEquals(categories, repo.work(id)!!.categoryOrder)
            assertEquals(null, repo.track(tracks[0].id)!!.categoryOverride)
            assertEquals(null, repo.track(tracks[1].id)!!.categoryOverride)
            assertEquals("bonus", repo.attachments(id).single().categoryKey)
            assertEquals(listOf(version), repo.subtitleVersions(sourceId))
            val saved = repo.snapshot()
            assertNotNull(runCatching { repo.reorderWorkMedia(id, emptyList(), expected, categories.reversed(), ordered) }.exceptionOrNull())
            assertEquals(saved.tracks, repo.snapshot().tracks); assertEquals(saved.attachments, repo.snapshot().attachments)
            assertEquals(saved.works, repo.snapshot().works)
        }
    }
    @Test fun movedTrackKeepsScannerCategoryAndMalformedOrderChangesNothing() = runBlocking<Unit> {
        repository().use { repo ->
            val source = repo.saveSource(LibrarySource(name = "文件夹"))
            val id = repo.importWork(WorkRecord(title = "作品", sourceId = source), listOf(TrackRecord(fileName = "a.wav", filePath = "/a.wav", fileType = "wav")))
            val track = repo.tracks(id).single(); val expected = listOf(WorkMediaOrder(track.mediaRef, "main", 0))
            val moved = listOf(WorkMediaOrder(track.mediaRef, "bonus", 0))
            assertNotNull(runCatching { repo.reorderWorkMedia(id, emptyList(), expected, listOf("bonus"), moved + moved) }.exceptionOrNull())
            assertEquals(track, repo.track(track.id))
            repo.reorderWorkMedia(id, emptyList(), expected, listOf("bonus", "main"), moved)
            assertEquals("main", repo.track(track.id)!!.category); assertEquals("bonus", repo.track(track.id)!!.categoryOverride)
        }
    }
    @Test fun audioReplacementRetainsUserRecordsAndArchivesPriorRowsWithoutReimportingOldSource() = runBlocking<Unit> {
        repository().use { repo ->
            val source = LibrarySource(name = "文件夹", rootPath = "content://fixture/old", grouping = "wholeFolder")
            val scan = SourceScanWork(WorkRecord(title = "作品", sourceId = 0, libraryKind = LibraryKind.PERSONAL),
                listOf(TrackRecord(fileName = "old.wav", filePath = "content://fixture/old/old.wav", relativePath = "old.wav", fileType = "wav", durationMs = 9000)))
            val id = repo.commitSourceScan(source, listOf(scan)).single()
            val old = repo.tracks(id).single()
            val subtitle = repo.importScripts(listOf(ScriptAssignment(old.id, "台本", listOf(SubtitleCue(startMs = 0, endMs = 1000, text = "句"))))).single()
            val version = repo.subtitleVersions(subtitle).single()
            val playlist = repo.savePlaylistGroup("播放列表", false); val entry = repo.addWholeMedia(playlist, old.mediaRef)
            repo.setFavoriteMembership(id, setOf(1L)); repo.savePlaybackPosition(old.mediaRef, 7890)
            val expected = repo.ownedAudioRelinkSnapshot(id, old.id)
            repo.saveTrack(old.copy(title = "后来改的标题", categoryOverride = "bonus", sortOrder = 12))
            repo.saveWork(repo.work(id)!!.copy(title = "后来改的作品名", rating = 5))
            val asset = "Audio/${UUID.randomUUID()}.flac"
            val file = repo.ownedAsset(asset).apply { parentFile!!.mkdirs(); writeText("fixture") }
            try {
                val operation = UUID.randomUUID().toString()
                val updated = repo.replaceOwnedAudio(expected, TrackRecord(workId = id, fileName = "new.flac", filePath = file.absolutePath,
                    fileType = "flac", durationMs = 8000, fileSize = file.length(), fileMtimeMs = file.lastModified(), assetRelativePath = asset), operation)
                assertEquals(old.id, updated.id); assertEquals("后来改的标题", updated.title); assertEquals("bonus", updated.categoryOverride); assertEquals(12, updated.sortOrder)
                assertEquals("后来改的作品名", repo.work(id)!!.title); assertEquals(5, repo.work(id)!!.rating)
                assertEquals(setOf(1L), repo.snapshot().favoriteMembership[id]); assertEquals(7890L, repo.playbackPosition(old.mediaRef))
                assertEquals(listOf(version), repo.subtitleVersions(subtitle)); assertEquals(old.id, repo.playlistEntries().single { it.id == entry }.trackId)
                val history = JSONArray(repo.snapshot().settings.getValue("audioRelink.history")).getJSONObject(0)
                assertEquals(operation, history.getString("operationId")); assertEquals(old.filePath, history.getJSONObject("track").getString("file_path"))
                assertEquals("后来改的作品名", history.getJSONObject("work").getString("title_override")); assertTrue(history.has("source"))
                repo.commitSourceScan(source, listOf(scan))
                assertEquals(listOf(updated), repo.tracks(id))
                assertTrue(file.isFile)
            } finally { file.delete() }
        }
    }
    @Test fun allDocumentKindsRelinkThroughDatabaseAndResolveTheNewUri() = runBlocking<Unit> {
        repository().use { repo ->
            val source = repo.saveSource(LibrarySource(name = "目录", rootPath = "content://old"))
            val files = io.github.reyanna.simo.core.MediaClassification.documentTypes.toList()
            val id = repo.importWork(WorkRecord(title = "附件", sourceId = source), emptyList(), files.map { AttachmentRecord(relativePath = "old.$it", kind = "document") })
            val attachments = repo.attachments(id)
            repo.relinkExternalWork(id, "新目录", "content://new", emptyMap(), attachments.associate { it.id to RelinkLocation("new.${it.fileName.substringAfterLast('.')}", "content://new/${it.id}", it.fileName.substringAfterLast('.')) })
            attachments.forEach { assertEquals("content://new/${it.id}", repo.attachmentUri(it.id)) }
        }
    }
    @Test fun removingOnlyCustomGroupRestoresAutomaticCategoriesWithoutDeletingMedia() = runBlocking<Unit> {
        repository().use { repo ->
            val source = repo.saveSource(LibrarySource(name = "目录"))
            val id = repo.importWork(WorkRecord(title = "作品", sourceId = source, customCategories = listOf(WorkCategory("mine", "自定义")), categoryOrder = listOf("mine", "main", "attachments"), categoryTitleOverrides = mapOf("mine" to "自定名", "main" to "正文")),
                listOf(TrackRecord(fileName = "a.wav", filePath = "/a.wav", fileType = "wav", category = "bonus", categoryOverride = "mine")),
                listOf(AttachmentRecord(relativePath = "a.txt", kind = "text", categoryKey = "mine")))
            val track = repo.tracks(id).single(); val attachment = repo.attachments(id).single()
            assertNotNull(runCatching { repo.removeWorkCategory(id, "main") }.exceptionOrNull())
            assertEquals("mine", repo.track(track.id)!!.categoryOverride)
            repo.removeWorkCategory(id, "mine")
            assertEquals("bonus", repo.track(track.id)!!.effectiveCategoryKey); assertEquals(attachment.id, repo.attachments(id).single().id)
            assertEquals("attachments", repo.attachments(id).single().categoryKey); assertTrue(repo.work(id)!!.customCategories.isEmpty())
            assertEquals(listOf("main", "attachments"), repo.work(id)!!.categoryOrder); assertEquals(mapOf("main" to "正文"), repo.work(id)!!.categoryTitleOverrides)
        }
    }

    @Test fun categoryAndMetadataEditsDoNotRollBackUnrelatedNewerFlagsOrGroups() = runBlocking<Unit> {
        repository().use { repo ->
            val source = repo.saveSource(LibrarySource(name = "目录"))
            val id = repo.saveWork(WorkRecord(title = "作品", sourceId = source))
            val stale = repo.work(id)!!
            repo.setListened(id, true); repo.setFavoriteMembership(id, setOf(1L))
            val group = repo.createWorkCategory(id, "第一组")
            repo.renameWorkCategory(id, group.key, "新名字")
            repo.reorderWorkCategories(id, emptyList(), listOf(group.key, "main", "bonus", "voiceMessage", "talk", "soundEffect", "other", "attachments"))
            repo.saveWorkWithCallProfile(stale.copy(title = "编辑后的名字"), CallProfile(roleName = "角色"))
            val result = repo.work(id)!!
            assertTrue(result.favorite); assertTrue(result.listened); assertEquals(setOf(1L), repo.snapshot().favoriteMembership[id])
            assertEquals("编辑后的名字", result.title); assertEquals(listOf(group), result.customCategories)
            assertEquals(group.key, result.categoryOrder.first()); assertEquals("新名字", result.categoryTitleOverrides[group.key])
        }
    }

}
