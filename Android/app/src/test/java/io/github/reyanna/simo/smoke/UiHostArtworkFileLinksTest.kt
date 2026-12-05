package io.github.reyanna.simo.smoke

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.importing.LocalFileAvailability
import io.github.reyanna.simo.ui.IndividualFileRelinkScreen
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
@Config(sdk = [29],application = Application::class,qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostArtworkFileLinksTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private fun repo(): SimoRepository {
        val app = compose.activity.application; app.deleteDatabase("hibiki.db")
        return SimoRepository(app).also { runBlocking { it.awaitReady() } }
    }
    private fun fixture(repo: SimoRepository): WorkRecord = runBlocking {
        val source = repo.saveSource(LibrarySource(name = "本地来源"))
        val id = repo.importWork(WorkRecord(title = "部分失联作品",sourceId = source),listOf(
            TrackRecord(fileName = "消失的音轨.wav",filePath = "/missing.wav",fileType = "wav"),
            TrackRecord(fileName = "保留的音轨.wav",filePath = "/kept.wav",fileType = "wav")))
        repo.work(id)!!
    }
    @Test fun compactEditorLongPressMenusAndCancelPreserveSavedProfiles() {
        repo().use { repo ->
            val work = fixture(repo); val owner = ProfileOwner("work",work.id)
            var open by mutableStateOf(true); val errors = mutableListOf<String>()
            compose.runOnUiThread { configureHostViewport(compose.activity,2f) }
            compose.setContent { UiHostSurface(compose.activity,2f) { if (open) {
                val cover = remember(work.id) { SubtitleCoverEditorState() }
                val call = rememberCallProfileEditorState(owner)
                WorkEditorScreen(work,emptyList(),onSave = { value -> repo.saveWorkWithCallProfile(value,call.profile!!,cover.profile!!); cover.markCommitted(); call.markCommitted(); open = false },
                    onCancel = { open = false },onChooseImage = {},imageModel = { null },canSaveProfile = call.canSave && cover.canSave,
                    callProfileContent = { draft ->
                        SubtitleCoverFields(repo,draft,cover,{ null },{ errors += it })
                        CallProfileFields(repo,owner,call,{ errors += it },{ null },workDraft = draft,compactImageActions = true)
                    })
            } } }
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("subtitleCoverPreview").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("从文件选择图片").assertDoesNotExist()
            for (tag in listOf("subtitleCoverPreview","callAvatarPreview","callBackgroundPreview")) {
                compose.onNodeWithTag(tag).performScrollTo().performTouchInput { longClick(center) }
                compose.onNodeWithText("从作品内选择").assertExists()
                capture("compact-$tag-320-max")
                compose.runOnUiThread { org.robolectric.shadows.ShadowDialog.getLatestDialog().onBackPressed() }; compose.waitForIdle()
            }
            compose.onNodeWithText("显示封面").performScrollTo().performClick()
            compose.onNodeWithText("自选图片").performClick()
            compose.onNodeWithText("保存").assertIsNotEnabled()
            compose.onNodeWithText("取消").performTouchInput { click(center) }; compose.waitForIdle()
            assertFalse(open); assertEquals(SubtitleCoverProfile(),runBlocking { repo.subtitleCover(work.id) })
            assertEquals(CallProfile(),runBlocking { repo.callProfile(owner) }); assertTrue(errors.toString(),errors.isEmpty())
        }
    }
    @Test fun onlyMissingRowShowsBrokenLinkAndOpensItsOwnRelinkAction() {
        repo().use { repo ->
            val work = fixture(repo); val tracks = runBlocking { repo.tracks(work.id) }; var chosen: MediaRef? = null
            val snapshot = repo.snapshot()
            val actions = WorkDetailActions(onBack = {},onPlayTrack = {},onPlayWork = {},onEditWork = {},onToggleFavorite = {},onOpenAttachment = {},
                onAddMedia = {},onImportScript = {},onRelink = {},onOrganize = {},onRemove = {},onOpenCreator = {},imageModel = { null },
                onRelinkFile = { chosen = it },probeFiles = { mapOf(tracks[0].mediaRef to LocalFileAvailability.MISSING,tracks[1].mediaRef to LocalFileAvailability.AVAILABLE) })
            compose.runOnUiThread { configureHostViewport(compose.activity,1f) }
            compose.setContent { UiHostSurface(compose.activity,1f) { WorkDetailScreen(work,snapshot,actions) } }
            compose.onNodeWithTag("workDetailScroll").performScrollToNode(hasTestTag("workTrack-${tracks[0].mediaRef.key}"))
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("mediaFileLinkFailure-${tracks[0].mediaRef.key}").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("mediaFileLinkFailure-${tracks[1].mediaRef.key}").assertDoesNotExist()
            capture("individual-broken-track-320",1f)
            compose.onNodeWithTag("mediaFileLinkFailure-${tracks[0].mediaRef.key}").performClick(); assertEquals(tracks[0].mediaRef,chosen)
        }
    }
    @Test fun singleFileRelinkCanCancelWithoutSelectionAtMaximumFont() {
        repo().use { repo ->
            val work = fixture(repo); val track = runBlocking { repo.tracks(work.id).first() }; var cancelled = false
            compose.runOnUiThread { configureHostViewport(compose.activity,2f) }
            compose.setContent { UiHostSurface(compose.activity,2f) { IndividualFileRelinkScreen(repo,work.id,track.mediaRef,{ cancelled = true },{ fail(it) }) } }
            compose.waitUntil(10_000) { compose.onAllNodesWithText(track.displayTitle).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("individualRelinkSave").performScrollTo().assertIsNotEnabled()
            capture("individual-relink-320-max")
            compose.onNodeWithText("取消").performScrollTo().performClick(); assertTrue(cancelled)
            assertNull(runBlocking { repo.individualFileLinkSnapshot(work.id,track.mediaRef).previousUri })
        }
    }
    private fun capture(name: String,scale: Float = 2f) = compose.runOnIdle {
        captureHostLayout(compose.activity,name,scale,"Actual metadata long-press menus and per-file relink UI; real repository cancel assertions. Host rendering, not system picker or device playback.")
    }
}
