package io.github.reyanna.simo.smoke

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.screens.*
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
class UiHostWorkOrganizerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val work = WorkRecord(8, "整理样本", 1, customCategories = listOf(WorkCategory("custom", "自建组")))
    private val tracks = listOf(TrackRecord(1, 8, "01.wav", "/01.wav", fileType = "wav", title = "第一轨", sortOrder = 0),
        TrackRecord(2, 8, "02.wav", "/02.wav", fileType = "wav", title = "第二轨", sortOrder = 1))
    private val moved = mutableListOf<Pair<List<String>, List<WorkMediaOrder>>>()
    private val renamed = mutableListOf<Pair<String, String>>()
    private val created = mutableListOf<String>()
    private val removed = mutableListOf<String>()
    private val errors = mutableListOf<String>()
    private fun show(scale: Float = 1f) {
        compose.runOnUiThread { configureHostViewport(compose.activity, scale) }
        compose.setContent { UiHostSurface(compose.activity, scale) {
            WorkOrganizerScreen(work, LibrarySnapshot(loading = false, works = listOf(work), tracks = tracks), WorkOrganizerActions(
                reorder = { _, _, categories, media -> moved += categories to media }, create = { created += it },
                rename = { key, title -> renamed += key to title }, remove = { removed += it }), {}, { errors += it })
        } }
        compose.waitForIdle()
    }
    private fun drag(source: String, target: String, after: Boolean = false) {
        val list = compose.onNodeWithTag("organizerScroll")
        list.performScrollToNode(hasTestTag(source)); compose.waitForIdle()
        val parent = list.fetchSemanticsNode().boundsInRoot
        val from = compose.onNodeWithTag(source).fetchSemanticsNode().boundsInRoot
        val to = compose.onNodeWithTag(target).fetchSemanticsNode().boundsInRoot
        val start = from.center - parent.topLeft
        val end = Offset(to.left + 30f, if (after) to.bottom - 3f else to.top + 3f) - parent.topLeft
        compose.mainClock.autoAdvance = false
        try {
            list.performTouchInput { down(start) }
            compose.mainClock.advanceTimeBy(800)
            list.performTouchInput { advanceEventTime(800); moveTo(end, delayMillis = 350) }
            compose.mainClock.advanceTimeByFrame()
            list.performTouchInput { up() }
            compose.mainClock.advanceTimeByFrame()
        } finally { compose.mainClock.autoAdvance = true }
        compose.waitForIdle()
    }
    @Test fun groupsCollapseAndItemsCanDropIntoAnEmptyGroup() {
        show()
        compose.onNodeWithTag("organizerGroup-main").performClick()
        compose.onNodeWithTag("organizerMedia-track:1").assertDoesNotExist()
        compose.onNodeWithTag("organizerGroup-main").performClick()
        drag("organizerMedia-track:1", "organizerGroup-bonus")
        assertEquals(1, moved.size)
        assertEquals("bonus", moved.single().second.single { it.ref == MediaRef.Track(1) }.categoryKey)
        assertEquals("main", moved.single().second.single { it.ref == MediaRef.Track(2) }.categoryKey)
        assertTrue(errors.toString(), errors.isEmpty())
    }
    @Test fun handleMovesWholeGroupWithHiddenCategoriesPreserved() {
        show()
        drag("organizerGroupHandle-bonus", "organizerGroup-main")
        assertEquals("bonus", moved.single().first.first())
        assertTrue(moved.single().first.containsAll(listOf("voiceMessage", "talk", "soundEffect", "other", "attachments", "custom")))
        assertEquals(listOf(MediaRef.Track(1), MediaRef.Track(2)), moved.single().second.map { it.ref })
    }
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
    fun namesAreLocalizedAndCustomGroupRemovalRequiresConfirmationAtLargeText() {
        show(2f)
        val list = compose.onNodeWithTag("organizerScroll")
        list.performScrollToNode(hasTestTag("organizerGroup-voiceMessage"))
        compose.onNodeWithText("语音消息").assertIsDisplayed()
        list.performScrollToNode(hasTestTag("organizerGroupOptions-custom"))
        compose.onNodeWithTag("organizerGroupOptions-custom").performClick()
        compose.onNodeWithText("移除分组").performClick()
        assertTrue(removed.isEmpty())
        compose.onNodeWithText("音轨回到原分类，附件回到作品附件。").assertExists()
        compose.onNodeWithText("移除分组").performClick(); compose.waitForIdle()
        assertEquals(listOf("custom"), removed)
    }
    @Test fun categoryEditorRejectsDuplicatesAndSupportsRename() {
        show()
        compose.onNodeWithTag("organizerAddGroup").performClick()
        compose.onNodeWithTag("organizerCategoryName").performTextInput("特典")
        compose.onNodeWithTag("organizerSaveCategory").assertIsNotEnabled()
        compose.onNodeWithTag("organizerCategoryName").performTextReplacement("新建测试")
        compose.onNodeWithTag("organizerSaveCategory").performClick(); compose.waitForIdle()
        assertEquals(listOf("新建测试"), created)
        compose.onNodeWithTag("organizerGroupOptions-main").performClick()
        compose.onNodeWithText("重命名分组").performClick()
        compose.onNodeWithTag("organizerCategoryName").performTextReplacement("我的本篇")
        compose.onNodeWithTag("organizerSaveCategory").performClick(); compose.waitForIdle()
        assertEquals(listOf("main" to "我的本篇"), renamed)
    }
}
