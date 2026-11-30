package io.github.reyanna.simo.smoke

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.playback.PlaybackRuntime
import io.github.reyanna.simo.ui.SimoRoot
import io.github.reyanna.simo.ui.screens.FavoriteWorkSheet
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
@Config(sdk = [29], application = Application::class, qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostFavoriteNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun favoriteDraftCancelAndSaveAndNestedNewGroupHaveOriginalSemanticsAtMaximumFont() {
        compose.activity.deleteDatabase("hibiki.db")
        SimoRepository(compose.activity.application).use { repo ->
            val ids = runBlocking {
                repo.awaitReady()
                val source = repo.saveSource(LibrarySource(name = "目录"))
                val work = repo.saveWork(WorkRecord(title = "作品", sourceId = source))
                val group = repo.saveFavoriteGroup("夜晚收藏")
                work to group
            }
            val errors = mutableListOf<String>(); var open by mutableStateOf(true)
            compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
            compose.setContent { UiHostSurface(compose.activity, 2f) {
                val snapshot by repo.state.collectAsState()
                if (open) FavoriteWorkSheet(repo, snapshot, ids.first, { open = false }, { errors += it })
            } }
            compose.onNodeWithText("夜晚收藏").performScrollTo().performClick()
            assertTrue(repo.snapshot().favoriteMembership[ids.first].isNullOrEmpty())
            compose.onNodeWithText("取消").performClick(); compose.waitForIdle()
            assertFalse(runBlocking { repo.work(ids.first)!! }.favorite)
            compose.runOnIdle { open = true }
            compose.onNodeWithText("新建收藏夹").performScrollTo().performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("子弹层新收藏夹")
            compose.onAllNodesWithText("保存").onLast().performClick()
            compose.waitUntil(10_000) { repo.snapshot().favoriteGroups.any { it.name == "子弹层新收藏夹" } }
            compose.waitForIdle()
            assertTrue(repo.snapshot().favoriteMembership[ids.first].isNullOrEmpty())
            compose.onNodeWithText("子弹层新收藏夹").performScrollTo().assertIsDisplayed()
            compose.runOnIdle { captureHostLayout(compose.activity, "favorites-320-max-new-group", 2f, "Actual favorite draft and nested create/save behavior; no device assertion.") }
            compose.onNodeWithText("保存").performClick()
            compose.waitUntil(10_000) { !open }
            val group = repo.snapshot().favoriteGroups.single { it.name == "子弹层新收藏夹" }
            assertEquals(setOf(1L, group.id), repo.snapshot().favoriteMembership[ids.first])
            compose.runOnIdle { open = true }
            compose.onNodeWithText("取消收藏这部作品").performScrollTo().performClick()
            compose.waitUntil(10_000) { !open }
            assertTrue(repo.snapshot().favoriteMembership[ids.first].isNullOrEmpty()); assertFalse(runBlocking { repo.work(ids.first)!! }.favorite)
            assertTrue(errors.toString(), errors.isEmpty())
        }
    }
    @Test @Config(qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi")
    fun rootCreatorWorkBackRestoresCreatorAndLibrarySection() {
        compose.activity.deleteDatabase("hibiki.db")
        SimoRepository(compose.activity.application).use { repo ->
            runBlocking {
                repo.awaitReady(); repo.setPreference("launchAnimationEnabled", "false"); repo.setPreference("library.current", "personal")
                val creator = repo.saveCreator(CreatorRecord(name = "导航测试创作者"))
                val source = repo.saveSource(LibrarySource(name = "目录"))
                repo.saveWork(WorkRecord(title = "导航测试作品", sourceId = source, libraryKind = LibraryKind.PERSONAL, creatorId = creator))
            }
            PlaybackRuntime.coldLaunchConsumed = true
            compose.runOnUiThread { configureHostViewport(compose.activity, 1f) }
            compose.setContent { SimoRoot(repo, null, false, null, {}) }
            compose.waitForIdle()
            compose.onNodeWithText("创作者", useUnmergedTree = true).performClick()
            compose.onNodeWithText("导航测试创作者", useUnmergedTree = true).performClick()
            compose.onNodeWithContentDescription("作品菜单", useUnmergedTree = true).performClick()
            compose.onNodeWithTag("workDetailScroll").performScrollToNode(hasText("作品内容"))
            compose.onNodeWithText("作品内容", useUnmergedTree = true).assertExists()
            compose.onNodeWithContentDescription("返回", useUnmergedTree = true).performClick()
            compose.onNodeWithContentDescription("编辑创作者", useUnmergedTree = true).assertExists()
            compose.onNodeWithText("导航测试作品", useUnmergedTree = true).assertExists()
            compose.onNodeWithContentDescription("返回", useUnmergedTree = true).performClick()
            compose.onNodeWithText("个人音声", useUnmergedTree = true).assertExists()
            compose.onNodeWithText("导航测试创作者", useUnmergedTree = true).assertExists()
            compose.runOnIdle { captureHostLayout(compose.activity, "creator-work-parent-navigation-411", 1f, "Actual root navigation creator -> work -> creator -> library preserves the selected creator section.") }
        }
    }
}
