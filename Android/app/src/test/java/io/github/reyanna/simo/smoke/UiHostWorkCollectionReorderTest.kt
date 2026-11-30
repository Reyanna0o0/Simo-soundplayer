package io.github.reyanna.simo.smoke

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.screens.WorkCollection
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
class UiHostWorkCollectionReorderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val original = (1L..3L).map { WorkRecord(id = it, title = "个人作品 $it", sourceId = 1, libraryKind = LibraryKind.PERSONAL) }
    private val commits = mutableListOf<List<Long>>()
    private var enabled by mutableStateOf(true)
    private var rows by mutableStateOf(original)
    private fun show(custom: Boolean) {
        enabled = custom
        compose.runOnUiThread { configureHostViewport(compose.activity, 1f) }
        compose.setContent { UiHostSurface(compose.activity, 1f) {
            WorkCollection(rows, LibrarySnapshot(loading = false, works = rows), personal = true, covers = false,
                imageModel = { null }, onOpen = {}, onMenu = {}, onReorder = { commits += it }, reorderEnabled = enabled)
        } }
        compose.waitForIdle()
    }
    private fun point(id: Long, after: Boolean? = null, trailing: Boolean = false): Offset {
        val parent = compose.onNodeWithTag("workCollectionScroll").fetchSemanticsNode().boundsInRoot
        val card = compose.onNodeWithTag("workCard-$id").fetchSemanticsNode().boundsInRoot
        return Offset(if (trailing) card.right - 8f else card.left + 70f, when (after) { true -> card.bottom - 8f; false -> card.top + 8f; null -> card.center.y }) - parent.topLeft
    }
    @Test fun ordinarySortingAndStationaryLongPressDoNotWriteOrder() {
        show(false)
        compose.onNodeWithTag("mediaWorkOrderingHint").assertDoesNotExist()
        val location = point(1)
        stationaryPress(location)
        assertTrue(commits.isEmpty())
        compose.runOnIdle { enabled = true }; compose.waitForIdle()
        compose.onNodeWithTag("mediaWorkOrderingHint").assertExists()
        val customLocation = point(1)
        stationaryPress(customLocation)
        assertTrue(commits.isEmpty())
    }
    @Test fun hoveringShowsInsertionMarkerWithoutMovingCardsAndDropWritesOnce() {
        show(true)
        val start = point(1); val end = point(3, true, trailing = true)
        val before = compose.onNodeWithTag("workCard-1").fetchSemanticsNode().boundsInRoot
        val grid = compose.onNodeWithTag("workCollectionScroll")
        compose.mainClock.autoAdvance = false
        try {
            grid.performTouchInput { down(start) }
            compose.mainClock.advanceTimeBy(800)
            grid.performTouchInput { advanceEventTime(800); moveTo(end, delayMillis = 350) }
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag("mediaWorkDropMarker").assertIsDisplayed()
            assertEquals(before, compose.onNodeWithTag("workCard-1").fetchSemanticsNode().boundsInRoot)
            assertTrue(commits.isEmpty())
            grid.performTouchInput { up() }; compose.mainClock.advanceTimeByFrame()
        } finally { compose.mainClock.autoAdvance = true }
        compose.waitForIdle()
        assertEquals(listOf(listOf(2L, 3L, 1L)), commits)
    }
    @Test fun cancellingOrChangingTheVisibleSetInvalidatesTheGesture() {
        show(true)
        val start = point(1); val end = point(3, true)
        val grid = compose.onNodeWithTag("workCollectionScroll")
        compose.mainClock.autoAdvance = false
        try {
            grid.performTouchInput { down(start) }
            compose.mainClock.advanceTimeBy(800)
            grid.performTouchInput { advanceEventTime(800); moveTo(end, delayMillis = 350); cancel() }
            compose.mainClock.advanceTimeByFrame()
            assertTrue(commits.isEmpty())
            grid.performTouchInput { down(start) }
            compose.mainClock.advanceTimeBy(800)
            grid.performTouchInput { advanceEventTime(800); moveTo(end, delayMillis = 350) }
            compose.runOnUiThread { rows = rows.dropLast(1) }
            compose.mainClock.advanceTimeByFrame()
            grid.performTouchInput { up() }; compose.mainClock.advanceTimeByFrame()
        } finally { compose.mainClock.autoAdvance = true }
        compose.waitForIdle()
        assertTrue(commits.isEmpty())
    }
    @Test fun customOrderHasAccessibleMoveActions() {
        show(true)
        val actions = compose.onNodeWithTag("workCard-2").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("上移", "下移"), actions.map { it.label })
        compose.runOnIdle { assertTrue(actions.first().action()) }
        assertEquals(listOf(listOf(2L, 1L, 3L)), commits)
        compose.runOnIdle { enabled = false }; compose.waitForIdle()
        assertFalse(compose.onNodeWithTag("workCard-2").fetchSemanticsNode().config.contains(SemanticsActions.CustomActions))
    }
    private fun stationaryPress(point: Offset) {
        val grid = compose.onNodeWithTag("workCollectionScroll")
        compose.mainClock.autoAdvance = false
        try {
            grid.performTouchInput { down(point) }
            compose.mainClock.advanceTimeBy(800)
            grid.performTouchInput { advanceEventTime(800); up() }
            compose.mainClock.advanceTimeByFrame()
        } finally { compose.mainClock.autoAdvance = true }
        compose.waitForIdle()
    }
}
