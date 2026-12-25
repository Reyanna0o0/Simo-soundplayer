package io.github.reyanna.simo.smoke

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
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

/** Host Android framework smoke; does not claim physical playback or visual parity. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 36], application = SimoApplication::class, qualifiers = "zh-rCN-w411dp-h891dp-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class StartupSmokeTest {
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
        compose.onAllNodesWithText("社团作品").onFirst().assertExists().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("个人音声").onFirst().assertExists().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("作品目录").onFirst().performClick()
        compose.onNodeWithTag("catalogSettings").assertExists().performClick()
        compose.onNodeWithTag("catalogLogin").assertExists().performClick()
        compose.waitForIdle()
        // Robolectric captures the launch intent. No network, WebView or user credentials.
        val intent=org.robolectric.Shadows.shadowOf(compose.activity).nextStartedActivity
        assertEquals(io.github.reyanna.simo.catalog.DLsiteActivity::class.java.name,intent.component?.className)
        assertEquals("login",intent.getStringExtra("mode"))
        assertTrue(intent.extras!!.keySet().all { it in setOf("mode","locale","palette") })
    }
}
