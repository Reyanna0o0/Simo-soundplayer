package io.github.reyanna.simo.smoke

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.playback.PlaybackSnapshot
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.screens.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostSubtitlePipTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun narrowMaximumFontKeepsPreviewAndEverySettingReachable() = settings(2f, "320-max")
    @Test @Config(qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi") fun ordinaryFontUsesTheSamePreviewSettingsAndStartRequest() = settings(1f, "411-normal")
    @Test @Config(qualifiers = "zh-rCN-w844dp-h390dp-land-mdpi") fun landscapeMaximumFontScrollsSettingsWithoutLosingPreview() = settings(2f, "landscape-max")

    @Test fun loadingFailureAndEmptyStatesNeverShowThePreviousTrackSubtitle() {
        var loading by mutableStateOf(true)
        var failure by mutableStateOf<String?>(null)
        var cues by mutableStateOf(listOf(SubtitleCue(0, 0, 1000, "不可泄露的旧曲目字幕", identity = "old")))
        compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
        compose.setContent { UiHostSurface(compose.activity, 2f) {
            SubtitlePipContent(PlaybackSnapshot(positionMs = 100), cues, null, SubtitlePipPreferences(),
                Modifier.fillMaxSize(), cueLoading = loading, cueError = failure)
        } }
        compose.onNodeWithContentDescription("正在读取字幕…", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("不可泄露的旧曲目字幕", substring = true).assertDoesNotExist()
        capture("subtitle-pip-status-loading", 2f)
        compose.runOnIdle { loading = false; failure = "fixture subtitle read failure" }
        compose.onNodeWithContentDescription("字幕暂不可用\n请回 App 查看字幕状态", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("不可泄露的旧曲目字幕", substring = true).assertDoesNotExist()
        capture("subtitle-pip-status-error", 2f)
        compose.runOnIdle { cues = emptyList(); failure = null }
        compose.onNodeWithContentDescription("当前曲目没有可显示的字幕", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("字幕暂不可用", substring = true).assertDoesNotExist()
        capture("subtitle-pip-status-empty", 2f)
    }

    private fun settings(scale: Float, name: String) {
        var stored by mutableStateOf<Map<String, String>>(emptyMap())
        var started: SubtitlePipPreferences? = null
        val cues = listOf(
            SubtitleCue(0, 0, 900, "上一句", "Previous sentence", identity = "previous"),
            SubtitleCue(1, 1000, 3000, "今晚也慢慢听完这句话。", "Take your time listening tonight.", identity = "current"),
            SubtitleCue(2, 3000, 5000, "下一句", "Next sentence", identity = "next"))
        val state = PlaybackSnapshot(queue = listOf(QueueItem(MediaRef.Track(10), 1, "字幕作品", "当前音轨", fileType = "m4a")), positionMs = 1500)
        compose.runOnUiThread { configureHostViewport(compose.activity, scale) }
        compose.setContent { UiHostSurface(compose.activity, scale) {
            SimoSheet({}, detent = SimoSheetDetent.Large) {
                SimoSheetHeader("字幕浮窗", {})
                SubtitlePipSettingsPanel(state, cues, null, stored, { key, value -> stored = stored + (key to value) }, { started = it })
            }
        } }
        compose.waitForIdle()
        compose.onNodeWithTag("subtitlePipPreview").assertIsDisplayed()
        compose.onNodeWithContentDescription("字幕 · 双语", substring = true).assertIsDisplayed()
        capture("subtitle-pip-$name-initial", scale)
        compose.onNodeWithText("仅译文").performScrollTo().performTouchInput { click(center) }
        compose.onNodeWithContentDescription("字幕 · 仅译文", substring = true).assertIsDisplayed()
        val slider = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        slider.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(38f)) }
        compose.waitForIdle()
        assertEquals(38, SubtitlePipPreferences.fromSettings(stored).fontSize)
        compose.onNodeWithText("纯色").performScrollTo().performTouchInput { click(center) }
        compose.onNodeWithText("浅色").performScrollTo().performTouchInput { click(center) }
        compose.onNodeWithText("大").performScrollTo().performTouchInput { click(center) }
        compose.waitForIdle()
        compose.onNodeWithTag("subtitlePipPreview").assertIsDisplayed()
        val preview = compose.onNodeWithContentDescription("字幕 · 仅译文", substring = true).fetchSemanticsNode().size
        assertEquals(1.5f, preview.width.toFloat() / preview.height, .03f)
        capture("subtitle-pip-$name-configured", scale)
        val start = compose.onNodeWithText("开启字幕浮窗").performScrollTo().assertIsDisplayed()
        start.performTouchInput { click(center) }; compose.waitForIdle()
        assertEquals(SubtitlePipPreferences(mode = "translation", fontSize = 38, theme = "white", background = "solid", layout = "large"), started)
        assertEquals(720, started?.requestWidth); assertEquals(480, started?.requestHeight)
        assertEquals("translation", SubtitlePipPreferences.fromSettings(stored).mode)
        capture("subtitle-pip-$name-start", scale)
    }
    private fun capture(name: String, scale: Float) = compose.runOnIdle {
        captureHostLayout(compose.activity, name, scale, "Actual subtitle PiP settings and fixed preview; configuration persisted through callbacks. No system PiP window, media service or device was exercised.")
    }
}
