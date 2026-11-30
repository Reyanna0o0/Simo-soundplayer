package io.github.reyanna.simo.smoke

import android.app.Application
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.playback.PlaybackRuntime
import io.github.reyanna.simo.playback.PlaybackSnapshot
import io.github.reyanna.simo.ui.AttachmentScreen
import io.github.reyanna.simo.ui.components.SimoSheet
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostAttachmentVideoTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val fileProviderRoots = FileProviderIsolationRule()
    @Test fun videoAttachmentHasPreviewRetryAndExportAtMaximumFontWithoutReplacingFormalQueue() {
        val app = compose.activity.application; app.deleteDatabase("hibiki.db")
        SimoRepository(app).use { repository ->
            val attachment = runBlocking {
                repository.awaitReady()
                val source = repository.saveSource(LibrarySource(name = "测试来源"))
                val work = repository.saveWork(WorkRecord(title = "作品", sourceId = source))
                repository.ownedAsset("Video/附件.mp4").apply { parentFile?.mkdirs(); writeText("video fixture; codec is not tested by this UI scenario") }
                repository.saveAttachment(AttachmentRecord(workId = work, relativePath = "附件.mp4", kind = "video", assetRelativePath = "Video/附件.mp4"))
            }
            val queue = PlaybackSnapshot(queue = listOf(QueueItem(MediaRef.Track(77), 66, "正式队列", "仍停在原音轨", fileType = "m4a")), positionMs = 4567)
            val previous = PlaybackRuntime.mutableState.value
            PlaybackRuntime.mutableState.value = queue
            val errors = mutableListOf<String>(); var open by mutableStateOf(true)
            compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
            compose.setContent { UiHostSurface(compose.activity, 2f) {
                if (open) SimoSheet({ open = false }) { AttachmentScreen(repository, repository.snapshot(), attachment, { open = false }, errors::add) }
            } }
            try {
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("attachmentVideoPreview").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("无法在 App 中预览这个文件。可通过导出按钮保存。").assertDoesNotExist()
                compose.onNodeWithText("系统无法播放这个视频").assertExists()
                compose.onNodeWithText("重试").performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
                compose.onNodeWithText("导出").assertIsDisplayed().assertIsEnabled()
                compose.runOnIdle { captureHostLayout(compose.activity, "attachment-video-320-max-retry", 2f,
                    "Actual AttachmentScreen routes video into its own preview. Runtime service deliberately absent: visible ownership-denial/retry/export/back tested; no codec, fullscreen surface or audio-route device claim.") }
                compose.onNodeWithContentDescription("返回").performTouchInput { click(center) }
                compose.waitForIdle()
                assertFalse(open); assertEquals(queue, PlaybackRuntime.mutableState.value); assertTrue(errors.toString(), errors.isEmpty())
            } finally {
                compose.runOnIdle { open = false }; compose.waitForIdle(); PlaybackRuntime.mutableState.value = previous
                repository.ownedAsset("Video/附件.mp4").delete()
            }
        }
    }

    @Test fun specialRtfWarnsAndOpensACompleteLocalCopyWithoutChangingItsAttachment() {
        val app = compose.activity.application; app.deleteDatabase("hibiki.db")
        SimoRepository(app).use { repository ->
            val original = "{\\rtf1 Readable text{\\object{\\*\\objdata 010203}}}".toByteArray()
            val attachment = runBlocking {
                repository.awaitReady()
                val source = repository.saveSource(LibrarySource(name = "测试来源"))
                val work = repository.saveWork(WorkRecord(title = "作品", sourceId = source))
                repository.ownedAsset("Documents/特殊文档.rtf").apply { parentFile?.mkdirs(); writeBytes(original) }
                repository.saveAttachment(AttachmentRecord(workId = work, relativePath = "特殊文档.rtf", kind = "document", assetRelativePath = "Documents/特殊文档.rtf"))
            }
            val errors = mutableListOf<String>(); var open by mutableStateOf(true)
            compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
            compose.setContent { UiHostSurface(compose.activity, 2f) { if (open) SimoSheet({ open = false }) {
                AttachmentScreen(repository, repository.snapshot(), attachment, { open = false }, errors::add)
            } } }
            try {
                compose.waitUntil(10_000) { compose.onAllNodesWithText("用本机应用查看完整文件").fetchSemanticsNodes().isNotEmpty() || errors.isNotEmpty() }
                compose.onNodeWithText(io.github.reyanna.simo.ui.RtfDocument.specialContentWarning).assertIsDisplayed()
                compose.onNodeWithText("用本机应用查看完整文件").assertIsDisplayed().performTouchInput { click(center) }
                var intent: Intent? = null
                compose.waitUntil(10_000) { intent = shadowOf(compose.activity).nextStartedActivity; intent != null || errors.isNotEmpty() }
                assertTrue(errors.toString(), errors.isEmpty())
                assertEquals(Intent.ACTION_VIEW, intent!!.action); assertEquals("application/rtf", intent!!.type)
                assertEquals("content", intent!!.data!!.scheme); assertTrue(intent!!.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
                assertArrayEquals(original, app.contentResolver.openInputStream(intent!!.data!!)!!.use { it.readBytes() })
                assertArrayEquals(original, repository.ownedAsset("Documents/特殊文档.rtf").readBytes())
                val copy = java.io.File(app.cacheDir, "exports").walkTopDown().first { it.isFile && it.name == "特殊文档.rtf" }
                assertArrayEquals(original, copy.readBytes()); assertEquals(1, repository.snapshot().attachments.size)
            } finally { compose.runOnIdle { open = false }; compose.waitForIdle(); repository.ownedAsset("Documents/特殊文档.rtf").delete() }
        }
    }
}
