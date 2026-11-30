package io.github.reyanna.simo.smoke

import android.app.Application
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.WindowCompat
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.screens.*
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
@Config(sdk = [29], application = Application::class, qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostCallProfileTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun normalAvatarFramingKeepsIndependentDraft() = framing(1f, "avatar", CallPreviewKind.Avatar)
    @Test fun largerLocalFramingPreservesBlackBorders() = framing(1.3f, "local", CallPreviewKind.Local)
    @Test fun maximumBackgroundFramingKeepsActionsReachable() = framing(2f, "background", CallPreviewKind.Background)
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi") fun narrowMaximumFramingKeepsActionsReachable() = framing(2f, "narrow", CallPreviewKind.Avatar)
    @Test @Config(qualifiers = "zh-rCN-w844dp-h390dp-land-mdpi") fun landscapeMaximumFramingKeepsActionsReachable() = framing(2f, "landscape", CallPreviewKind.Background)
    @Test fun profileCancelNeverWritesDraftAndSavePersistsOnce() = profile(1f, "regular")
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi") fun narrowMaximumProfileCancelAndSaveRemainReachable() = profile(2f, "320-max")

    private fun framing(scale: Float, name: String, kind: CallPreviewKind) {
        val original = CallFraming(zoom = 1.75, offsetX = .2, offsetY = -.3, contentMode = "fit", fillMode = if (kind == CallPreviewKind.Local) "black" else "blur")
        var parent = original; var open by mutableStateOf(true); var uses = 0; var cancels = 0
        val artwork = compose.activity.assets.open("original/splash-original.png").use(BitmapFactory::decodeStream)
        compose.runOnUiThread { configureHostViewport(compose.activity, scale) }
        compose.setContent { UiHostSurface(compose.activity, scale) {
            if (open) SimoSheet({ cancels++; open = false }, detent = SimoSheetDetent.Fullscreen) {
                assertHostFontScale(scale)
                CallFramingEditor("独立取景草稿", artwork, "image", parent, kind, kind != CallPreviewKind.Local,
                    { cancels++; open = false }, { parent = it; uses++; open = false })
            }
        } }
        compose.waitForIdle()
        val preview = compose.onNodeWithContentDescription("显示取景预览").fetchSemanticsNode().size
        assertEquals("Preview preserves source aspect ratio", kind.aspectRatio, preview.width.toFloat() / preview.height, .02f)
        capture("framing-$name-before", scale)
        compose.onNodeWithText("铺满并居中").performScrollTo().performTouchInput { click(center) }
        val cancel = compose.onNodeWithText("取消").assertIsDisplayed()
        val use = compose.onNodeWithText("使用").assertIsDisplayed()
        val viewport = compose.runOnUiThread { compose.activity.window.decorView.let { it.width to it.height } }
        assertHostTouchTarget(cancel, viewport.first, viewport.second)
        assertHostTouchTarget(use, viewport.first, viewport.second)
        capture("framing-$name-preset", scale)
        cancel.performTouchInput { click(center) }; compose.waitForIdle()
        assertEquals(original, parent); assertEquals(0, uses); assertEquals(1, cancels)
        compose.runOnIdle { open = true }; compose.waitForIdle()
        compose.onNodeWithText("铺满并居中").performScrollTo().performTouchInput { click(center) }
        compose.onNodeWithText("使用").performTouchInput { click(center) }; compose.waitForIdle()
        assertEquals(original.copy(zoom = 1.0, offsetX = 0.0, offsetY = 0.0, contentMode = "fill"), parent)
        assertEquals(1, uses); assertEquals(1, cancels)
    }

    private fun profile(scale: Float, name: String) {
        val context = compose.activity.application
        context.deleteDatabase("hibiki.db")
        SimoRepository(context).use { repo ->
            val owner = runBlocking { repo.awaitReady(); val source = repo.saveSource(LibrarySource(name = "测试素材"))
                ProfileOwner("work", repo.saveWork(WorkRecord(title = "通话外观测试", sourceId = source))) }
            val artwork = context.assets.open("original/splash-original.png").use(BitmapFactory::decodeStream)
            val asset = repo.ownedAsset("CallProfiles/test.png").apply { parentFile!!.mkdirs() }
            context.assets.open("original/splash-original.png").use { input -> asset.outputStream().use(input::copyTo) }
            val initial = CallProfile(roleName = "原来的角色名", avatarMode = "custom", avatarAssetPath = "CallProfiles/test.png", backgroundMode = "custom", backgroundAssetPath = "CallProfiles/test.png")
            runBlocking { repo.saveCallProfile(owner, initial) }
            var open by mutableStateOf(true); var closes = 0; val errors = mutableListOf<String>()
            compose.runOnUiThread { configureHostViewport(compose.activity, scale) }
            compose.setContent { UiHostSurface(compose.activity, scale) {
                if (open) SimoSheet({ open = false; closes++ }, detent = SimoSheetDetent.Large) {
                    assertHostFontScale(scale)
                    CallProfileScreen(repo, owner, { open = false; closes++ }, { errors += it }, { if (it == null) null else artwork }, {})
                }
            } }
            compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1 }
            compose.onNode(hasSetTextAction()).performTextReplacement("取消后不能留在数据库")
            capture("profile-$name-draft", scale)
            val viewport = compose.runOnUiThread { compose.activity.window.decorView.let { it.width to it.height } }
            assertHostTouchTarget(compose.onNodeWithText("取消"), viewport.first, viewport.second)
            assertHostTouchTarget(compose.onNodeWithText("保存"), viewport.first, viewport.second)
            compose.onNodeWithText("取消").performTouchInput { click(center) }; compose.waitForIdle()
            assertEquals(initial, runBlocking { repo.callProfile(owner) }); assertEquals(1, closes)
            compose.runOnIdle { open = true }
            compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1 }
            compose.onNode(hasSetTextAction()).assertTextEquals("原来的角色名").performTextReplacement("已确认保存的角色名")
            compose.onNodeWithText("保存").performTouchInput { click(center) }
            compose.waitUntil(10_000) { closes == 2 }; compose.waitForIdle()
            assertEquals(initial.copy(roleName = "已确认保存的角色名"), runBlocking { repo.callProfile(owner) })
            assertTrue(errors.toString(), errors.isEmpty()); assertTrue(asset.isFile)
        }
    }
    private fun capture(name: String, scale: Float) = compose.runOnIdle { captureHostLayout(compose.activity, "call-$name", scale, "Real call profile/framing composables; independent draft and repository cancel/save assertions; sample original artwork. Profile image is predecoded original artwork to avoid a host native image I/O crash; disk decoding is not validated. No live call or camera.") }
}
