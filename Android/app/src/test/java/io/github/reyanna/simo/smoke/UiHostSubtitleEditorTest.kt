package io.github.reyanna.simo.smoke

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.playback.PlaybackSnapshot
import io.github.reyanna.simo.ui.FeatureDestination
import io.github.reyanna.simo.ui.components.SimoSheet
import io.github.reyanna.simo.ui.components.SimoSheetDetent
import io.github.reyanna.simo.ui.screens.ReportPeriod
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

/** Actual editor interaction + SQLite versions; no playback engine/device claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostSubtitleEditorTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
    fun maximumFontNudgesBothEndpointsAndClampsAtMediaBoundaries() = editor(scale = 2f, duration = 1_000L) { fixture ->
        nudge("−0.5s") // 100...500 -> 0...400; prevent a negative start.
        nudge("−0.1s")
        nudge("+0.1s")
        nudge("+0.5s") // 100...500 -> 600...1000; preserve the manual duration.
        nudge("+0.1s") // End is already at the duration.
        nudge("−0.1s")
        nudge("+0.5s") // Clamp a partial positive step to 100 ms.
        compose.runOnIdle { captureHostLayout(compose.activity, "subtitle-editor-320-max-draft", 2f,
            "Real subtitle editor and SQLite fixture at 320 dp / fontScale 2; visible nudge controls and fixed navigation. Nudge boundary and subsequent save are asserted separately; no physical device or audio engine.") }
        compose.onNodeWithText("保存").performClick()
        compose.waitUntil(10_000) { fixture.closes == 1 }
        val saved = runBlocking { fixture.repo.activeSubtitleCues(fixture.trackId).first() }
        assertEquals(600L, saved.startMs); assertEquals(1_000L, saved.endMs)
        assertEquals(CueStatus.OK, saved.status)
        assertEquals(2, runBlocking { fixture.repo.subtitleVersions(fixture.subtitleId).size })
        assertTrue(fixture.errors.toString(), fixture.errors.isEmpty())
    }

    @Test fun cancellingEditedTextAndTimingLeavesTheOriginalVersionIntact() = editor { fixture ->
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("这份草稿不能写入数据库")
        nudge("+0.1s")
        compose.onNodeWithText("取消").performClick()
        compose.waitUntil(10_000) { fixture.closes == 1 }
        assertEquals(fixture.initialCues, runBlocking { fixture.repo.activeSubtitleCues(fixture.trackId) })
        assertEquals(1, runBlocking { fixture.repo.subtitleVersions(fixture.subtitleId).size })
        assertTrue(fixture.errors.toString(), fixture.errors.isEmpty())
    }

    @Test fun savingAndAdvancingDoesNotApplyPreviousTimingToAnUntimedCue() = editor(withUntimedNext = true) { fixture ->
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("第一句已确认修改")
        nudge("+0.1s")
        compose.onNodeWithText("保存并下一句").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("第二句尚未打轴") and hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("保存").assertIsEnabled().performClick()
        compose.waitUntil(10_000) { fixture.closes == 1 }
        val saved = runBlocking { fixture.repo.activeSubtitleCues(fixture.trackId) }
        assertEquals("第一句已确认修改", saved[0].text)
        assertEquals(200L, saved[0].startMs); assertEquals(600L, saved[0].endMs)
        assertEquals("第二句尚未打轴", saved[1].text)
        assertEquals(CueStatus.UNTIMED, saved[1].status)
        assertEquals(0L, saved[1].startMs); assertEquals(0L, saved[1].endMs)
        assertEquals(3, runBlocking { fixture.repo.subtitleVersions(fixture.subtitleId).size })
        assertTrue(fixture.errors.toString(), fixture.errors.isEmpty())
    }

    @Test fun changingPlaybackTrackDisablesSavingAndPreservesDraftText() = editor { fixture ->
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("切轨以后仍保留文字草稿")
        compose.runOnIdle { fixture.playback = fixture.playback.copy(queue = listOf(fixture.playback.current!!.copy(mediaRef = MediaRef.Track(fixture.otherTrackId), durationMs = 100)), durationMs = 100) }
        assertSaveBecomesDisabled()
        compose.onNode(hasText("切轨以后仍保留文字草稿") and hasSetTextAction()).assertExists()
        compose.onNodeWithText("取消").performClick()
        compose.waitUntil(10_000) { fixture.closes == 1 }
        assertEquals(fixture.initialCues, runBlocking { fixture.repo.activeSubtitleCues(fixture.trackId) })
        assertEquals(1, runBlocking { fixture.repo.subtitleVersions(fixture.subtitleId).size })
    }

    @Test fun switchingToAnotherActiveSourceWithTheSameTextCannotSaveIntoThatSource() = editor { fixture ->
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("活跃源切换后的旧编辑草稿")
        val replacement = runBlocking {
            fixture.repo.importScripts(listOf(ScriptAssignment(fixture.trackId, "另一份同文本台本", fixture.initialCues.map { it.copy(identity = java.util.UUID.randomUUID().toString()) })), activate = true).single()
        }
        assertSaveBecomesDisabled()
        compose.onNode(hasText("活跃源切换后的旧编辑草稿") and hasSetTextAction()).assertExists()
        compose.onNodeWithText("取消").performClick()
        compose.waitUntil(10_000) { fixture.closes == 1 }
        assertEquals(1, runBlocking { fixture.repo.subtitleVersions(fixture.subtitleId).size })
        assertEquals(1, runBlocking { fixture.repo.subtitleVersions(replacement).size })
        assertEquals("第一句原文", runBlocking { fixture.repo.activeSubtitleCues(fixture.trackId).first().text })
    }

    @Test fun aNewVersionOfTheSameActiveSourceInvalidatesTheOldEditor() = editor { fixture ->
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("不能覆盖另一处新保存的版本")
        val externalVersion = runBlocking {
            val latest = fixture.repo.subtitleVersions(fixture.subtitleId).maxBy { it.versionNo }
            fixture.repo.saveSubtitleVersion(fixture.subtitleId, fixture.initialCues.map { it.copy(endMs = 700) }, "外部改动", latest.id)
        }
        assertSaveBecomesDisabled()
        compose.onNode(hasText("不能覆盖另一处新保存的版本") and hasSetTextAction()).assertExists()
        compose.onNodeWithText("取消").performClick()
        compose.waitUntil(10_000) { fixture.closes == 1 }
        val versions = runBlocking { fixture.repo.subtitleVersions(fixture.subtitleId) }
        assertEquals(2, versions.size)
        assertEquals(externalVersion, versions.maxBy { it.versionNo }.id)
        val current = runBlocking { fixture.repo.activeSubtitleCues(fixture.trackId).first() }
        assertEquals("第一句原文", current.text); assertEquals(700L, current.endMs)
    }

    private fun nudge(label: String) { compose.onNodeWithText(label).performScrollTo().performClick(); compose.waitForIdle() }
    private fun assertSaveBecomesDisabled() {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("保存") and isNotEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("保存").assertIsNotEnabled()
    }

    private class Fixture(val repo: SimoRepository, val workId: Long, val trackId: Long, val otherTrackId: Long,
        val subtitleId: Long, val initialCues: List<SubtitleCue>, initialPlayback: PlaybackSnapshot) {
        var playback by mutableStateOf(initialPlayback)
        var open by mutableStateOf(true)
        var closes = 0
        val errors = mutableListOf<String>()
    }

    private fun editor(scale: Float = 1f, duration: Long = 12_000L, withUntimedNext: Boolean = false, test: (Fixture) -> Unit) {
        val context = compose.activity.application
        context.deleteDatabase("hibiki.db")
        SimoRepository(context).use { repo ->
            val fixture = runBlocking {
                repo.awaitReady()
                val source = repo.saveSource(LibrarySource(name = "字幕编辑测试源"))
                val work = repo.saveWork(WorkRecord(title = "字幕编辑测试作品", sourceId = source))
                val track = repo.saveTrack(TrackRecord(workId = work, fileName = "first.wav", filePath = "content://fixture/first.wav", fileType = "wav", durationMs = duration))
                val other = repo.saveTrack(TrackRecord(workId = work, fileName = "other.wav", filePath = "content://fixture/other.wav", fileType = "wav", durationMs = 100))
                val cues = buildList {
                    add(SubtitleCue(index = 0, startMs = 100, endMs = 500, text = "第一句原文"))
                    if (withUntimedNext) add(SubtitleCue(index = 1, text = "第二句尚未打轴", status = CueStatus.UNTIMED))
                }
                val subtitle = repo.importScripts(listOf(ScriptAssignment(track, "测试台本", cues))).single()
                val stored = repo.activeSubtitleCues(track)
                Fixture(repo, work, track, other, subtitle, stored, PlaybackSnapshot(
                    queue = listOf(QueueItem(MediaRef.Track(track), work, "字幕编辑测试作品", "first", uri = "content://fixture/first.wav", fileType = "wav", durationMs = duration)),
                    durationMs = duration, positionMs = 200))
            }
            compose.runOnUiThread { configureHostViewport(compose.activity, scale) }
            compose.setContent {
                val library by repo.state.collectAsState()
                UiHostSurface(compose.activity, scale) {
                    if (fixture.open) SimoSheet({ fixture.open = false; fixture.closes++ }, detent = SimoSheetDetent.Large) {
                        FeatureDestination("editSubtitle", repo, library, fixture.playback, null, fixture.workId, 0,
                            fixture.initialCues.first(), fixture.initialCues, 0, 0, ReportPeriod.Monthly,
                            { fixture.open = false; fixture.closes++ }, {}, {}, { fixture.errors += it }, { null }, {})
                    }
                }
            }
            try {
                compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 2 }
                compose.waitUntil(10_000) { compose.onAllNodes(hasText("保存") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                test(fixture)
            } finally {
                compose.runOnIdle { fixture.open = false }
                compose.waitForIdle()
            }
        }
    }
}
