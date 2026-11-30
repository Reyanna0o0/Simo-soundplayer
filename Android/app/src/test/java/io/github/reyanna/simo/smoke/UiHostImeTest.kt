package io.github.reyanna.simo.smoke

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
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
@Config(sdk = [36], application = Application::class, qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostImeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun keyboardInsetsKeepFocusedInputAndSaveReachable() = editor(SimoSheetDetent.Large, "large")
    @Test fun halfFormExpandsAboveKeyboardToKeepInputReachable() = editor(SimoSheetDetent.Half, "half")
    private fun editor(detent: SimoSheetDetent, label: String) {
        var open by mutableStateOf(true); var committed = "原来的名称"; var saves = 0
        compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
        compose.setContent { UiHostSurface(compose.activity, 2f) {
            if (open) SimoSheet({ open = false }, detent = detent) {
                assertHostFontScale(2f)
                var draft by remember { mutableStateOf(committed) }
                SimoSheetHeader("编辑作品与长标题显示", { open = false }, "取消")
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) {
                    SimoField(draft, { draft = it }, "名称", Modifier.testTag("sheetName"))
                    repeat(12) { SimoText("可阅读正文 ${it + 1}：正文保持系统字号，超出可见范围后可以滚动阅读。", Modifier.padding(vertical = 8.dp)) }
                }
                SimoPillButton("保存", { committed = draft; saves++; open = false }, Modifier.fillMaxWidth().padding(12.dp).testTag("sheetSave"))
            }
        } }
        compose.waitForIdle()
        compose.onNodeWithTag("sheetName").performTextReplacement("已保存的名称")
        compose.onNodeWithTag("sheetName").performClick().assertIsFocused()
        val before = compose.onNodeWithTag("sheetSave").fetchSemanticsNode().boundsInRoot.bottom
        compose.runOnUiThread {
            val view = ShadowDialog.getLatestDialog().window!!.decorView
            val insets = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE)
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 220)).setVisible(WindowInsetsCompat.Type.ime(), true).build()
            ViewCompat.dispatchApplyWindowInsets(view, insets)
        }
        compose.waitForIdle()
        val after = compose.onNodeWithTag("sheetSave").fetchSemanticsNode().boundsInRoot.bottom
        assertTrue("Save moves above a 220px IME inset: $before -> $after", after <= before - 200)
        compose.onNodeWithTag("sheetName").performScrollTo().assertIsDisplayed().assertIsFocused()
        compose.runOnUiThread { captureHostLayout(compose.activity, "sheet-$label-320-max-ime", 2f, "Actual system font configuration and synthetic 220px IME WindowInsets; no keyboard app launched.") }
        compose.onNodeWithTag("sheetSave").assertIsDisplayed().performTouchInput { click(center) }
        compose.waitForIdle(); assertEquals("已保存的名称", committed); assertEquals(1, saves)
        compose.onNodeWithTag("SimoSheetSurface").assertDoesNotExist()
    }
}
