package io.github.reyanna.simo.smoke

import android.app.Application
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.playback.PlaybackSnapshot
import io.github.reyanna.simo.ui.screens.SubtitleScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, qualifiers = "zh-rCN-w816dp-h393dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostSubtitleLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val cues = (0 until 24).map { SubtitleCue(index = it, text = "第${it + 1}句：夜深了，我们慢慢读完这一段很长的对白。", translatedText = "今夜はゆっくり話しましょう。", status = CueStatus.UNTIMED) }
    private val item = QueueItem(MediaRef.Track(9502), 9501, "阅读测试", "无轴长台本", fileType = "m4a", durationMs = 1_620_000)
    @Test fun normalLandscapeDividerPreservesReadingAnchor() = landscape(1f, "816-normal")
    @Test fun maximumLandscapeDividerPreservesReadingAnchor() = landscape(2f, "816-max")
    @Test @Config(qualifiers = "zh-rCN-w560dp-h320dp-land-mdpi") fun compactLandscapeDividerPreservesReadingAnchor() = landscape(1f, "560-normal")
    @Test @Config(qualifiers = "zh-rCN-w560dp-h320dp-land-mdpi") fun compactMaximumLandscapeDividerPreservesReadingAnchor() = landscape(2f, "560-max")
    @Test fun subtitleBodyGrowsBeyondTheShortControlFontCap() {
        SimoRepository(compose.activity.application).use { repo ->
            runBlocking { repo.awaitReady() }
            var scale by mutableFloatStateOf(1f)
            compose.runOnUiThread { configureHostViewport(compose.activity, 1f) }
            compose.setContent { UiHostSurface(compose.activity, scale) { SubtitleScreen(PlaybackSnapshot(queue = listOf(item)), cues, null, {}, {}, {}, {}, repo, emptyMap(), {}) } }
            compose.waitForIdle()
            fun firstLineHeight(): Float {
                val results = mutableListOf<TextLayoutResult>()
                compose.onNodeWithText(cues[0].text, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(results)) }
                return results.single().let { it.getLineBottom(0) - it.getLineTop(0) }
            }
            val ordinary = firstLineHeight()
            compose.runOnIdle { scale = io.github.reyanna.simo.ui.components.SimoDynamicType.controlMaximumScale }; compose.waitForIdle()
            val capped = firstLineHeight()
            compose.runOnIdle { scale = 2f }; compose.waitForIdle()
            val maximum = firstLineHeight()
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(cues[0].text, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            assertEquals(2f, results.single().layoutInput.density.fontScale, .001f)
            // Font leading/padding need not scale linearly; compare the measured capped layout.
            assertTrue("Body must grow beyond the measured short-control cap: normal=$ordinary capped=$capped maximum=$maximum", maximum > capped * 1.2f)
        }
    }
    private fun landscape(scale: Float, name: String) {
        SimoRepository(compose.activity.application).use { repo ->
            runBlocking { repo.awaitReady() }
            val artwork = compose.activity.assets.open("original/splash-original.png").use(BitmapFactory::decodeStream)
            var closed = 0
            compose.runOnUiThread { configureHostViewport(compose.activity, scale) }
            compose.setContent { UiHostSurface(compose.activity, scale) {
                SubtitleScreen(PlaybackSnapshot(queue = listOf(item)), cues, artwork, { closed++ }, {}, {}, {}, repo, mapOf("subtitle.followPlayback" to "false"), {})
            } }
            compose.waitForIdle()
            compose.onNodeWithTag("subtitleCues").performScrollToIndex(8); compose.waitForIdle()
            val initial = compose.onNodeWithTag("subtitleReaderPane").fetchSemanticsNode().boundsInRoot
            assertTrue(initial.left > 150); assertTrue(initial.width >= 324)
            capture(name, scale)
            val divider = compose.onNodeWithTag("subtitleDivider").assertIsDisplayed()
            divider.performTouchInput { swipe(center, Offset(center.x + 200f, center.y), 450) }; compose.waitForIdle()
            val right = compose.onNodeWithTag("subtitleReaderPane").fetchSemanticsNode().boundsInRoot
            assertTrue("Right drag grows the artwork", right.left > initial.left)
            assertTrue("Text remains at least 324dp wide", right.width >= 323.5f)
            compose.onNodeWithText(cues[8].text).assertIsDisplayed(); compose.onNodeWithText(cues[0].text).assertDoesNotExist()
            capture("$name-right", scale)
            divider.performTouchInput { swipe(center, Offset(center.x - 200f, center.y), 450) }; compose.waitForIdle()
            val left = compose.onNodeWithTag("subtitleReaderPane").fetchSemanticsNode().boundsInRoot
            assertTrue("Left drag gives text more room", left.left < right.left)
            assertTrue(left.left >= 59.5f)
            compose.onNodeWithText(cues[8].text).assertIsDisplayed()
            capture("$name-left", scale)
            compose.onNodeWithContentDescription("返回").assertIsDisplayed().performTouchInput { click(center) }
            assertEquals(1, closed)
        }
    }
    private fun capture(name: String, scale: Float) = compose.runOnIdle { captureHostLayout(compose.activity, "subtitle-landscape-$name", scale, "Actual reader with untimed fixture; divider pointer drags preserve current paragraph, enforce readable column, and keep Back reachable. Not playback/device validation.") }
}
