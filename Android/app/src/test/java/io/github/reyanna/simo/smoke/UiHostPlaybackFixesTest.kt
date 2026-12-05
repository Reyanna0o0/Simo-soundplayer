package io.github.reyanna.simo.smoke

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.playback.*
import io.github.reyanna.simo.ui.ClipTimeControls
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
class UiHostPlaybackFixesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun independentBoundaryButtonsRemainUsableAtMaximumTextSize() = checkBoundaryButtons(2f, "max")
    @Test fun narrowPhoneButtonsKeepTheirLabelsOnOneLine() = checkBoundaryButtons(1f, "normal")
    private fun checkBoundaryButtons(scale: Float, label: String) {
        var range by mutableStateOf(ClipRange(1000, 3000))
        compose.runOnUiThread { configureHostViewport(compose.activity, scale) }
        compose.setContent { UiHostSurface(compose.activity, scale) {
            Column(Modifier.verticalScroll(rememberScrollState())) { ClipTimeControls(range, 4000, true, {}) { range = it } }
        } }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText("−0.5s") and hasAnyAncestor(hasTestTag("clipNudge-start--500")), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        assertEquals(1, layouts.single().lineCount)
        compose.onNodeWithTag("clipNudge-start--100").performScrollTo().performClick()
        compose.onNodeWithTag("clipNudge-end-500").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(ClipRange(900, 3500), range) }
        compose.onNodeWithTag("clipNudge-end-500").performClick()
        compose.onNodeWithTag("clipNudge-end-100").assertIsNotEnabled()
        compose.runOnIdle { captureHostLayout(compose.activity, "clip-nudges-320-$label", scale, "Actual clip endpoint controls at narrow phone width; host rendering, not device audio.") }
        repeat(2) { compose.onNodeWithTag("clipNudge-start--500").performScrollTo().performClick() }
        compose.onNodeWithTag("clipNudge-start--100").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(ClipRange(0, 4000), range) }
    }
    @Test @Config(qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi")
    fun resumedCompactSubtitleKeepsTranslationAcrossGapsAndTail() {
        var position by mutableStateOf(6500L)
        val item = QueueItem(MediaRef.Track(1), 1, "测试", "音轨", fileType = "wav", durationMs = 12000)
        val cues = listOf(SubtitleCue(startMs = 2000, endMs = 4000, text = "first", translatedText = "第一句译文"),
                          SubtitleCue(index = 1, startMs = 8000, endMs = 11000, text = "second", translatedText = "第二句译文"))
        compose.runOnUiThread { configureHostViewport(compose.activity, 1f) }
        compose.setContent { UiHostSurface(compose.activity, 1f) {
            PlayerScreen(PlaybackSnapshot(queue = listOf(item), index = 0, positionMs = position, durationMs = 12000), null, cues, null, null,
                PlayerActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}), settings = mapOf("subtitle.fullScreen.showOriginal" to "false"))
        } }
        compose.onNodeWithText("第一句译文").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { captureHostLayout(compose.activity, "resume-compact-subtitle-gap", 1f, "Actual compact player in a subtitle gap, translation-only setting. Host rendering, not device playback.") }
        compose.onNodeWithText("first").assertDoesNotExist()
        compose.runOnIdle { position = 9500 }; compose.onNodeWithText("第二句译文").assertExists()
        compose.runOnIdle { position = 12000 }; compose.onNodeWithText("第二句译文").assertExists()
        compose.runOnIdle { position = 500 }; compose.onNodeWithText("第一句译文").assertExists()
    }
}
