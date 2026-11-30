package io.github.reyanna.simo.smoke

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.reyanna.simo.data.SimoRepository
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostReportLoadFailureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun loadFailureShowsRetryAndRetryLoadsTheRequestedReport() {
        val app = compose.activity.application
        app.deleteDatabase("hibiki.db")
        SimoRepository(app).use { repository ->
            runBlocking { repository.awaitReady() }
            var attempts = 0
            val unexpectedErrors = mutableListOf<String>()
            compose.mainClock.autoAdvance = false
            compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
            compose.setContent { UiHostSurface(compose.activity, 2f) {
                ListeningReportScreen(repository, repository.snapshot(), ReportPeriod.Monthly, {}, { unexpectedErrors += it }, loadStatistics = { query ->
                    attempts++
                    if (attempts == 1) error("一次性读取失败")
                    repository.statistics(query)
                })
            } }
            compose.waitUntil(10_000) {
                compose.mainClock.advanceTimeBy(32)
                compose.onAllNodesWithTag("reportReadRetry").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("报告读取失败").assertExists()
            compose.onNodeWithText("一次性读取失败").assertExists()
            compose.onNodeWithTag("reportReadRetry").performScrollTo()
            repeat(4) { compose.mainClock.advanceTimeBy(32); compose.waitForIdle() }
            compose.onNodeWithTag("reportReadRetry").assertIsDisplayed().performTouchInput { click(center) }
            repeat(4) { compose.mainClock.advanceTimeBy(32); compose.waitForIdle() }
            assertEquals("The visible retry button must start a second load", 2, attempts)
            compose.waitUntil(10_000) {
                compose.mainClock.advanceTimeBy(32)
                attempts == 2 && compose.onAllNodesWithContentDescription("下一页").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("reportReadFailure").assertDoesNotExist()
            assertTrue(unexpectedErrors.toString(), unexpectedErrors.isEmpty())
        }
    }
}
