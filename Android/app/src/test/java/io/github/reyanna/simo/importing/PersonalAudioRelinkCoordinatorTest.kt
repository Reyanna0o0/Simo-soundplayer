package io.github.reyanna.simo.importing

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.github.reyanna.simo.data.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class PersonalAudioRelinkCoordinatorTest {
    private data class Fixture(val context: Application, val repository: SimoRepository, val workId: Long,
        val track: TrackRecord, val original: File, val selection: File) {
        fun coordinator(probe: RelinkAudioProbe = RelinkAudioProbe { 25_000 }) =
            PersonalAudioRelinkCoordinator(context, repository, probe, Unit)
        fun copies() = repository.ownedAsset("Audio").listFiles().orEmpty().map { it.absolutePath }.toSet()
    }
    private suspend fun fixture(block: suspend Fixture.() -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        context.deleteDatabase("hibiki.db")
        SimoRepository(context).use { repo ->
            repo.awaitReady()
            val original = repo.ownedAsset("Audio/${UUID.randomUUID()}.wav").apply { parentFile!!.mkdirs(); writeText("previous owned audio") }
            val selection = File(context.cacheDir, "selection-${UUID.randomUUID()}.flac").apply { writeText("replacement audio fixture") }
            try {
                val sourceId = repo.saveSource(LibrarySource(name = "个人音声", rootPath = original.parent))
                val workId = repo.importWork(WorkRecord(title = "作品", sourceId = sourceId, libraryKind = LibraryKind.PERSONAL),
                    listOf(TrackRecord(fileName = "old.wav", filePath = original.absolutePath, fileType = "wav", durationMs = 20_000,
                        fileSize = original.length(), fileMtimeMs = original.lastModified(), assetRelativePath = "Audio/${original.name}", title = "原曲目标题")))
                Fixture(context, repo, workId, repo.tracks(workId).single(), original, selection).block()
            } finally { original.delete(); selection.delete() }
        }
    }

    @Test fun prepareAndCancelOnlyRemoveTheNewCopy() = runBlocking { fixture {
        val coordinator = coordinator(); val before = copies()
        val pending = coordinator.prepare(workId, track.id, Uri.fromFile(selection))
        val copy = repository.ownedAsset(pending.replacement.assetRelativePath!!)
        assertTrue(copy.isFile); assertArrayEquals(selection.readBytes(), copy.readBytes())
        assertEquals(track, repository.track(track.id)); assertEquals(selection.name, pending.selectedFileName)
        assertEquals(25_000L, pending.durationMs)
        coordinator.cancel(pending); coordinator.cancel(pending)
        assertEquals(before, copies()); assertTrue(original.isFile); assertTrue(selection.isFile)
        assertEquals(track, repository.track(track.id))
    } }

    @Test fun invalidAudioAndCancellationDuringProbeLeaveNoCopy() = runBlocking { fixture {
        val before = copies()
        val invalid = coordinator(RelinkAudioProbe { error("not audio") })
        assertNotNull(runCatching { invalid.prepare(workId, track.id, Uri.fromFile(selection)) }.exceptionOrNull())
        assertEquals(before, copies())
        val entered = CompletableDeferred<Unit>()
        val waiting = coordinator(RelinkAudioProbe { entered.complete(Unit); awaitCancellation() })
        coroutineScope {
            val task = async { waiting.prepare(workId, track.id, Uri.fromFile(selection)) }
            entered.await(); task.cancelAndJoin()
        }
        assertEquals(before, copies()); assertTrue(original.isFile); assertTrue(selection.isFile)
        assertEquals(track, repository.track(track.id))
    } }

    @Test fun sameSizeAndTimestampTamperingRejectsCommitAndDeletesOnlyPendingCopy() = runBlocking { fixture {
        val coordinator = coordinator(); val before = copies()
        val pending = coordinator.prepare(workId, track.id, Uri.fromFile(selection))
        val copy = repository.ownedAsset(pending.replacement.assetRelativePath!!)
        val timestamp = copy.lastModified()
        copy.writeBytes(copy.readBytes().also { it[0] = (it[0].toInt() xor 1).toByte() }); assertTrue(copy.setLastModified(timestamp))
        assertNotNull(runCatching { coordinator.commit(pending) }.exceptionOrNull())
        assertEquals(before, copies()); assertEquals(track, repository.track(track.id))
        assertTrue(original.isFile); assertTrue(selection.isFile)
    } }

    @Test fun commitAndLaterCancelRetainTheCurrentCopyAndTrackIdentity() = runBlocking { fixture {
        val coordinator = coordinator()
        repository.savePlaybackPosition(track.mediaRef, 12_345)
        val pending = coordinator.prepare(workId, track.id, Uri.fromFile(selection))
        val copy = repository.ownedAsset(pending.replacement.assetRelativePath!!)
        try {
            val updated = coordinator.commit(pending)
            coordinator.cancel(pending)
            assertTrue(copy.isFile); assertTrue(original.isFile); assertTrue(selection.isFile)
            assertEquals(track.id, updated.id); assertEquals(track.title, updated.title)
            assertEquals(12_345L, repository.playbackPosition(track.mediaRef))
            assertEquals(copy.absolutePath, repository.track(track.id)!!.filePath)
            assertNotNull(runCatching { coordinator.commit(pending) }.exceptionOrNull())
            assertTrue(copy.isFile)
        } finally { copy.delete() }
    } }

    @Test fun changedOriginalSourceRejectsCommitAndRemovesOnlyPendingCopy() = runBlocking { fixture {
        val coordinator = coordinator(); val before = copies()
        val pending = coordinator.prepare(workId, track.id, Uri.fromFile(selection))
        repository.saveTrack(track.copy(filePath = "/changed-by-another-operation.wav"))
        assertNotNull(runCatching { coordinator.commit(pending) }.exceptionOrNull())
        assertEquals(before, copies()); assertTrue(original.isFile); assertTrue(selection.isFile)
        assertEquals("/changed-by-another-operation.wav", repository.track(track.id)!!.filePath)
    } }
}
