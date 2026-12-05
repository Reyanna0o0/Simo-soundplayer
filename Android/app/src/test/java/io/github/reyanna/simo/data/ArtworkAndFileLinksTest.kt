package io.github.reyanna.simo.data

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.github.reyanna.simo.importing.LocalFileAvailability
import io.github.reyanna.simo.importing.LocalFileProbe
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29],application = Application::class)
class ArtworkAndFileLinksTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private suspend fun repository(): SimoRepository { app.deleteDatabase("hibiki.db"); return SimoRepository(app).also { it.awaitReady() } }
    private suspend fun fixture(repo: SimoRepository): WorkRecord {
        val source = repo.ensureLocalSource("文件夹", "content://fixture/tree/root", "wholeFolder")
        val id = repo.importWork(WorkRecord(title = "原作品",sourceId = source,folderPath = "content://fixture/tree/root"),
            listOf(TrackRecord(fileName = "first.wav",filePath = "content://fixture/document/first",fileType = "wav",relativePath = "first.wav",durationMs = 15000),
                TrackRecord(fileName = "second.wav",filePath = "content://fixture/document/second",fileType = "wav",relativePath = "second.wav",durationMs = 20000)),
            listOf(AttachmentRecord(relativePath = "cover.png",kind = "image")),mapOf("cover.png" to "content://fixture/document/cover"))
        return requireNotNull(repo.work(id))
    }
    @Test fun upgradesVersion26WithoutChangingExistingMedia() = runBlocking<Unit> {
        app.deleteDatabase("hibiki.db")
        val path = app.getDatabasePath("hibiki.db"); path.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(path,null).use { db ->
            for (version in 1..26) {
                val sql = JSONArray(app.assets.open("database/migration-${version.toString().padStart(2,'0')}.json").bufferedReader().use { it.readText() })
                for (index in 0 until sql.length()) db.execSQL(sql.getString(index))
            }
            db.execSQL("INSERT INTO source(id,name,created_at) VALUES (9,'旧来源',1)")
            db.execSQL("INSERT INTO work(id,title,folder_path,source_id,created_at,updated_at) VALUES (11,'旧作品','/fixture',9,1,1)")
            db.execSQL("INSERT INTO track(id,work_id,file_name,file_path,file_type,created_at) VALUES (17,11,'old.wav','/fixture/old.wav','wav',1)")
            db.version = 26
        }
        SimoRepository(app).use { repo ->
            repo.awaitReady(); assertEquals("旧作品",repo.work(11)!!.title); assertEquals("/fixture/old.wav",repo.track(17)!!.filePath)
            assertEquals(SubtitleCoverProfile(),repo.subtitleCover(11))
            val snap = repo.individualFileLinkSnapshot(11,MediaRef.Track(17)); repo.saveIndividualFileLink(snap,"content://fixture/new","new.wav")
            assertEquals("content://fixture/new",repo.queueItems(listOf(MediaRef.Track(17))).single().uri)
        }
    }
    @Test fun inheritedCropSurvivesMainCoverChangesWithoutEditingTheMainImage() = runBlocking<Unit> {
        repository().use { repo ->
            val work = fixture(repo); val profile = SubtitleCoverProfile(inheritedCrop = SubtitleCoverCrop(2f,.3f,-.4f))
            repo.saveWorkWithCallProfile(work,CallProfile(),profile)
            repo.saveWorkWithCallProfile(work.copy(coverAssetPath = "covers/new-main.jpg"),CallProfile(),profile)
            assertEquals(profile,repo.subtitleCover(work.id)); assertEquals("covers/new-main.jpg",repo.work(work.id)!!.coverAssetPath)
        }
    }
    @Test fun invalidSubtitleCropRollsBackMetadataAndCallProfile() = runBlocking<Unit> {
        repository().use { repo ->
            val work = fixture(repo); val before = repo.callProfile(ProfileOwner("work",work.id))
            val failure = runCatching { repo.saveWorkWithCallProfile(work.copy(title = "不应保存"),CallProfile(roleName = "不应保存"),SubtitleCoverProfile(inheritedCrop = SubtitleCoverCrop(Float.NaN))) }
            assertTrue(failure.isFailure); assertEquals(work.title,repo.work(work.id)!!.title)
            assertEquals(before,repo.callProfile(ProfileOwner("work",work.id))); assertEquals(SubtitleCoverProfile(),repo.subtitleCover(work.id))
        }
    }
    @Test fun relinksOnlySelectedRowsAndNeverCreatesMediaCopies() = runBlocking<Unit> {
        repository().use { repo ->
            val work = fixture(repo); val tracks = repo.tracks(work.id); val attachments = repo.attachments(work.id)
            repo.savePlaybackPosition(tracks[0].mediaRef,2500)
            val before = repo.work(work.id); val assets = repo.assetsDirectory.walkTopDown().filter(File::isFile).map(File::getAbsolutePath).toSet()
            repo.saveIndividualFileLink(repo.individualFileLinkSnapshot(work.id,tracks[0].mediaRef),"content://chosen/audio","renamed.wav")
            repo.saveIndividualFileLink(repo.individualFileLinkSnapshot(work.id,attachments[0].mediaRef),"content://chosen/image","renamed.jpg")
            assertEquals(tracks,repo.tracks(work.id)); assertEquals(attachments,repo.attachments(work.id)); assertEquals(before,repo.work(work.id))
            assertEquals(listOf("content://chosen/audio",tracks[1].filePath),repo.queueItems(tracks.map { it.mediaRef }).map { it.uri })
            assertEquals("content://chosen/image",repo.attachmentUri(attachments[0].id))
            assertEquals(assets,repo.assetsDirectory.walkTopDown().filter(File::isFile).map(File::getAbsolutePath).toSet())
        }
    }
    @Test fun staleAndWrongTypeSelectionsLeaveSavedLinkIntact() = runBlocking<Unit> {
        repository().use { repo ->
            val work = fixture(repo); val ref = repo.tracks(work.id)[0].mediaRef
            val old = repo.individualFileLinkSnapshot(work.id,ref)
            repo.saveIndividualFileLink(old,"content://chosen/first","first.wav")
            assertTrue(runCatching { repo.saveIndividualFileLink(old,"content://chosen/stale","stale.wav") }.isFailure)
            assertTrue(runCatching { repo.saveIndividualFileLink(repo.individualFileLinkSnapshot(work.id,ref),"content://chosen/wrong","wrong.png") }.isFailure)
            assertEquals("content://chosen/first",repo.queueItems(listOf(ref)).single().uri)
        }
    }
    @Test fun duplicateExternalFileAndNetworkRelinkingAreRejected() = runBlocking<Unit> {
        repository().use { repo ->
            val work = fixture(repo); val tracks = repo.tracks(work.id)
            repo.saveIndividualFileLink(repo.individualFileLinkSnapshot(work.id,tracks[0].mediaRef),"content://chosen/one","one.wav")
            assertTrue(runCatching { repo.saveIndividualFileLink(repo.individualFileLinkSnapshot(work.id,tracks[1].mediaRef),"content://chosen/one","one.wav") }.isFailure)
            repo.saveSource(repo.sources().single().copy(kind = SourceKind.SMB))
            assertTrue(runCatching { repo.individualFileLinkSnapshot(work.id,tracks[0].mediaRef) }.isFailure)
            assertTrue(repo.localMediaReferences(work.id).isEmpty())
        }
    }
    @Test fun linksPersistAfterReopenAndRowDeletionCleansOnlyThatLink() = runBlocking<Unit> {
        val repo = repository(); val work = fixture(repo); val tracks = repo.tracks(work.id)
        tracks.forEach { repo.saveIndividualFileLink(repo.individualFileLinkSnapshot(work.id,it.mediaRef),"content://chosen/${it.id}",it.fileName) }; repo.close()
        SimoRepository(app).use { reopened ->
            reopened.awaitReady(); assertEquals("content://chosen/${tracks[0].id}",reopened.queueItems(listOf(tracks[0].mediaRef)).single().uri)
            reopened.removeMedia(work.id,tracks[0].mediaRef)
            assertEquals("content://chosen/${tracks[1].id}",reopened.queueItems(listOf(tracks[1].mediaRef)).single().uri)
            SQLiteDatabase.openDatabase(reopened.databaseFile.path,null,SQLiteDatabase.OPEN_READONLY).use { db -> assertEquals(1L,db.scalar("SELECT count(*) FROM media_file_link")) }
        }
    }
    @Test fun rescanningPreservesIndividuallyLinkedTrackMissingFromOriginalFolder() = runBlocking<Unit> {
        repository().use { repo ->
            val work = fixture(repo); val tracks = repo.tracks(work.id); val source = repo.sources().single()
            repo.saveIndividualFileLink(repo.individualFileLinkSnapshot(work.id,tracks[0].mediaRef),"content://chosen/first","first.wav")
            repo.commitSourceScan(source,listOf(SourceScanWork(work,listOf(tracks[1]),repo.attachments(work.id))))
            assertEquals(tracks,repo.tracks(work.id)); assertEquals("content://chosen/first",repo.queueItems(listOf(tracks[0].mediaRef)).single().uri)
        }
    }
    @Test fun folderRelinkingTakesOverIndividualReferences() = runBlocking<Unit> {
        repository().use { repo ->
            val work = fixture(repo); val tracks = repo.tracks(work.id); val attachments = repo.attachments(work.id)
            repo.saveIndividualFileLink(repo.individualFileLinkSnapshot(work.id,tracks[0].mediaRef),"content://chosen/first","first.wav")
            repo.relinkExternalWork(work.id,"新目录","content://folder/new",tracks.associate { it.id to RelinkLocation(it.fileName,"content://folder/${it.id}",it.fileType) },
                attachments.associate { it.id to RelinkLocation(it.relativePath,"content://folder/image","png") })
            assertEquals("content://folder/${tracks[0].id}",repo.queueItems(listOf(tracks[0].mediaRef)).single().uri)
            assertNull(repo.individualFileLinkSnapshot(work.id,tracks[0].mediaRef).previousUri)
        }
    }
    @Test fun fileDeletedAfterRelinkingOnlyMarksTheMissingReference() {
        val folder = File(app.cacheDir,"probe").apply { mkdirs() }; val first = File(folder,"first.wav"); val second = File(folder,"second.wav")
        first.writeBytes(byteArrayOf(1)); second.writeBytes(byteArrayOf(2))
        assertEquals(LocalFileAvailability.AVAILABLE,LocalFileProbe.inspect(app,first.toURI().toString()))
        first.delete()
        assertEquals(LocalFileAvailability.MISSING,LocalFileProbe.inspect(app,first.toURI().toString()))
        assertEquals(LocalFileAvailability.AVAILABLE,LocalFileProbe.inspect(app,second.toURI().toString()))
        assertEquals(LocalFileAvailability.UNKNOWN,LocalFileProbe.inspect(app,"https://unavailable.invalid/audio.wav"))
    }
}
