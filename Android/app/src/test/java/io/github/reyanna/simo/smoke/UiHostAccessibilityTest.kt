package io.github.reyanna.simo.smoke

import android.app.Application
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.WindowCompat
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.playback.PlaybackSnapshot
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
@Config(sdk = [29], application = Application::class, qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostAccessibilityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val work = WorkRecord(id = 9101, title = "夜雨书房 · 给今天疲惫的你一段长长的陪伴", sourceId = 1)
    private val item = QueueItem(MediaRef.Track(9102), work.id, work.title, "03 · 放下手边的事情，慢慢听到最后一句晚安", fileType = "m4a", durationMs = 1_620_000)
    private val playback = PlaybackSnapshot(queue = listOf(item), playing = true, positionMs = 31_000, durationMs = 1_620_000)

    @Test fun regularFontPreservesOrdinaryPhoneControls() = matrix(1f, "411-regular")
    @Test fun largerFontPreservesOrdinaryPhoneControls() = matrix(1.3f, "411-large")
    @Test fun maximumFontKeepsControlsReachable() = matrix(2f, "411-max")
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi") fun narrowMaximumFontKeepsControlsReachable() = matrix(2f, "320-max")
    @Test @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi") fun landscapeMaximumFontKeepsControlsReachable() = matrix(2f, "landscape-max")

    private fun matrix(scale: Float, variant: String) {
        val counts = IntArray(10); var scene by mutableStateOf("player")
        val image = compose.activity.assets.open("original/splash-original.png").use(BitmapFactory::decodeStream)
        val actions = PlayerActions({ counts[0]++ }, { counts[1]++ }, { counts[2]++ }, { counts[3]++ }, { counts[4]++ }, { counts[5]++ }, { counts[6]++ }, { counts[7]++ }, { counts[8]++ }, { counts[9]++ })
        compose.runOnUiThread { configureHostViewport(compose.activity, scale) }
        compose.setContent { UiHostSurface(compose.activity, scale) {
            when (scene) {
                "player" -> PlayerScreen(playback, work, listOf(SubtitleCue(0, 0, 1_620_000, "这是保持正常放大的字幕正文。\n下一行不会跟随按钮字号上限缩小。")), image, null, actions)
                "mini" -> Box(Modifier.fillMaxSize()) { MiniPlayer(playback, image, { counts[0]++ }, { counts[3]++ }) }
                else -> StatisticsScreen(LibrarySnapshot(loading = false), {}, {}, {}, {},
                    StatisticsSnapshot(totalSeconds = 987_654_321, workCount = 1234, listeningDays = 12345, longestStreak = 999, currentStreak = 365))
            }
        } }
        compose.waitForIdle()
        val options = (0..5).map { compose.onNodeWithTag("playerOption$it") }
        val dimensions = compose.runOnUiThread { compose.activity.window.decorView.let { it.width to it.height } }
        capture("player-initial-$variant", scale)
        options.forEach { it.performScrollTo(); it.assertIsDisplayed(); assertHostTouchTarget(it, dimensions.first, dimensions.second) }
        val nodes = options.map { it.fetchSemanticsNode() }
        for (a in nodes.indices) for (b in a + 1 until nodes.size) {
            val x = nodes[a].boundsInRoot; val y = nodes[b].boundsInRoot
            assertFalse("Independent option touch regions must not overlap", x.overlaps(y))
        }
        // Click actual coordinate hit regions, checking that each routed action occurs once.
        for (index in listOf(0, 1, 2, 4, 5)) options[index].performScrollTo().performTouchInput { click(center) }
        assertEquals(1, counts[3]); assertEquals(1, counts[4]); assertEquals(1, counts[5])
        assertEquals(1, counts[6]); assertEquals(1, counts[7])
        capture("player-$variant", scale)
        compose.runOnIdle { scene = "mini" }; compose.waitForIdle()
        compose.onNodeWithContentDescription("当前播放队列").assertIsDisplayed().performTouchInput { click(center) }
        assertEquals(2, counts[3]); capture("mini-$variant", scale)
        compose.runOnIdle { scene = "statistics" }; compose.waitForIdle()
        // The reorderable statistics module merges child semantics for its long press.
        // Inspect the real header layout and scroll to it, as a user does on a small screen.
        compose.onNodeWithTag("statisticsSummaryHeader", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        capture("statistics-$variant", scale)
    }
    private fun capture(name: String, scale: Float) = compose.runOnIdle { captureHostLayout(compose.activity, "adaptive-$name", scale, "Actual player/mini/statistics composables with synthetic content; touch dispatch verified for player actions and mini queue.") }
}
