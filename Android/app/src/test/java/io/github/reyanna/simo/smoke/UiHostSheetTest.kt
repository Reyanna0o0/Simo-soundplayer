package io.github.reyanna.simo.smoke

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.screens.SimoField
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostSheetTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun halfSheetExpandsAndItsEmptySurfaceDoesNotPassTapsToTheScrim() {
        var open by mutableStateOf(true); var dismissals = 0; var behind = 0
        compose.runOnUiThread { configureHostViewport(compose.activity, 1f) }
        compose.setContent { UiHostSurface(compose.activity, 1f) {
            Box(Modifier.fillMaxSize()) { SimoPillButton("后面的页面", { behind++ }) }
            if (open) SimoSheet({ dismissals++; open = false }, detent = SimoSheetDetent.Half) {
                SimoSheetHeader("播放队列", { dismissals++; open = false })
                SimoText("这里保留空白区域，用于验证遮罩不会穿透卡片。", Modifier.padding(20.dp))
            }
        } }
        compose.waitForIdle()
        val surface = compose.onNodeWithTag("SimoSheetSurface")
        val halfHeight = surface.fetchSemanticsNode().size.height
        capture("half", 1f)
        surface.performTouchInput { click(Offset(width - 12f, height - 20f)) }
        assertEquals(0, dismissals); assertEquals(0, behind)
        compose.onNodeWithTag("SimoSheetHandle").performTouchInput { swipe(center, Offset(center.x, center.y - 220f), 400) }
        compose.waitForIdle()
        assertTrue(surface.fetchSemanticsNode().size.height > halfHeight * 1.5)
        capture("expanded", 1f)
        compose.onNodeWithTag("SimoSheetHandle").performTouchInput { swipe(center, Offset(center.x, center.y + 220f), 400) }
        compose.waitForIdle()
        assertEquals(halfHeight, surface.fetchSemanticsNode().size.height)
        compose.onNodeWithTag("SimoSheetScrim").performTouchInput { click(Offset(20f, 20f)) }
        compose.waitForIdle(); surface.assertDoesNotExist(); assertEquals(1, dismissals); assertEquals(0, behind)
    }
    @Test fun savingGuardBlocksOutsideBackAndDragUntilSavingEnds() {
        var busy by mutableStateOf(true); var open by mutableStateOf(true); var dismissals = 0
        compose.setContent { UiHostSurface(compose.activity, 1f) {
            if (open) SimoSheet({ dismissals++; open = false }, detent = SimoSheetDetent.Half) {
                SimoSheetDismissGuard(!busy); SimoText("正在保存…", Modifier.padding(24.dp))
            }
        } }
        compose.waitForIdle()
        compose.onNodeWithTag("SimoSheetScrim").performTouchInput { click(Offset(20f, 20f)) }
        compose.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
        compose.onNodeWithTag("SimoSheetHandle").performTouchInput { swipe(center, Offset(center.x, center.y + 150f), 350) }
        compose.waitForIdle(); assertEquals(0, dismissals)
        compose.runOnIdle { busy = false }; compose.waitForIdle()
        compose.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
        compose.waitForIdle(); assertEquals(1, dismissals); compose.onNodeWithTag("SimoSheetSurface").assertDoesNotExist()
    }
    @Test fun regularEditorSheet() = editor(1f, "411-regular")
    @Test fun largerEditorSheet() = editor(1.3f, "411-large")
    @Test fun maximumEditorSheet() = editor(2f, "411-max")
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi") fun narrowMaximumEditorSheet() = editor(2f, "320-max")
    @Test @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi") fun landscapeMaximumEditorSheet() = editor(2f, "landscape-max")

    private fun editor(scale: Float, variant: String) {
        var open by mutableStateOf(true); var committed = "原来的名称"; var commits = 0
        compose.runOnUiThread { configureHostViewport(compose.activity, scale) }
        compose.setContent { UiHostSurface(compose.activity, scale) {
            Box(Modifier.fillMaxSize()) { SimoText("源页面内容保持挂载") }
            if (open) SimoSheet({ open = false }, detent = SimoSheetDetent.Large) {
                assertHostFontScale(scale)
                var draft by remember { mutableStateOf(committed) }
                SimoSheetHeader("编辑作品与长标题显示", { open = false }, "取消")
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) {
                    SimoField(draft, { draft = it }, "名称", Modifier.testTag("sheetName"))
                    repeat(12) { SimoText("可阅读正文 ${it + 1}：正文保持系统字号，超出可见范围后可以滚动阅读。", Modifier.padding(vertical = 8.dp)) }
                }
                SimoPillButton("保存", { committed = draft; commits++; open = false }, Modifier.fillMaxWidth().padding(12.dp).testTag("sheetSave"))
            }
        } }
        compose.waitForIdle()
        compose.onNodeWithTag("sheetName").performTextReplacement("仅在草稿中修改")
        compose.onNodeWithTag("sheetName").assertTextEquals("仅在草稿中修改")
        capture("editor-$variant", scale)
        compose.onNodeWithText("取消").assertIsDisplayed().performTouchInput { click(center) }
        compose.waitForIdle(); assertEquals("原来的名称", committed); assertEquals(0, commits)
        compose.runOnIdle { open = true }; compose.waitForIdle()
        compose.onNodeWithTag("sheetName").assertTextEquals("原来的名称").performTextReplacement("已保存的名称")
        val save = compose.onNodeWithTag("sheetSave").assertIsDisplayed()
        val dimensions = compose.runOnUiThread { compose.activity.window.decorView.let { it.width to it.height } }
        assertHostTouchTarget(save, dimensions.first, dimensions.second)
        save.performTouchInput { click(center) }
        compose.waitForIdle(); assertEquals("已保存的名称", committed); assertEquals(1, commits)
        compose.onNodeWithTag("SimoSheetSurface").assertDoesNotExist()
    }
    private fun capture(name: String, scale: Float) = compose.runOnIdle { captureHostLayout(compose.activity, "sheet-$name", scale, "Shared sheet tested with editable fixture; cancel/save and actual pointer dispatch are checked; API36 IME tests are separate.") }
}
