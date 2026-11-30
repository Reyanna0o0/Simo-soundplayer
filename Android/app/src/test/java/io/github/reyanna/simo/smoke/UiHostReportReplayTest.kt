package io.github.reyanna.simo.smoke

import android.app.Application
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.screens.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostReportReplayTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val fileProviderRoots = FileProviderIsolationRule()

    @Test fun finishedStorySupportsBrowserSwipesReplayAndAllRankingShare() {
        val app = compose.activity.application
        app.deleteDatabase("hibiki.db")
        SimoRepository(app).use { repo ->
            runBlocking {
                repo.awaitReady()
                val source = repo.saveSource(LibrarySource(name = "报告浏览器测试"))
                val now = System.currentTimeMillis(); val day = LocalDate.now().toString()
                repeat(6) { index ->
                    val title = "作品${index + 1} · 深夜陪伴"
                    val work = repo.saveWork(WorkRecord(title = title, sourceId = source, folderPath = "report-replay/$index", folderRelativePath = "$index", circleName = "社团${index + 1}", seiyuuNames = listOf("声优${index + 1}")))
                    val track = repo.saveTrack(TrackRecord(workId = work, fileName = "$index.m4a", filePath = "fixture/$index.m4a", fileType = "m4a"))
                    repo.recordListening(ListeningSessionDelta("replay-$index", now - 100_000, day, ZoneId.systemDefault().id, work, track, title, "音轨", false, 600L + index * 60), now)
                }
                repo.refresh()
            }
            val errors = mutableListOf<String>(); var dismissed = 0
            compose.mainClock.autoAdvance = false
            compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
            compose.setContent { UiHostSurface(compose.activity, 2f) {
                ListeningReportScreen(repo, repo.snapshot(), ReportPeriod.Monthly, { dismissed++ }, { errors += it })
            } }
            compose.waitUntil(10_000) { compose.mainClock.advanceTimeBy(32); compose.onAllNodesWithContentDescription("下一页").fetchSemanticsNodes().isNotEmpty() }
            repeat(3) { compose.onNodeWithContentDescription("下一页").performTouchInput { click(center) }; settle() }
            compose.onNodeWithText("完成").performTouchInput { click(center) }; settle()
            compose.onNodeWithTag("reportBrowserPage0").assertIsDisplayed(); assertEquals(0, dismissed)
            val pager = compose.onNodeWithTag("reportBrowserPager")
            pager.performTouchInput { swipeLeft() }; settle()
            compose.onNodeWithTag("reportBrowserPage1").assertIsDisplayed()
            compose.onNodeWithText("常听作品").assertIsDisplayed()
            pager.performTouchInput { swipeLeft() }; settle()
            compose.onNodeWithTag("reportBrowserPage2").assertIsDisplayed()
            compose.onNodeWithText("常听社团").assertIsDisplayed()
            capture("report-browser-circle-320-max")
            compose.onNodeWithText("声优", useUnmergedTree = true).performTouchInput { click(center) }; settle()
            compose.onNodeWithTag("reportBrowserPage3").assertIsDisplayed()
            compose.onNodeWithText("常听声优").assertIsDisplayed()
            compose.onNodeWithText("生成月度报告").performTouchInput { click(center) }; settle()
            compose.onNodeWithText("01 / 04").assertExists()
            compose.onNodeWithContentDescription("关闭报告").performTouchInput { click(center) }; settle()
            compose.onNodeWithTag("reportBrowserPage3").assertIsDisplayed(); assertEquals(0, dismissed)
            capture("report-browser-replayed-320-max")
            compose.onNodeWithContentDescription("分享报告").performTouchInput { click(center) }; settle()
            compose.waitUntil(15_000) {
                compose.mainClock.advanceTimeBy(32)
                assertTrue("Production browser-share callback failed: $errors", errors.isEmpty())
                shadowOf(compose.activity).peekNextStartedActivity() != null
            }
            val chooser = shadowOf(compose.activity).nextStartedActivity
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            @Suppress("DEPRECATION") val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            @Suppress("DEPRECATION") val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
            val bitmap = app.contentResolver.openInputStream(uri).use(BitmapFactory::decodeStream)
            assertNotNull(bitmap); assertEquals("Browser share uses source 396 pt width at 2x, not 428 pt story", 792, bitmap.width)
            assertTrue("Summary and all three ranking previews make a continuous report", bitmap.height > 2000)
            val artifact = File(requireNotNull(System.getProperty("simo.screenshot.dir")), "report-browser-all-rankings.png")
            artifact.parentFile?.mkdirs()
            artifact.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            File(artifact.parentFile, "report-browser-all-rankings.txt").writeText(
                "Production report browser share export, decoded from the real ACTION_SEND PNG stream. " +
                "Fixed 396 pt canvas rendered at 2x: ${bitmap.width} x ${bitmap.height} px. " +
                "This is not a 320 dp host screenshot; export typography is fixed and does not follow the system font scale. " +
                "Fixture: monthly combined statistics; summary plus works, circles and performers using source preview limits. " +
                "Browser interaction screenshots are the separate report-browser-*-320-max files.\n")
            bitmap.recycle()
            assertTrue(errors.toString(), errors.isEmpty()); assertEquals(0, dismissed)
        }
    }
    private fun settle() { repeat(8) { compose.mainClock.advanceTimeBy(64); compose.waitForIdle() } }
    private fun capture(name: String) = compose.runOnUiThread {
        captureHostLayout(compose.activity, name, 2f, "Actual report browser: story completion, pointer swipes, tab selection and replay; fixture listening data. Export separately uses real share Intent and PNG stream.")
    }
}
