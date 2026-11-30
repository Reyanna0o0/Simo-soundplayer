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
class SubtitleClearAndroidTest {
    @Test fun clearingAllVersionsKeepsTrackAndIndependentClipSnapshot() = runBlocking<Unit> {
        val app = ApplicationProvider.getApplicationContext<Application>(); app.deleteDatabase("hibiki.db")
        SimoRepository(app).use { repo ->
            repo.awaitReady()
            val source = repo.saveSource(LibrarySource(name = "目录"))
            val work = repo.importWork(WorkRecord(title = "作品", sourceId = source), listOf(TrackRecord(fileName = "x.wav", filePath = "/x.wav", fileType = "wav")))
            val track = repo.tracks(work).single()
            val cue = SubtitleCue(text = "原文", translatedText = "译文", startMs = 0, endMs = 1000)
            val subtitle = repo.importScripts(listOf(ScriptAssignment(track.id, "台本", listOf(cue)))).single()
            val originalVersion = repo.subtitleVersions(subtitle).single()
            repo.saveSubtitleVersion(subtitle, listOf(cue.copy(text = "修改")), "修改", originalVersion.id)
            repo.pinSubtitleVersion(originalVersion.id, true); repo.saveSubtitleReadingPosition(subtitle, "{\"index\":0}")
            val clip = repo.saveClip(2, track.id, "摘选", "作品", 0, 1000, "fixture.wav", ClipSubtitleSnapshot(listOf(cue), durationMs = 1000))
            repo.clearTrackSubtitles(track.id)
            assertEquals(track, repo.track(track.id)); assertTrue(repo.subtitleTracks(track.id).isEmpty())
            assertTrue(repo.subtitleVersions(subtitle).isEmpty()); assertTrue(repo.subtitleCues(originalVersion.id).isEmpty()); assertNull(repo.subtitleReadingPosition(subtitle))
            assertEquals("原文", repo.clipSubtitles(clip)!!.cues.single().text)
        }
    }
}
