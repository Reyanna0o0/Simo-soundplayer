package io.github.reyanna.simo.importing

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.github.reyanna.simo.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class SourceRescanAndroidTest {
    private val source = LibrarySource(name = "原目录", rootPath = "content://fixture/tree/original", grouping = "wholeFolder")
    private fun track(path: String) = TrackRecord(fileName = path.substringAfterLast('/'), filePath = "content://fixture/original/$path",
        relativePath = path, fileType = "wav", title = path.substringAfterLast('/').substringBeforeLast('.'), fileSize = 48_000,
        durationMs = 12_000, category = MediaImportRules.category(path))
    private fun scan(vararg paths: String) = SourceScanWork(WorkRecord(title = "扫描标题", sourceId = 0,
        folderPath = source.rootPath!!, folderRelativePath = ""), paths.map(::track))
    private suspend fun repository(): SimoRepository {
        val context = ApplicationProvider.getApplicationContext<Application>()
        context.deleteDatabase("hibiki.db")
        return SimoRepository(context).also { it.awaitReady() }
    }
    @Test fun rescanningAddsMissingNormalEditionWithoutReplacingAnyExistingIdentity() = runBlocking<Unit> {
        repository().use { repo ->
            val workId = repo.commitSourceScan(source, listOf(scan("2SEなし/01.wav", "3特典/01.wav"))).single()
            val before = repo.tracks(workId); val first = before.first()
            repo.saveWork(repo.work(workId)!!.copy(title = "我的作品名", rating = 4, customCategories = listOf(WorkCategory("mine", "我的分组"))))
            repo.saveTrack(first.copy(title = "我的曲目名", categoryOverride = "mine", sortOrder = 21))
            repo.savePlaybackPosition(first.mediaRef, 9_876)
            val subtitleId = repo.importScripts(listOf(ScriptAssignment(first.id, "台本", listOf(SubtitleCue(text = "原句", startMs = 0, endMs = 1000))))).single()
            val version = repo.subtitleVersions(subtitleId).single()
            repo.saveSubtitleReadingPosition(subtitleId, "{\"index\":3}")
            val playlist = repo.savePlaylistGroup("列表", false); val entry = repo.addWholeMedia(playlist, first.mediaRef)
            repo.recordListening(ListeningSessionDelta("session", 1_700_000_000_000, "2023-11-14", "UTC", workId, first.id,
                "我的作品名", "我的曲目名", false, 17), 1_700_000_017_000)
            val statisticBefore = repo.statistics()
            val ids = repo.commitSourceScan(source, listOf(scan("1通常版/01.wav", "2SEなし/01.wav", "3特典/01.wav")))
            assertEquals(listOf(workId), ids); assertEquals(1, repo.sources().size); assertEquals(1, repo.works().size)
            val after = repo.tracks(workId)
            assertEquals(3, after.size); before.forEach { old -> assertEquals(old.id, after.single { it.relativePath == old.relativePath }.id) }
            assertEquals("我的作品名", repo.work(workId)!!.title); assertEquals(4, repo.work(workId)!!.rating)
            assertEquals(listOf(WorkCategory("mine", "我的分组")), repo.work(workId)!!.customCategories)
            assertEquals("我的曲目名", repo.track(first.id)!!.displayTitle); assertEquals("mine", repo.track(first.id)!!.categoryOverride)
            assertEquals(21, repo.track(first.id)!!.sortOrder); assertEquals(9_876L, repo.playbackPosition(first.mediaRef))
            assertEquals(listOf(version), repo.subtitleVersions(subtitleId)); assertEquals("{\"index\":3}", repo.subtitleReadingPosition(subtitleId))
            assertEquals(first.id, repo.playlistEntries().single { it.id == entry }.trackId)
            assertEquals(statisticBefore, repo.statistics())
            repo.commitSourceScan(source, listOf(scan("1通常版/01.wav", "2SEなし/01.wav", "3特典/01.wav")))
            assertEquals(after.map { it.id }.toSet(), repo.tracks(workId).map { it.id }.toSet())
        }
    }
    @Test fun missingOldFileRejectsWholeRescanAndDoesNotPartiallyAddNewWork() = runBlocking<Unit> {
        repository().use { repo ->
            val workId = repo.commitSourceScan(source, listOf(scan("2SEなし/01.wav"))).single()
            val original = repo.snapshot()
            val extra = scan("new/01.wav").let { it.copy(work = it.work.copy(folderRelativePath = "new", folderPath = source.rootPath + "/new")) }
            val failure = runCatching { repo.commitSourceScan(source, listOf(scan("1通常版/01.wav"), extra)) }.exceptionOrNull()
            assertNotNull(failure); assertTrue(failure!!.message.orEmpty().contains("重新关联"))
            assertEquals(original.works, repo.works()); assertEquals(original.tracks, repo.tracks(workId)); assertEquals(original.sources, repo.sources())
        }
    }
    @Test fun intentionallyRemovedFileAndIndependentCopiesRemainUntouched() = runBlocking<Unit> {
        repository().use { repo ->
            val workId = repo.commitSourceScan(source, listOf(scan("a.wav", "b.wav"))).single()
            val removed = repo.tracks(workId).single { it.fileName == "b.wav" }; repo.removeMedia(workId, removed.mediaRef)
            val owned = repo.saveTrack(track("own.wav").copy(workId = workId, filePath = "/app/own.wav", assetRelativePath = "Audio/own.wav", categoryOverride = "mine"))
            repo.commitSourceScan(source, listOf(scan("a.wav", "b.wav", "c.wav")))
            assertEquals(setOf("a.wav", "c.wav", "own.wav"), repo.tracks(workId).map { it.fileName }.toSet())
            assertEquals("Audio/own.wav", repo.track(owned)!!.assetRelativePath)
        }
    }
    @Test fun relinkingSwapsPathsAtomicallyAndKeepsOwnedMediaAndSubtitleIdentities() = runBlocking<Unit> {
        repository().use { repo ->
            val coverA = "content://fixture/original/a.png"; val coverB = "content://fixture/original/b.png"
            val initial = scan("a.wav", "b.wav").let { it.copy(work = it.work.copy(coverPath = coverA),
                attachments = listOf(AttachmentRecord(relativePath = "a.png", kind = "image"), AttachmentRecord(relativePath = "b.png", kind = "image")),
                documentUris = mapOf("a.png" to coverA, "b.png" to coverB)) }
            val workId = repo.commitSourceScan(source, listOf(initial)).single()
            val imageA = repo.attachments(workId).single { it.fileName == "a.png" }; val imageB = repo.attachments(workId).single { it.fileName == "b.png" }
            val tracks = repo.tracks(workId); val a = tracks[0]; val b = tracks[1]
            val subtitleId = repo.importScripts(listOf(ScriptAssignment(a.id, "台本", listOf(SubtitleCue(text = "句", startMs = 0, endMs = 1000))))).single()
            val own = repo.saveTrack(track("own.wav").copy(workId = workId, filePath = "/app/own.wav", assetRelativePath = "Audio/own.wav"))
            repo.savePlaybackPosition(a.mediaRef, 7_000)
            repo.relinkExternalWork(workId, "原目录", source.rootPath!!, mapOf(
                a.id to RelinkLocation("b.wav", b.filePath, "wav"), b.id to RelinkLocation("a.wav", a.filePath, "wav")), mapOf(
                imageA.id to RelinkLocation("b.png", coverB, "png"), imageB.id to RelinkLocation("a.png", coverA, "png")))
            assertEquals(coverB, repo.work(workId)!!.coverPath)
            assertEquals(coverB, repo.attachmentUri(imageA.id)); assertEquals(coverA, repo.attachmentUri(imageB.id))
            assertEquals(b.filePath, repo.track(a.id)!!.filePath); assertEquals("b.wav", repo.track(a.id)!!.relativePath)
            assertEquals(a.filePath, repo.track(b.id)!!.filePath); assertEquals(a.id, repo.subtitleTracks(a.id).single().trackId)
            assertEquals(subtitleId, repo.subtitleTracks(a.id).single().id); assertEquals(7_000L, repo.playbackPosition(a.mediaRef))
            assertEquals("Audio/own.wav", repo.track(own)!!.assetRelativePath)
            assertEquals(tracks.map { it.id }.toSet() + own, repo.tracks(workId).map { it.id }.toSet())
        }
    }
    @Test fun invalidRelinkRollsBackNewSourceAndAllPreviousLocations() = runBlocking<Unit> {
        repository().use { repo ->
            val workId = repo.commitSourceScan(source, listOf(scan("a.wav", "b.wav"))).single()
            val before = repo.tracks(workId); val sources = repo.sources()
            val location = RelinkLocation("renamed.wav", "content://fixture/new/renamed.wav", "wav")
            assertNotNull(runCatching { repo.relinkExternalWork(workId, "新目录", "content://fixture/tree/new", mapOf(before[0].id to location), emptyMap()) }.exceptionOrNull())
            assertEquals(before, repo.tracks(workId)); assertEquals(sources, repo.sources())
            assertNotNull(runCatching { repo.relinkExternalWork(workId, "新目录", "content://fixture/tree/new", before.associate { it.id to location }, emptyMap()) }.exceptionOrNull())
            assertEquals(before, repo.tracks(workId)); assertEquals(sources, repo.sources())
        }
    }
    @Test fun repeatedImportConfirmationCannotDeletePreviouslyCommittedOwnedFiles() = runBlocking<Unit> {
        repository().use { repo ->
            val context = ApplicationProvider.getApplicationContext<Application>()
            val token = UUID.randomUUID().toString()
            val staging = File(context.cacheDir, "import-$token").apply { mkdirs() }
            val input = TestAudioFiles.wave(File(staging, "01.wav"))
            val bytes = input.readBytes()
            val preview = ImportPreview(token, "作品", LibraryKind.COLLECTION,
                listOf(ImportCandidate("01.wav", "01.wav", input.path, input.length(), "wav")), stagingDirectory = staging)
            val importer = ImportCoordinator(context, repo)
            val id = importer.commit(preview, ImportGrouping.WHOLE_FOLDER).single()
            val owned = repo.ownedAsset(repo.tracks(id).single().assetRelativePath!!)
            assertNotNull(runCatching { importer.commit(preview, ImportGrouping.WHOLE_FOLDER) }.exceptionOrNull())
            assertArrayEquals(bytes, owned.readBytes()); assertEquals(1, repo.works().size)
            owned.parentFile!!.deleteRecursively()
        }
    }
    @Test fun appendedFolderFilesAreIndependentCopiesAndDuplicateSubmitDoesNotRemoveThem() = runBlocking<Unit> {
        repository().use { repo ->
            val context = ApplicationProvider.getApplicationContext<Application>()
            val externalCover = AttachmentRecord(relativePath = "cover.png", kind = "image")
            val workId = repo.commitSourceScan(source, listOf(scan("a.wav").copy(attachments = listOf(externalCover)))).single()
            val token = UUID.randomUUID().toString()
            val original = TestAudioFiles.wave(File(context.cacheDir, "external-$token.wav"))
            val audioBytes = original.readBytes()
            val extraCover = File(context.cacheDir, "cover-$token.png").apply { writeText("independent cover") }
            val preview = ImportPreview(token, "另一个目录", LibraryKind.COLLECTION,
                listOf(ImportCandidate("extra.wav", "extra.wav", Uri.fromFile(original).toString(), original.length(), "wav"),
                    ImportCandidate("cover.png", "cover.png", Uri.fromFile(extraCover).toString(), extraCover.length(), "png")), externalTree = "content://fixture/tree/extra")
            val importer = ImportCoordinator(context, repo)
            importer.append(preview, workId)
            val added = repo.tracks(workId).single { it.fileName == "extra.wav" }
            val owned = repo.ownedAsset(added.assetRelativePath!!)
            assertArrayEquals(original.readBytes(), owned.readBytes())
            assertEquals(2, repo.attachments(workId).count { it.fileName == "cover.png" })
            assertEquals("Imported/$token/extra.wav", added.relativePath)
            val copiedCover = repo.attachments(workId).single { it.assetRelativePath != null }
            assertEquals("Imported/$token/cover.png", copiedCover.relativePath)
            assertNotNull(runCatching { importer.append(preview, workId) }.exceptionOrNull())
            original.delete(); extraCover.delete(); assertArrayEquals(audioBytes, owned.readBytes())
            repo.commitSourceScan(source, listOf(scan("a.wav", "b.wav").copy(attachments = listOf(externalCover))))
            assertEquals(copiedCover.id, repo.attachments(workId).single { it.assetRelativePath != null }.id)
            assertEquals(added.id, repo.tracks(workId).single { it.fileName == "extra.wav" }.id)
            owned.parentFile!!.deleteRecursively()
        }
    }
}
