package io.github.reyanna.simo.smoke

import android.app.Application
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.screens.*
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
@Config(sdk = [29], application = Application::class, qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostWorkDetailParityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val work = WorkRecord(id = 91, title = "作品详情核对", sourceId = 9, folderPath = "/selected/作品目录", customCategories = listOf(WorkCategory("empty", "空分类")))
    private val tracks = listOf(
        TrackRecord(id = 1, workId = 91, fileName = "01.wav", filePath = "/selected/01.wav", fileType = "wav", title = "音轨一", sortOrder = 0),
        TrackRecord(id = 2, workId = 91, fileName = "02.wav", filePath = "/selected/02.wav", fileType = "wav", title = "音轨二", sortOrder = 1),
        TrackRecord(id = 3, workId = 91, fileName = "03.wav", filePath = "/selected/03.wav", fileType = "wav", title = "特典音轨", category = "bonus", sortOrder = 3))
    private val attachment = AttachmentRecord(id = 5, workId = 91, relativePath = "台本.txt", kind = "text", categoryKey = "main", sortOrder = 2)
    private data class Saved(val expectedCategories: List<String>, val expected: List<WorkMediaOrder>, val categories: List<String>, val rows: List<WorkMediaOrder>)
    private val commits = mutableListOf<Saved>()
    private var imports = 0
    private fun actions() = WorkDetailActions(onBack = {}, onPlayTrack = {}, onPlayWork = {}, onEditWork = {}, onToggleFavorite = {}, onOpenAttachment = {},
        onAddMedia = {}, onImportScript = { imports++ }, onRelink = {}, onOrganize = {}, onRemove = {}, onOpenCreator = {}, imageModel = { null },
        onReorderMedia = { before, expected, after, ordered -> commits += Saved(before, expected, after, ordered) })
    private fun show(personal: Boolean = false, scale: Float = 1f, rows: List<TrackRecord> = tracks, links: List<WorkDirectLink> = emptyList()) {
        compose.runOnUiThread { configureHostViewport(compose.activity, scale) }
        val record = work.copy(libraryKind = if (personal) LibraryKind.PERSONAL else LibraryKind.COLLECTION)
        compose.setContent { UiHostSurface(compose.activity, scale) {
            WorkDetailScreen(record, LibrarySnapshot(loading = false, works = listOf(record), tracks = rows, attachments = listOf(attachment)), actions(), directLinks = links)
        } }
        compose.waitForIdle()
    }
    private fun drag(source: String, target: String, after: Boolean = false) {
        val list = compose.onNodeWithTag("workDetailScroll")
        list.performScrollToNode(hasTestTag(source)); compose.waitForIdle()
        val parent = list.fetchSemanticsNode().boundsInRoot
        val from = compose.onNodeWithTag(source).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val to = compose.onNodeWithTag(target).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val start = Offset(from.left + 55f, from.center.y) - parent.topLeft
        val end = Offset(to.left + 55f, if (after) to.bottom - 5f else to.top + 5f) - parent.topLeft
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
    @Test fun directItemDragMovesAcrossGroupsOnceAndMenuIsVisibleWithoutLongPress() {
        show()
        compose.onNodeWithTag("workMediaOptions-track:1").assertIsDisplayed().performClick()
        compose.onNodeWithText("导入字幕文件…").assertIsDisplayed()
        compose.onNodeWithText("关闭").performClick(); compose.waitForIdle()
        drag("workTrack-track:1", "workTrack-track:3", after = true)
        assertEquals(1, commits.size)
        assertEquals("bonus", commits.single().rows.single { it.ref == MediaRef.Track(1) }.categoryKey)
        assertEquals(listOf(MediaRef.Track(3), MediaRef.Track(1)), commits.single().rows.filter { it.categoryKey == "bonus" }.map { it.ref })
        assertEquals(4, commits.single().expected.size)
        capture("detail-direct-item-drop", 1f)
    }
    @Test fun foldingKeepsTheOtherGroupVisibleAndDoesNotReorder() {
        show()
        compose.onNodeWithTag("workGroupToggle-main").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("workTrack-track:1").assertDoesNotExist()
        compose.onNodeWithTag("workTrack-track:3").assertIsDisplayed()
        compose.onNodeWithTag("workGroupToggle-main").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("workTrack-track:1").assertIsDisplayed()
        assertTrue(commits.isEmpty())
    }
    @Test fun directGroupDragMovesTheGroupAndPreservesMixedItemOrder() {
        show()
        drag("workGroup-bonus", "workGroup-main", after = false)
        assertEquals(1, commits.size)
        assertEquals("bonus", commits.single().categories.first())
        assertEquals(listOf(MediaRef.Track(1), MediaRef.Track(2), MediaRef.Attachment(5)), commits.single().rows.filter { it.categoryKey == "main" }.map { it.ref })
        assertTrue(commits.single().categories.containsAll(listOf("voiceMessage", "soundEffect", "other", "empty")))
    }
    @Test fun holdingAtTheViewportEdgeScrollsAndCancellingNeverWrites() {
        show(rows = (1..32).map { tracks[0].copy(id = it.toLong(), title = "长列表音轨$it", fileName = "$it.wav", filePath = "/selected/$it.wav", sortOrder = it) })
        val list = compose.onNodeWithTag("workDetailScroll")
        list.performScrollToNode(hasTestTag("workTrack-track:1")); compose.waitForIdle()
        val before = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        val parent = list.fetchSemanticsNode().boundsInRoot
        val source = compose.onNodeWithTag("workTrack-track:1").fetchSemanticsNode().boundsInRoot
        compose.mainClock.autoAdvance = false
        try {
            list.performTouchInput { down(Offset(source.left + 55f, source.center.y) - parent.topLeft) }
            compose.mainClock.advanceTimeBy(800)
            list.performTouchInput { advanceEventTime(800); moveTo(Offset(55f, parent.height - 5f), delayMillis = 350) }
            compose.mainClock.advanceTimeBy(1600)
            val after = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
            assertTrue("Holding at the edge must scroll the actual LazyColumn: before=$before after=$after", after > before)
            list.performTouchInput { cancel() }
            compose.mainClock.advanceTimeByFrame()
            assertTrue(commits.isEmpty())
        } finally { compose.mainClock.autoAdvance = true }
        compose.waitForIdle()
    }
    @Test fun ordinarySwipeStillScrollsWithoutStartingAReorder() {
        show(rows = (1..32).map { tracks[0].copy(id = it.toLong(), title = "长列表音轨$it", sortOrder = it) })
        val list = compose.onNodeWithTag("workDetailScroll")
        val before = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        list.performTouchInput { swipeUp(durationMillis = 250) }
        compose.waitForIdle()
        val after = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue("A normal swipe must remain a scroll gesture", after > before)
        assertTrue(commits.isEmpty())
    }
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
    fun personalInfoHasFlatContentAndItsOwnActionsAtMaximumFontSize() {
        show(personal = true, scale = 2f)
        compose.onNodeWithTag("personalInfoImportScript").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, imports)
        compose.onNodeWithTag("workDetailScroll").performScrollToNode(hasTestTag("workTrack-track:1"))
        compose.onNodeWithText("作品内容").assertExists()
        compose.onNodeWithTag("workGroup-main").assertDoesNotExist()
        compose.onNodeWithTag("workGroup-bonus").assertDoesNotExist()
        compose.onNodeWithTag("workTrack-track:1").assertIsDisplayed()
        capture("personal-work-flat-320-max", 2f)
    }
    @Test fun originalPageDescriptionAndFileLocationRemainAvailableAfterImport() {
        show(links = listOf(WorkDirectLink("soundgasm", "https://soundgasm.net/u/fixture/work", """{"title":"网页原标题","uploadAccount":"上传账号","description":"已保存的作品说明","explicitCredits":"署名正文"}""")))
        val list = compose.onNodeWithTag("workDetailScroll")
        list.performScrollToNode(hasTestTag("workPathValue"))
        compose.onNodeWithText("作品目录").assertIsDisplayed()
        list.performScrollToNode(hasTestTag("workOriginalWebpage-soundgasm"))
        compose.onNodeWithText("已保存的作品说明").assertExists()
        compose.onNodeWithText("署名正文").assertExists()
        compose.onNodeWithTag("workOriginalWebpage-soundgasm").performClick()
        val intent = shadowOf(compose.activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("https://soundgasm.net/u/fixture/work", intent.dataString)
        capture("work-import-source-and-path", 1f)
    }
    private fun capture(name: String, scale: Float) = compose.runOnIdle {
        captureHostLayout(compose.activity, name, scale, "Actual WorkDetailScreen with fixture media: direct pointer drag/drop, visible menus, personal flat layout, local metadata and external-link Intent. No physical-device drag or browser opened.")
    }
}
