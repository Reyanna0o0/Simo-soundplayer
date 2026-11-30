package io.github.reyanna.simo.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class ImportReceiptAndroidTest {
    private val digest = "ab".repeat(32)
    private suspend fun repository(): SimoRepository {
        val context = ApplicationProvider.getApplicationContext<Application>()
        context.deleteDatabase("hibiki.db")
        return SimoRepository(context).also { it.awaitReady() }
    }
    private fun source(name: String) = LibrarySource(name = name, rootPath = "/owned/$name")
    private fun scan(library: LibraryKind = LibraryKind.COLLECTION, creator: Long? = null): SourceScanWork {
        val directory = "/owned/" + java.util.UUID.randomUUID().toString()
        return SourceScanWork(WorkRecord(title = "作品", sourceId = 0, libraryKind = library, creatorId = creator, folderPath = directory),
            listOf(TrackRecord(fileName = "a.wav", filePath = "$directory/a.wav", relativePath = "a.wav", fileType = "wav")))
    }

    @Test fun archiveDuplicateIsAtomicAndCopiesKeepOriginalIdentityAndMetadata() = runBlocking<Unit> {
        repository().use { repo ->
            val receipt = ArchiveImportReceipt(listOf(digest), LibraryKind.COLLECTION)
            val id = repo.commitSourceScan(source("first"), listOf(scan()), receipt).single()
            repo.saveWork(repo.work(id)!!.copy(rating = 5))
            val track = repo.tracks(id).single()
            repo.savePlaybackPosition(track.mediaRef, 1234)
            val beforeWorks = repo.works(); val beforeSources = repo.sources()
            assertNotNull(runCatching { repo.commitSourceScan(source("duplicate"), listOf(scan()), receipt) }.exceptionOrNull())
            assertEquals(beforeWorks, repo.works()); assertEquals(beforeSources, repo.sources())
            val copy = repo.commitSourceScan(source("copy1"), listOf(scan()), receipt.copy(independentCopy = true)).single()
            val copy2 = repo.commitSourceScan(source("copy2"), listOf(scan()), receipt.copy(independentCopy = true)).single()
            assertEquals("作品 · 副本 1", repo.work(copy)!!.title)
            assertEquals("作品 · 副本 2", repo.work(copy2)!!.title)
            assertEquals(5, repo.work(id)!!.rating); assertEquals(track.id, repo.tracks(id).single().id)
            assertEquals(1234L, repo.playbackPosition(track.mediaRef))
            assertTrue(repo.hasImportedArchive(digest, LibraryKind.COLLECTION))
            listOf(id, copy, copy2).forEach { repo.removeWork(it) }
            assertFalse(repo.hasImportedArchive(digest, LibraryKind.COLLECTION))
            assertEquals(1, repo.commitSourceScan(source("again"), listOf(scan()), receipt).size)
        }
    }

    @Test fun sameArchiveCanBeImportedIntoOtherLibraryAndReceiptNeverSurvivesFailure() = runBlocking<Unit> {
        repository().use { repo ->
            repo.commitSourceScan(source("collection"), listOf(scan()), ArchiveImportReceipt(listOf(digest), LibraryKind.COLLECTION))
            assertFalse(repo.hasImportedArchive(digest, LibraryKind.PERSONAL))
            val creator = repo.saveCreator(CreatorRecord(name = "作者"))
            val id = repo.commitSourceScan(source("personal"), listOf(scan(LibraryKind.PERSONAL, creator)), ArchiveImportReceipt(listOf(digest), LibraryKind.PERSONAL)).single()
            assertEquals(creator, repo.work(id)!!.creatorId)
            val badDigest = "cd".repeat(32)
            val bad = scan().copy(work = scan().work.copy(title = ""))
            assertNotNull(runCatching { repo.commitSourceScan(source("invalid"), listOf(bad), ArchiveImportReceipt(listOf(badDigest), LibraryKind.COLLECTION)) }.exceptionOrNull())
            assertFalse(repo.hasImportedArchive(badDigest, LibraryKind.COLLECTION))
        }
    }

    @Test fun directLinkMetadataIsAtomicAndDuplicateScopeIsPerLibrary() = runBlocking<Unit> {
        repository().use { repo ->
            val sourceId = repo.saveSource(source("soundgasm"))
            val work = WorkRecord(title = "音声", sourceId = sourceId)
            val link = DirectLinkImport("soundgasm", "https://soundgasm.net/u/user/title", "{\"description\":\"正文\"}")
            val id = repo.importWork(work, scan().tracks, directLink = link)
            assertEquals(id, repo.workForDirectLink(link.site, link.url, LibraryKind.COLLECTION)!!.id)
            assertNotNull(runCatching { repo.importWork(work, scan().tracks, directLink = link) }.exceptionOrNull())
            assertEquals(1, repo.works().size)
            val creator = repo.saveCreator(CreatorRecord(name = "作者"))
            val personal = repo.importWork(work.copy(libraryKind = LibraryKind.PERSONAL, creatorId = creator, folderRelativePath = "personal", folderPath = "/owned/personal"), scan().tracks, directLink = link)
            assertEquals(personal, repo.workForDirectLink(link.site, link.url, LibraryKind.PERSONAL)!!.id)
            assertNotNull(runCatching { repo.importWork(work, scan().tracks, directLink = link.copy(url = "different", metadataJson = "bad")) }.exceptionOrNull())
            assertEquals(2, repo.works().size)
        }
    }

    @Test fun metadataAndCallProfileSaveTogetherOrNeither() = runBlocking<Unit> {
        repository().use { repo ->
            val creator = repo.saveCreatorWithCallProfile(CreatorRecord(name = "原名"), CallProfile(roleName = "来电"))
            assertEquals("来电", repo.callProfile(ProfileOwner("creator", creator)).roleName)
            assertNotNull(runCatching { repo.saveCreatorWithCallProfile(repo.creators().single().copy(name = "不应保存"), CallProfile(avatarMode = "invalid")) }.exceptionOrNull())
            assertEquals("原名", repo.creators().single().name)
            assertEquals("来电", repo.callProfile(ProfileOwner("creator", creator)).roleName)
            val sourceId = repo.saveSource(source("library"))
            val work = repo.importWork(WorkRecord(title = "原作品", sourceId = sourceId), scan().tracks)
            assertNotNull(runCatching { repo.saveWorkWithCallProfile(repo.work(work)!!.copy(title = "不应保存"), CallProfile(backgroundMode = "invalid")) }.exceptionOrNull())
            assertEquals("原作品", repo.work(work)!!.title)
        }
    }
}
