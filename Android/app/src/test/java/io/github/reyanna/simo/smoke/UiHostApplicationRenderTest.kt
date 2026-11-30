package io.github.reyanna.simo.smoke

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.io.File
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import io.github.reyanna.simo.MainActivity
import io.github.reyanna.simo.SimoApplication
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.RuleChain
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.GraphicsMode

/** Host Android framework smoke; does not claim physical playback or visual parity. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 36], application = SimoApplication::class, qualifiers = "zh-rCN-w411dp-h891dp-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiHostApplicationRenderTest {
    val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val installedApp = RuleChain.outerRule(AndroidInstallPermissionRule()).around(compose)

    @Test fun applicationDatabaseAndMainActivityComposeStart() {
        val app = compose.activity.application as SimoApplication
        assertFalse(app.restoreBlocked)
        runBlocking { withTimeout(15_000) { app.repository.awaitReady() } }
        assertFalse(app.repository.state.value.loading)
        assertNull(app.repository.state.value.error)
        assertTrue(app.repository.databaseFile.isFile)
        compose.waitForIdle()
        capture("library")
        compose.onAllNodesWithText("社团作品").onFirst().assertExists().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("个人音声").onFirst().assertExists().performClick()
        compose.waitForIdle()
        capture("personal")
    }
    private fun capture(name: String) {
        val directory = System.getProperty("simo.screenshot.dir")?.let(::File) ?: return
        check(directory.isDirectory || directory.mkdirs())
        val bitmap = compose.runOnUiThread {
            val view = compose.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(android.graphics.Canvas(it)) }
        }
        assertTrue("Expected a full phone-sized Compose root", bitmap.width >= 400 && bitmap.height >= 700)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        assertTrue("Host rendering must contain visible content", pixels.toSet().size > 20)
        File(directory, "$name-api${Build.VERSION.SDK_INT}.png").outputStream().use { output ->
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
    }
}
