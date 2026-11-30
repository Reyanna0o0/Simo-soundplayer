package io.github.reyanna.simo.smoke

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.ClipData
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.components.*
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
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostLocalImportTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test @Config(qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi")
    fun ordinaryCollectionPreviewCommitsOnlyAfterConfirmation() = import(1f, "411-normal", personal = false, cancel = false)

    @Test fun maximumFontNestedCreatorCancelAndSavePreserveImportDraft() = import(2f, "320-max", personal = true, cancel = false)

    @Test fun cancelPreparedSelectionLeavesNoWorkOrStagingFiles() = import(2f, "320-max-cancel", personal = false, cancel = true)
    @Test fun audioSelectionWithUnsupportedFileRejectsTheWholeBatch() = import(2f, "320-max-invalid", personal = false, cancel = true, unsupported = true)

    private fun import(scale: Float, name: String, personal: Boolean, cancel: Boolean, unsupported: Boolean = false) {
        val app = compose.activity.application
        app.deleteDatabase("hibiki.db")
        SimoRepository(app).use { repo ->
            runBlocking { repo.awaitReady() }
            val fixture = File(app.cacheDir, "本地样本.wav").apply {
                writeBytes(ByteBuffer.allocate(60).order(ByteOrder.LITTLE_ENDIAN).apply {
                    put("RIFF".toByteArray()); putInt(52); put("WAVEfmt ".toByteArray()); putInt(16)
                    putShort(1); putShort(1); putInt(8000); putInt(16000); putShort(2); putShort(16)
                    put("data".toByteArray()); putInt(16); put(ByteArray(16))
                }.array())
            }
            var open by mutableStateOf(true)
            var snapshot by mutableStateOf(repo.snapshot())
            var creatorReceiver by mutableStateOf<((Long) -> Unit)?>(null)
            val errors = mutableListOf<String>()
            var imported = 0
            compose.runOnUiThread { configureHostViewport(compose.activity, scale) }
            compose.setContent { UiHostSurface(compose.activity, scale) {
                if (open) SimoSheet({ open = false }) {
                    LocalImportScreen(repo, snapshot, if (personal) LibraryKind.PERSONAL else LibraryKind.COLLECTION, null,
                        { open = false }, { imported++; open = false }, { errors += it }, { creatorReceiver = it }, {}, {})
                }
                if (creatorReceiver != null) SimoSheet({ creatorReceiver = null }) {
                    CreatorEditorScreen(null, onSave = { creator ->
                        val id = repo.saveCreator(creator)
                        repo.refresh(); snapshot = repo.snapshot()
                        creatorReceiver?.invoke(id); creatorReceiver = null
                    }, onCancel = { creatorReceiver = null }, onChooseImage = { _, _ -> }, imageModel = { null })
                }
            } }
            try {
                compose.onNodeWithText("确认导入").assertIsDisplayed().assertIsNotEnabled()
                capture("local-import-$name-initial", scale)
                if (!personal) {
                    compose.onNodeWithText("选择类型").performScrollTo().performTouchInput { click(center) }
                    compose.onNodeWithText("音频").performTouchInput { click(center) }
                }
                compose.onNodeWithText("选择文件").performScrollTo().performTouchInput { click(center) }
                compose.waitForIdle()
                compose.runOnUiThread {
                    val activity = shadowOf(compose.activity)
                    val launch = requireNotNull(activity.nextStartedActivityForResult)
                    val result = Intent().setData(Uri.fromFile(fixture))
                    if (unsupported) {
                        val text = File(app.cacheDir, "不支持.txt").apply { writeText("This is not audio") }
                        result.clipData = ClipData.newRawUri("audio", Uri.fromFile(fixture)).apply { addItem(ClipData.Item(Uri.fromFile(text))) }
                    }
                    activity.receiveResult(launch.intent, Activity.RESULT_OK, result)
                }
                compose.waitUntil(10_000) { compose.onAllNodesWithText("导入预览").fetchSemanticsNodes().isNotEmpty() || errors.isNotEmpty() }
                if (unsupported) {
                    assertTrue(errors.toString(), errors.single().contains("不支持的音频"))
                    compose.onNodeWithText("导入预览").assertDoesNotExist()
                    compose.onNodeWithText("确认导入").assertIsNotEnabled()
                    assertTrue(runBlocking { repo.works() }.isEmpty())
                    assertTrue(File(app.cacheDir, "imports").listFiles().orEmpty().isEmpty())
                    assertEquals(0, imported)
                    return
                }
                assertTrue(errors.toString(), errors.isEmpty())
                compose.onNodeWithText("本地样本.wav").assertExists()
                compose.onNodeWithText("导入预览").performScrollTo()
                compose.onNodeWithText("确认导入").assertIsDisplayed()
                assertTrue(runBlocking { repo.works() }.isEmpty())
                capture("local-import-$name-preview", scale)
                if (personal) {
                    compose.onNodeWithText("确认导入").assertIsEnabled()
                    compose.onNodeWithText("新建创作者").performScrollTo().performTouchInput { click(center) }
                    compose.onNode(hasSetTextAction() and hasText("名字")).performScrollTo().performTextInput("取消的作者")
                    compose.onNodeWithText("取消").performTouchInput { click(center) }; compose.waitForIdle()
                    assertTrue(runBlocking { repo.creators() }.isEmpty())
                    compose.onNodeWithText("本地样本.wav").assertExists()
                    compose.onNodeWithText("确认导入").assertIsEnabled()
                    compose.onNodeWithText("新建创作者").performScrollTo().performTouchInput { click(center) }
                    compose.onNode(hasSetTextAction() and hasText("名字")).performScrollTo().performTextInput("回填的新作者")
                    compose.onNodeWithText("保存").performTouchInput { click(center) }
                    compose.waitUntil(10_000) { creatorReceiver == null }
                    compose.onNodeWithText("本地样本.wav").assertExists()
                    compose.onNodeWithText("回填的新作者").performScrollTo().assertIsDisplayed()
                    capture("local-import-$name-creator-return", scale)
                }
                if (cancel) {
                    compose.onNodeWithContentDescription("返回").performTouchInput { click(center) }
                    compose.waitForIdle(); assertFalse("Back must dismiss the import editor", open)
                    try { compose.waitUntil(10_000) { File(app.cacheDir, "imports").listFiles().orEmpty().isEmpty() } }
                    catch (failure: Throwable) { throw AssertionError("Staging remains after disposal: " + File(app.cacheDir, "imports").walkTopDown().toList(), failure) }
                    assertEquals(0, imported); assertTrue(runBlocking { repo.works() }.isEmpty())
                } else {
                    compose.onNodeWithText("确认导入").assertIsEnabled().performTouchInput { click(center) }
                    compose.waitUntil(10_000) { !open || errors.isNotEmpty() }
                    assertTrue(errors.toString(), errors.isEmpty()); assertEquals(1, imported)
                    val saved = runBlocking { repo.works() }.single()
                    assertEquals("本地样本", saved.title)
                    assertEquals(if (personal) LibraryKind.PERSONAL else LibraryKind.COLLECTION, saved.libraryKind)
                    if (personal) assertEquals(runBlocking { repo.creators() }.single().id, saved.creatorId)
                    assertEquals(1, runBlocking { repo.tracks(saved.id) }.size)
                    assertTrue("Imported audio must have an independent owned copy", File(runBlocking { repo.tracks(saved.id) }.single().filePath).isFile)
                }
            } finally {
                compose.runOnIdle { open = false; creatorReceiver = null }; compose.waitForIdle()
            }
        }
    }
    private fun capture(name: String, scale: Float) = compose.runOnIdle {
        captureHostLayout(compose.activity, name, scale, "Actual LocalImportScreen and nested CreatorEditorScreen; local WAV delivered through ActivityResult callback, real SQLite preview/cancel/import checks. System picker UI and audio decoding were not exercised.")
    }
}
