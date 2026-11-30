package io.github.reyanna.simo.smoke

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import io.github.reyanna.simo.ui.PdfReadingAnchor
import io.github.reyanna.simo.ui.ZoomablePdfPages
import io.github.reyanna.simo.ui.components.SimoText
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
class UiHostPdfReadingTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun zoomPanAndPageSpacePositionSurviveClosingAndReopeningAtMaximumFont() {
        var shown by mutableStateOf(true)
        var position = PdfReadingAnchor(page = 0, fraction = .25f)
        compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
        compose.setContent { UiHostSurface(compose.activity, 2f) {
            if (shown) ZoomablePdfPages(listOf(3f, 1.4f), position, Modifier.fillMaxSize(), { position = it }) { page, _ ->
                Column(Modifier.fillMaxSize().background(Color.White)) { repeat(30) { index ->
                    SimoText("${page + 1} / $index · PDF 页面定位测试", Modifier.fillMaxWidth().padding(6.dp))
                } }
            }
        } }
        compose.waitForIdle()
        assertEquals(.25f, position.fraction, .01f)
        compose.onNodeWithTag("PdfViewport").performTouchInput {
            val c = center
            down(0, Offset(c.x - 35f, c.y)); down(1, Offset(c.x + 35f, c.y))
            repeat(8) { step -> advanceEventTime(32); moveTo(0, Offset(c.x - 35f - (step + 1) * 5f, c.y)); moveTo(1, Offset(c.x + 35f + (step + 1) * 5f, c.y)) }
            up(0); up(1)
        }
        compose.waitForIdle(); assertTrue("Pinch must enlarge the document", position.zoom > 1.3f)
        compose.onNodeWithTag("PdfViewport").performTouchInput { swipeUp(durationMillis = 400) }
        compose.onNodeWithTag("PdfViewport").performTouchInput { swipeLeft(durationMillis = 400) }
        compose.waitForIdle()
        assertTrue(position.fraction > .25f); assertTrue(position.horizontal > 0f)
        val saved = PdfReadingAnchor.decode(position.encode())
        compose.runOnIdle { captureHostLayout(compose.activity, "pdf-zoom-position-320-max", 2f, "Real PDF viewport gestures with synthetic page content; page-space zoom and pan restore. PDF rasterization and device PDF behavior not certified by this fixture."); shown = false }
        compose.waitForIdle(); compose.runOnIdle { shown = true }; compose.waitForIdle()
        assertEquals(saved.page, position.page); assertEquals(saved.fraction, position.fraction, .01f)
        assertEquals(saved.horizontal, position.horizontal, .01f); assertEquals(saved.zoom, position.zoom, .001f)
        val reset = compose.onNodeWithTag("PdfReader").fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == "适合宽度" }
        compose.runOnIdle { assertTrue(reset.action()) }; compose.waitForIdle()
        assertEquals(1f, position.zoom, .001f); assertEquals(0f, position.horizontal, .01f)
    }
    @Test fun invalidStoredAnchorFallsBackAndLegacyPageSurvivesMigration() {
        assertEquals(PdfReadingAnchor(page = 4), PdfReadingAnchor.decode("not-json", 4))
        val decoded = PdfReadingAnchor.decode("{\"page\":-8,\"fraction\":2,\"horizontal\":-9,\"zoom\":99}")
        assertEquals(PdfReadingAnchor(0, 1f, 0f, 6f), decoded)
    }
    @Test fun resizingTheViewportKeepsThePageSpaceAnchorAndNeverPublishesTransientGeometry() {
        var viewport by mutableStateOf(300.dp)
        val initial = PdfReadingAnchor(page = 0, fraction = .4f, horizontal = .2f, zoom = 2f)
        val positions = mutableListOf<PdfReadingAnchor>()
        compose.setContent { UiHostSurface(compose.activity, 1f) {
            Box(Modifier.fillMaxSize()) {
                ZoomablePdfPages(listOf(3f, 1.4f), initial, Modifier.width(viewport).fillMaxHeight(), { positions += it }) { _, _ -> }
            }
        } }
        compose.waitForIdle()
        assertTrue(positions.isNotEmpty())
        assertEquals(.4f, positions.last().fraction, .01f)
        assertEquals(.2f, positions.last().horizontal, .01f)
        compose.runOnIdle { positions.clear(); viewport = 220.dp }
        compose.waitForIdle()
        compose.runOnIdle { viewport = 300.dp }
        compose.waitForIdle()
        assertTrue("Resized view must publish its restored anchor", positions.isNotEmpty())
        positions.forEach { saved ->
            assertEquals(initial.page, saved.page)
            assertEquals("Viewport remeasurement must not overwrite the old page-space fraction", initial.fraction, saved.fraction, .01f)
            assertEquals(initial.horizontal, saved.horizontal, .01f)
            assertEquals(initial.zoom, saved.zoom, .001f)
        }
    }
}
