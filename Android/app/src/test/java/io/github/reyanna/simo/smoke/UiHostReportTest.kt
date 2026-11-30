package io.github.reyanna.simo.smoke

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.screens.ListeningReportScreen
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
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostReportTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun maximumRankingRemembersPositionAndDismissesOnlyNestedPeriodPicker() = report("320-max")
    @Test @Config(qualifiers = "zh-rCN-w844dp-h390dp-land-mdpi") fun landscapeRankingKeepsBackReachableAndRetainsReportPage() = report("landscape-max")
    private fun report(name: String) {
        val app = compose.activity.application
        app.deleteDatabase("hibiki.db")
        SimoRepository(app).use { repo ->
            runBlocking {
                repo.awaitReady(); val source = repo.saveSource(LibrarySource(name = "排行样本"))
                val now = System.currentTimeMillis(); val day = LocalDate.now().toString(); val zone = ZoneId.systemDefault().id
                repeat(20) { index ->
                    val title = "第${index + 1}部 · 夜晚的陪伴与很长的作品名"
                    val work = repo.saveWork(WorkRecord(title = title, sourceId = source, folderPath = "report/$index", folderRelativePath = "$index"))
                    val track = repo.saveTrack(TrackRecord(workId = work, fileName = "$index.m4a", filePath = "fixture/$index.m4a", fileType = "m4a"))
                    repo.recordListening(ListeningSessionDelta("fixture-$index", now - 100_000, day, zone, work, track, title, "测试音轨", false, (2000 - index * 50).toLong()), now)
                }; repo.refresh()
            }
            val errors = mutableListOf<String>(); var dismissed = 0
            compose.mainClock.autoAdvance = false
            compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
            compose.setContent { UiHostSurface(compose.activity, 2f) { ListeningReportScreen(repo, repo.snapshot(), ReportPeriod.Monthly, { dismissed++ }, { errors += it }) } }
            compose.waitUntil(10_000) {
                compose.mainClock.advanceTimeBy(32)
                compose.onAllNodesWithContentDescription("下一页").fetchSemanticsNodes().isNotEmpty()
            }
            repeat(2) {
                val next = compose.onNodeWithContentDescription("下一页")
                if (name.startsWith("landscape")) reveal(next, compose.onRoot())
                next.performTouchInput { click(center) }; settle()
            }
            compose.onNodeWithText("03 / 04").assertExists()
            compose.onNodeWithTag("reportOpenRanking").also { if (name.startsWith("landscape")) reveal(it, compose.onRoot()) }.performTouchInput { click(center) }; settle()
            compose.onNodeWithTag("reportRankingOverlay").assertIsDisplayed()
            assertEquals("Ranking is an in-page overlay, not a Dialog", 0, compose.onAllNodesWithTag("SimoSheetSurface").fetchSemanticsNodes().size)
            reveal(compose.onNodeWithTag("reportRankingPeriod"), compose.onNodeWithTag("reportRankingList"))
            compose.onNodeWithTag("reportRankingPeriod").performTouchInput { click(center) }; settle()
            compose.runOnUiThread { captureHostLayout(compose.activity, "report-period-after-touch-$name", 2f, "Actual period-control pointer dispatch before asserting nested sheet; manual frame clock stepped between platform layout passes.") }
            compose.onNodeWithTag("SimoSheetSurface").assertExists()
            compose.runOnUiThread { captureHostLayout(compose.activity, "report-period-$name", 2f, "Actual report ranking period sheet over in-page ranking; fixture listening data, manual frame clock.") }
            compose.onNodeWithTag("SimoSheetScrim").performTouchInput { click(Offset(12f, 12f)) }; settle()
            compose.onNodeWithTag("SimoSheetSurface").assertDoesNotExist(); compose.onNodeWithTag("reportRankingOverlay").assertIsDisplayed()
            reveal(compose.onNodeWithText("全部", useUnmergedTree = true), compose.onNodeWithTag("reportRankingList"), upward = false)
            compose.onNodeWithText("全部", useUnmergedTree = true).performTouchInput { click(center) }; settle()
            val list = compose.onNodeWithTag("reportRankingList")
            list.performScrollToIndex(10); settle()
            val oldPosition = compose.onNodeWithTag("reportRankingRow9").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
            compose.runOnUiThread { captureHostLayout(compose.activity, "report-ranking-$name", 2f, "Actual in-page ranking with scrollable large-font content and fixed Back; no export/share invoked.") }
            compose.onNodeWithTag("reportRankingBack").assertIsDisplayed().performTouchInput { click(center) }; settle()
            compose.onNodeWithTag("reportRankingOverlay").assertDoesNotExist(); compose.onNodeWithText("03 / 04").assertExists(); assertEquals(0, dismissed)
            compose.onNodeWithTag("reportOpenRanking").also { if (name.startsWith("landscape")) reveal(it, compose.onRoot()) }.performTouchInput { click(center) }; settle()
            val newPosition = compose.onNodeWithTag("reportRankingRow9").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
            assertEquals("Reopening the same ranking preserves scroll position", oldPosition, newPosition, 1f)
            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }; settle()
            compose.onNodeWithTag("reportRankingOverlay").assertDoesNotExist(); assertEquals(0, dismissed)
            assertTrue(errors.toString(), errors.isEmpty())
        }
    }
    private fun reveal(target: SemanticsNodeInteraction, viewport: SemanticsNodeInteraction, upward: Boolean = true) {
        // performScrollTo waits for animated ScrollBy to complete. With this report's
        // manual clock that can deadlock; pointer swipes + bounded frame steps exercise
        // the same user scroll path without waiting for a future unadvanced frame.
        repeat(12) {
            val bounds = target.fetchSemanticsNode().boundsInRoot
            val visible = viewport.fetchSemanticsNode().boundsInRoot
            if (target.isDisplayed() && bounds.height > 12f && bounds.center.y in (visible.top + 6)..(visible.bottom - 6)) return
            val unclipped = target.getUnclippedBoundsInRoot()
            val viewportBounds = viewport.getUnclippedBoundsInRoot()
            val scrollUp = when {
                unclipped.top < viewportBounds.top -> false
                unclipped.bottom > viewportBounds.bottom -> true
                else -> upward
            }
            viewport.performTouchInput {
                if (scrollUp) swipe(Offset(width * .55f, height * .8f), Offset(width * .55f, height * .2f), 300)
                else swipe(Offset(width * .55f, height * .2f), Offset(width * .55f, height * .8f), 300)
            }
            settle()
        }
        target.assertIsDisplayed()
    }
    private fun settle() {
        // Choreographer/layout work runs on the Android looper between Compose frames.
        repeat(8) { compose.mainClock.advanceTimeBy(64); compose.waitForIdle() }
    }
}
