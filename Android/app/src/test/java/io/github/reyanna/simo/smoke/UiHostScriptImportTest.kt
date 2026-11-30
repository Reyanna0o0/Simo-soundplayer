package io.github.reyanna.simo.smoke

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.playback.PlaybackSnapshot
import io.github.reyanna.simo.ui.FeatureDestination
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.screens.ReportPeriod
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostScriptImportTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun narrowPreviewKeepsImportAndCancelReachable() = preview("320-max")
    @Test @Config(qualifiers = "zh-rCN-w844dp-h390dp-land-mdpi") fun landscapePreviewKeepsMappingAndImportReachable() = preview("landscape-max")
    private fun preview(name: String) {
        val app = compose.activity.application
        app.deleteDatabase("hibiki.db")
        SimoRepository(app).use { repo ->
            val (work, track) = runBlocking {
                repo.awaitReady(); val source = repo.saveSource(LibrarySource(name = "台本样本"))
                val work = repo.saveWork(WorkRecord(title = "预览与导入测试", sourceId = source))
                work to repo.saveTrack(TrackRecord(workId = work, fileName = "01.m4a", filePath = "fixture/01.m4a", relativePath = "01.m4a", fileType = "m4a", durationMs = 60_000))
            }
            val file = File(app.cacheDir, "01.txt").apply { writeText((1..20).joinToString("\n\n") { "第${it}句：这是一段没有时间轴的台本正文。" }) }
            var open by mutableStateOf(true); val errors = mutableListOf<String>()
            compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
            compose.setContent { UiHostSurface(compose.activity, 2f) {
                if (open) SimoSheet({ open = false }) {
                    FeatureDestination("scriptImport", repo, repo.snapshot(), PlaybackSnapshot(), null, work, 0, null, emptyList(), 0, 0, ReportPeriod.Monthly,
                        { open = false }, {}, {}, { errors += it }, { null }, {})
                }
            } }
            compose.onNodeWithText("选择文件").performTouchInput { click(center) }; compose.waitForIdle()
            compose.runOnUiThread {
                val shadow = shadowOf(compose.activity)
                val launch = requireNotNull(shadow.nextStartedActivityForResult)
                shadow.receiveResult(launch.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("预览完整台本").fetchSemanticsNodes().isNotEmpty() || errors.isNotEmpty() }
            assertTrue(errors.toString(), errors.isEmpty())
            compose.onNodeWithText("预览完整台本").performScrollTo().performTouchInput { click(center) }; compose.waitForIdle()
            compose.onNodeWithContentDescription("收起预览").assertIsDisplayed()
            compose.onNodeWithText("导入").assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithText("取消").assertIsDisplayed()
            compose.runOnIdle { captureHostLayout(compose.activity, "script-import-preview-$name", 2f, "Actual file import callback with local TXT fixture, source/track mapping and embedded preview; Android picker UI itself is not exercised.") }
            compose.onNodeWithContentDescription("收起预览").performTouchInput { click(center) }; compose.waitForIdle()
            compose.onNodeWithContentDescription("收起预览").assertDoesNotExist()
            compose.onNodeWithText("导入").performTouchInput { click(center) }
            compose.waitUntil(10_000) { !open || errors.isNotEmpty() }; assertTrue(errors.toString(), errors.isEmpty())
            assertFalse(open)
            val imported = runBlocking { repo.activeSubtitleCues(track) }
            assertEquals(20, imported.size); assertTrue(imported.all { !it.hasTiming })
        }
    }
}
