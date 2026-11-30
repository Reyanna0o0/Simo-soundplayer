package io.github.reyanna.simo.smoke

import android.app.Application
import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.playback.PlaybackSnapshot
import io.github.reyanna.simo.ui.SubtitleManager
import io.github.reyanna.simo.ui.screens.SubtitleStylePanel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostSubtitleOperationsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val fileProviderRoots = FileProviderIsolationRule()
    private fun repository(): SimoRepository {
        compose.activity.deleteDatabase("hibiki.db")
        return SimoRepository(compose.activity.application).also { runBlocking { it.awaitReady() } }
    }
    @Test fun clearTrackRequiresConfirmationAndCancelKeepsAllVersions() {
        repository().use { repo ->
            val track = runBlocking {
                val source = repo.saveSource(LibrarySource(name = "目录"))
                val work = repo.importWork(WorkRecord(title = "作品", sourceId = source), listOf(TrackRecord(fileName = "x.wav", filePath = "/x.wav", fileType = "wav")))
                repo.tracks(work).single().also { repo.importScripts(listOf(ScriptAssignment(it.id, "测试台本", listOf(SubtitleCue(startMs = 0, endMs = 1000, text = "原句"))))) }
            }
            val errors = mutableListOf<String>()
            compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
            compose.setContent { UiHostSurface(compose.activity, 2f) {
                val library by repo.state.collectAsState()
                SubtitleManager(repo, library, PlaybackSnapshot(queue = listOf(QueueItem(track.mediaRef, track.workId, "作品", "音轨"))), {}, {}, { errors += it })
            } }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("清除这个曲目的字幕").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("清除这个曲目的字幕").performScrollTo().performClick()
            compose.onNodeWithText("会删除这个曲目的全部字幕和所有版本，无法恢复。音频文件不受影响。").assertExists()
            compose.onNodeWithText("取消").performClick(); compose.waitForIdle()
            assertEquals(1, runBlocking { repo.subtitleTracks(track.id).size })
            compose.onNodeWithText("清除这个曲目的字幕").performScrollTo().performClick()
            compose.onNodeWithText("清除").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("还没有字幕来源").fetchSemanticsNodes().isNotEmpty() }
            assertTrue(runBlocking { repo.subtitleTracks(track.id).isEmpty() }); assertNotNull(runBlocking { repo.track(track.id) })
            assertTrue(errors.toString(), errors.isEmpty())
        }
    }
    @Test fun clipShareUsesItsOwnBilingualSnapshotAndNoVersionMutation() {
        repository().use { repo ->
            val clip = runBlocking { repo.saveMergedClip(2, "摘选/名字", "作品", 1000, "fixture.wav", subtitles = ClipSubtitleSnapshot(listOf(SubtitleCue(startMs = 0, endMs = 1000, text = "摘选原文", translatedText = "摘选译文", speaker = "角色")), durationMs = 1000)) }
            val errors = mutableListOf<String>()
            compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
            compose.setContent { UiHostSurface(compose.activity, 2f) { SubtitleManager(repo, repo.snapshot(), PlaybackSnapshot(queue = listOf(QueueItem(MediaRef.Clip(clip), 0, "作品", "摘选/名字"))), {}, {}, { errors += it }) } }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("分享导出文件").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("分享导出文件").performScrollTo().performClick()
            compose.waitUntil(10_000) { shadowOf(compose.activity).peekNextStartedActivity() != null || errors.isNotEmpty() }
            assertTrue(errors.toString(), errors.isEmpty())
            val chooser = shadowOf(compose.activity).nextStartedActivity
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val intent = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
            val content = compose.activity.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
            assertEquals("角色：摘选原文\n摘选译文\n", content)
            assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals("摘选原文", runBlocking { repo.clipSubtitles(clip)!!.cues.single().text })
            compose.runOnIdle { captureHostLayout(compose.activity, "clip-subtitle-export-320-max", 2f, "Actual immutable clip subtitle export chooser; UTF-8 output read back; no source mutation.") }
        }
    }
    @Test fun trackDocumentPickerCompletesItsFrozenVersionAfterPlaybackChangesToAClip() = saveDocumentAcrossPlaybackChange(false)
    @Test fun clipDocumentPickerCompletesItsOwnSnapshotAfterPlaybackChangesToATrack() = saveDocumentAcrossPlaybackChange(true)
    private fun saveDocumentAcrossPlaybackChange(fromClip: Boolean) {
        repository().use { repo ->
            val track = runBlocking {
                val source = repo.saveSource(LibrarySource(name = "导出目录"))
                val work = repo.importWork(WorkRecord(title = "导出作品", sourceId = source), listOf(TrackRecord(fileName = "original.wav", filePath = "/original.wav", fileType = "wav")))
                repo.tracks(work).single().also { repo.importScripts(listOf(ScriptAssignment(it.id, "原台本", listOf(SubtitleCue(startMs = 0, endMs = 1000, text = "音轨冻结原文", translatedText = "音轨冻结译文"))))) }
            }
            val clip = runBlocking { repo.saveMergedClip(repo.savePlaylistGroup("导出摘选", true), "摘选快照", "导出作品", 1000, "clip.wav",
                subtitles = ClipSubtitleSnapshot(listOf(SubtitleCue(startMs = 0, endMs = 1000, text = "摘选冻结原文", translatedText = "摘选冻结译文")), durationMs = 1000)) }
            val trackItem = QueueItem(track.mediaRef, track.workId, "导出作品", "音轨")
            val clipItem = QueueItem(MediaRef.Clip(clip), track.workId, "导出作品", "摘选快照")
            var playback by mutableStateOf(PlaybackSnapshot(queue = listOf(if (fromClip) clipItem else trackItem)))
            val errors = mutableListOf<String>()
            val destination = File(compose.activity.cacheDir, "picker-${if (fromClip) "clip" else "track"}.txt").apply { writeText("") }
            compose.setContent { UiHostSurface(compose.activity, 1f) {
                val library by repo.state.collectAsState()
                SubtitleManager(repo, library, playback, {}, {}, { errors += it })
            } }
            if (!fromClip) {
                compose.waitUntil(10_000) { compose.onAllNodesWithText("其他字幕操作").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("其他字幕操作").performScrollTo().performClick()
            }
            val button = if (fromClip) "保存到文件" else "导出当前版本"
            compose.waitUntil(10_000) { compose.onAllNodesWithText(button).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(button).performScrollTo().performClick()
            compose.waitUntil(10_000) { shadowOf(compose.activity).peekNextStartedActivity() != null || errors.isNotEmpty() }
            assertTrue(errors.toString(), errors.isEmpty())
            val launched = requireNotNull(shadowOf(compose.activity).nextStartedActivityForResult)
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, launched.intent.action)
            compose.runOnIdle { playback = PlaybackSnapshot(queue = listOf(if (fromClip) trackItem else clipItem)) }
            compose.onNodeWithText("播放曲目已切换，请关闭后重新打开字幕版本。").assertExists()
            compose.runOnUiThread { shadowOf(compose.activity).receiveResult(launched.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(destination))) }
            compose.waitUntil(10_000) { destination.length() > 0 || errors.isNotEmpty() }
            assertTrue(errors.toString(), errors.isEmpty())
            val saved = destination.readText()
            val expected = if (fromClip) "摘选冻结" else "音轨冻结"
            assertTrue(saved, saved.contains("${expected}原文\n${expected}译文"))
            assertFalse(saved, saved.contains(if (fromClip) "音轨冻结" else "摘选冻结"))
            assertEquals("音轨冻结原文", runBlocking { repo.activeSubtitleCues(track.id).single().text })
            assertEquals("摘选冻结原文", runBlocking { repo.clipSubtitles(clip)!!.cues.single().text })
            destination.delete()
        }
    }
    @Test fun callStylePreviewTogglesOnlyCallScope() {
        var settings by mutableStateOf(mapOf("subtitle.fullScreen.showOriginal" to "true"))
        compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
        compose.setContent { UiHostSurface(compose.activity, 2f) { Column { SubtitleStylePanel(settings, true) { key, value -> settings = settings + (key to value) } } } }
        compose.onNodeWithText("あ、そこはだめ").assertExists()
        compose.onNodeWithText("啊，那里不行").assertExists()
        compose.onNodeWithText("自动保存，适用于所有作品的通话模式。").assertExists()
        compose.onAllNodes(isToggleable()).onFirst().performClick()
        compose.onNodeWithText("あ、そこはだめ").assertDoesNotExist()
        assertEquals("false", settings["subtitle.call.showOriginal"]); assertEquals("true", settings["subtitle.fullScreen.showOriginal"])
    }
}
