package io.github.reyanna.simo.smoke

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.NumberPicker
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.playback.PlaybackSnapshot
import io.github.reyanna.simo.ui.SubtitleTimeWheel
import io.github.reyanna.simo.ui.screens.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostFeatureSheetsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val playback = PlaybackSnapshot(queue = (0..11).map { QueueItem(MediaRef.Track(9600L + it), 9501, "深夜书房和长长的作品名称", "第${it + 1}轨 · 今天也慢慢听到最后", fileType = "m4a", durationMs = 1_620_000) })
    @Test fun maximumQueueKeepsRowsScrollableAndNestedOptionsDismissOnlyTheChild() = queue(2f, "320-max")
    @Test @Config(qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi") fun ordinaryQueueRetainsHalfHeightAndRows() = queue(1f, "411-normal")
    @Test fun maximumSleepPresetUpdatesNativeWheelAndTheChosenDurationLabel() {
        var open by mutableStateOf(true); var dismissals = 0
        compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
        compose.setContent { UiHostSurface(compose.activity, 2f) { if (open) SleepTimerSheet(playback) { open = false; dismissals++ } } }
        compose.waitForIdle()
        compose.onNodeWithText("2 小时", useUnmergedTree = true).performScrollTo().performTouchInput { click(center) }
        compose.waitForIdle()
        val picker = compose.runOnUiThread { nativePickers().single() }
        compose.runOnUiThread { assertEquals(120, picker.value) }
        compose.onNodeWithTag("SleepMinutesPicker").performScrollTo().assertIsDisplayed()
        compose.runOnUiThread { assertTrue(picker.accessibilityNodeProvider.performAction(View.NO_ID, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)); repeat(40) { ShadowLooper.idleMainLooper(16, java.util.concurrent.TimeUnit.MILLISECONDS); picker.computeScroll() } }
        compose.waitForIdle()
        compose.runOnUiThread { assertEquals(121, picker.value) }
        compose.onNodeWithText("2 小时 1 分钟后停止").performScrollTo().assertIsDisplayed()
        capture("sleep-320-max", 2f)
        compose.onNodeWithText("2 小时 1 分钟后停止").performTouchInput { click(center) }
        compose.waitForIdle(); assertEquals(1, dismissals)
    }
    @Test fun maximumNetworkFormPasswordCanBeEditedAndCancelledWithoutSavingASource() {
        SimoRepository(compose.activity.application).use { repo ->
            runBlocking { repo.awaitReady() }; val errors = mutableListOf<String>()
            compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
            compose.setContent { UiHostSurface(compose.activity, 2f) { NetworkSourcesScreen(repo, LibrarySnapshot(loading = false), {}, {}, { errors += it }) } }
            compose.onNodeWithText("添加网络来源").performTouchInput { click(center) }; compose.waitForIdle()
            val fields = compose.onAllNodes(hasSetTextAction())
            fields.assertCountEquals(5)
            fields[0].performScrollTo().performTextReplacement("仅用于取消测试的来源")
            fields[1].performScrollTo().performTextReplacement("smb://example.invalid/library")
            fields[2].performScrollTo().performTextReplacement("fixture-user")
            fields[3].performScrollTo().performTextReplacement("fixture-not-a-real-password")
            assertTrue(fields[3].fetchSemanticsNode().config.contains(SemanticsProperties.Password))
            fields[4].performScrollTo().performTextReplacement("fixture-domain")
            compose.onNodeWithText("连接并保存").assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithText("取消").assertIsDisplayed()
            capture("network-320-max", 2f)
            compose.onNodeWithText("取消").performTouchInput { click(center) }; compose.waitForIdle()
            assertTrue(runBlocking { repo.networkSources() }.isEmpty()); assertTrue(errors.toString(), errors.isEmpty())
            compose.onNodeWithText("添加网络来源").performTouchInput { click(center) }; compose.waitForIdle()
            assertEquals("", compose.onAllNodes(hasSetTextAction())[0].fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            compose.onNodeWithText("连接并保存").assertIsNotEnabled()
            compose.onNodeWithText("取消").performTouchInput { click(center) }
        }
    }
    @Test fun maximumPlaylistNameFormCancelsAndConfirmsOnlyTheCurrentDraft() {
        val names = mutableListOf<String>()
        compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
        compose.setContent { UiHostSurface(compose.activity, 2f) {
            PlaylistScreen(LibrarySnapshot(loading = false), {}, { _, _ -> }, { _, name -> names += name }, { _, _ -> }, { _, _ -> })
        } }
        compose.onNodeWithContentDescription("新建播放列表").performTouchInput { click(center) }
        compose.onNode(hasSetTextAction()).performTextReplacement("取消的列表草稿")
        compose.onNodeWithText("取消").assertIsDisplayed().performTouchInput { click(center) }; compose.waitForIdle()
        assertTrue(names.isEmpty())
        compose.onNodeWithContentDescription("新建播放列表").performTouchInput { click(center) }
        assertEquals("", compose.onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        compose.onNode(hasSetTextAction()).performTextReplacement("夜晚陪伴列表")
        capture("playlist-name-320-max", 2f)
        compose.onNodeWithText("保存").assertIsDisplayed().performTouchInput { click(center) }; compose.waitForIdle()
        assertEquals(listOf("夜晚陪伴列表"), names)
    }

    @Test fun timestampWheelsDiscardCancelledDraftAndCommitOnlyWhenSelected() {
        var open by mutableStateOf(true); var committed = 31_250L; var saves = 0
        compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
        compose.setContent { UiHostSurface(compose.activity, 2f) {
            if (open) SubtitleTimeWheel("开始时间", committed, 0L..60_000L, 60_000L, { open = false }, { committed = it; saves++; open = false })
        } }
        compose.waitForIdle()
        fun advanceSecond() {
            compose.runOnUiThread {
                val picker = nativePickers().single { it.contentDescription == "秒" }
                assertEquals(31, picker.value)
                assertTrue(picker.accessibilityNodeProvider.performAction(View.NO_ID, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
                repeat(40) { ShadowLooper.idleMainLooper(16, java.util.concurrent.TimeUnit.MILLISECONDS); picker.computeScroll() }; assertEquals(32, picker.value)
            }; compose.waitForIdle()
        }
        advanceSecond()
        compose.runOnUiThread {
            val picker = nativePickers().single { it.contentDescription == "分" }
            val field = (0 until picker.childCount).map { picker.getChildAt(it) }.filterIsInstance<android.widget.EditText>().single()
            java.io.File(System.getProperty("simo.screenshot.dir"), "subtitle-time-minute-field.json").writeText(org.json.JSONObject()
                .put("value", picker.value).put("text", field.text.toString()).put("visibility", field.visibility)
                .put("alpha", field.alpha).put("textColor", field.currentTextColor).put("textSizePx", field.textSize).toString(2))
            assertEquals("Zero-minute center input must display two digits", "00", field.text.toString())
        }
        capture("subtitle-time-320-max", 2f)
        compose.onNodeWithContentDescription("返回").performTouchInput { click(center) }; compose.waitForIdle()
        assertEquals(31_250L, committed); assertEquals(0, saves)
        compose.runOnIdle { open = true }; compose.waitForIdle(); advanceSecond()
        compose.onNodeWithText("选择").performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
        compose.waitForIdle(); assertEquals(32_250L, committed); assertEquals(1, saves)
    }
    private fun queue(scale: Float, label: String) {
        var open by mutableStateOf(true); var closes = 0
        compose.runOnUiThread { configureHostViewport(compose.activity, scale) }
        compose.setContent { UiHostSurface(compose.activity, scale) { if (open) PlaybackQueueSheet(playback) { open = false; closes++ } } }
        compose.waitForIdle()
        val list = compose.onNodeWithTag("PlaybackQueueList")
        assertTrue("Large text must not consume the entire queue viewport", list.fetchSemanticsNode().size.height >= 100)
        compose.onNodeWithText(playback.queue[0].trackTitle).assertIsDisplayed()
        capture("queue-$label", scale)
        compose.onAllNodesWithContentDescription("调整顺序")[0].performTouchInput { click(center) }; compose.waitForIdle()
        assertEquals(2, compose.onAllNodesWithTag("SimoSheetSurface").fetchSemanticsNodes().size)
        compose.onAllNodesWithTag("SimoSheetScrim")[1].performTouchInput { click(Offset(16f, 16f)) }; compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithTag("SimoSheetSurface").fetchSemanticsNodes().size); assertEquals(0, closes)
        list.performScrollToIndex(11); compose.onNodeWithText(playback.queue[11].trackTitle).assertIsDisplayed()
        compose.onNodeWithText("完成").performTouchInput { click(center) }; compose.waitForIdle(); assertEquals(1, closes)
    }
    private fun nativePickers(): List<NumberPicker> {
        fun scan(view: View): List<NumberPicker> = if (view is NumberPicker) listOf(view) else if (view is ViewGroup) (0 until view.childCount).flatMap { scan(view.getChildAt(it)) } else emptyList()
        return ShadowDialog.getShownDialogs().filter { it.isShowing }.flatMap { scan(it.window!!.decorView) }
    }
    private fun capture(name: String, scale: Float) = compose.runOnIdle { captureHostLayout(compose.activity, "feature-$name", scale, "Actual sheets and native wheel widgets with synthetic data; configuration/dismissal tested. No live service timer, NAS request or real credentials.") }
}
