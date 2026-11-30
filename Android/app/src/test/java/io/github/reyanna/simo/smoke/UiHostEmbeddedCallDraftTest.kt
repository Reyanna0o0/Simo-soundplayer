package io.github.reyanna.simo.smoke

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.screens.*
import io.github.reyanna.simo.ui.components.*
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
class UiHostEmbeddedCallDraftTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun embeddedWorkCancelIsCleanAndFailedProfileCommitRollsBackMetadata() {
        val app = compose.activity.application; app.deleteDatabase("hibiki.db")
        SimoRepository(app).use { repo ->
            val work = runBlocking { repo.awaitReady(); val source = repo.saveSource(LibrarySource(name = "关联草稿"));
                val id = repo.saveWork(WorkRecord(title = "原始作品", sourceId = source)); repo.refresh(); repo.snapshot().works.single { it.id == id } }
            val owner = ProfileOwner("work", work.id)
            val initial = CallProfile(roleName = "原始角色", avatarMode = "none", backgroundMode = "none")
            runBlocking { repo.saveCallProfile(owner, initial) }
            var open by mutableStateOf(true); var rejectCommit = true; var failedCommits = 0; val errors = mutableListOf<String>()
            compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
            compose.setContent { UiHostSurface(compose.activity, 2f) { if (open) {
                val state = rememberCallProfileEditorState(owner)
                WorkEditorScreen(work, emptyList(), onSave = { value ->
                    state.saving = true
                    try {
                        val profile = state.profile!!
                        repo.saveWorkWithCallProfile(value, if (rejectCommit) profile.copy(avatarMode = "invalid") else profile)
                        state.markCommitted(); open = false
                    } catch (failure: Exception) { failedCommits++; throw failure } finally { state.saving = false }
                }, onCancel = { open = false }, onChooseImage = {}, imageModel = { null }, canSaveProfile = state.canSave,
                    callProfileContent = { draft -> CallProfileFields(repo, owner, state, { errors += it }, { null }, workDraft = draft) })
            } } }
            awaitRole("原始角色")
            compose.onNode(hasSetTextAction() and hasText("原始作品")).performTextReplacement("未保存作品")
            compose.onNode(hasSetTextAction() and hasText("原始角色")).performScrollTo().performTextReplacement("未保存角色")
            compose.onNodeWithText("取消").performTouchInput { click(center) }; compose.waitForIdle()
            assertEquals("原始作品", repo.snapshot().works.single { it.id == work.id }.title)
            assertEquals(initial, runBlocking { repo.callProfile(owner) })
            compose.runOnIdle { open = true }; awaitRole("原始角色")
            compose.onNode(hasSetTextAction() and hasText("原始作品")).performTextReplacement("确认作品")
            compose.onNode(hasSetTextAction() and hasText("原始角色")).performScrollTo().performTextReplacement("确认角色")
            capture("embedded-work-call-draft-320-max")
            compose.onNodeWithText("保存").performTouchInput { click(center) }
            compose.waitUntil(10_000) { failedCommits == 1 }; compose.onNodeWithText("保存").assertIsEnabled()
            assertEquals("Failed profile validation must roll metadata back", "原始作品", repo.snapshot().works.single { it.id == work.id }.title)
            assertEquals(initial, runBlocking { repo.callProfile(owner) })
            rejectCommit = false
            compose.onNodeWithText("保存").performTouchInput { click(center) }
            compose.waitUntil(10_000) { !open }
            assertEquals("确认作品", repo.snapshot().works.single { it.id == work.id }.title)
            assertEquals(initial.copy(roleName = "确认角色"), runBlocking { repo.callProfile(owner) })
            assertTrue(errors.toString(), errors.isEmpty())
        }
    }

    @Test fun newCreatorProfileUsesUnsavedOwnerAndCommitsOnlyWithCreator() {
        val app = compose.activity.application; app.deleteDatabase("hibiki.db")
        SimoRepository(app).use { repo ->
            runBlocking { repo.awaitReady() }
            val owner = ProfileOwner("creator", 0L)
            var open by mutableStateOf(true); var savedId = 0L; val errors = mutableListOf<String>()
            compose.runOnUiThread { configureHostViewport(compose.activity, 2f) }
            compose.setContent { UiHostSurface(compose.activity, 2f) { if (open) {
                val state = rememberCallProfileEditorState(owner)
                CreatorEditorScreen(null, onSave = { value ->
                    state.saving = true
                    try { savedId = repo.saveCreatorWithCallProfile(value, state.profile!!); state.markCommitted(); open = false }
                    finally { state.saving = false }
                }, onCancel = { open = false }, onChooseImage = { _, _ -> }, imageModel = { null }, canSaveProfile = state.canSave,
                    callProfileContent = { draft -> CallProfileFields(repo, owner, state, { errors += it }, { null }, creatorDraft = draft) })
            } } }
            fun edit() {
                compose.onAllNodes(hasSetTextAction())[0].performScrollTo().performTextInput("新创作者")
                compose.onNodeWithText("显示头像").performScrollTo().performTouchInput { click(center) }
                compose.onNodeWithText("无头像").performTouchInput { click(center) }; compose.waitForIdle()
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("显示头像").fetchSemanticsNodes().isNotEmpty() }
            edit(); capture("embedded-creator-call-draft-320-max")
            compose.onNodeWithText("取消").performTouchInput { click(center) }; compose.waitForIdle()
            assertTrue(runBlocking { repo.creators() }.isEmpty()); assertEquals(0L, savedId)
            compose.runOnIdle { open = true }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("显示头像").fetchSemanticsNodes().isNotEmpty() }
            edit(); compose.onNodeWithText("保存").performTouchInput { click(center) }
            compose.waitUntil(10_000) { !open }
            assertTrue(savedId > 0); assertEquals("新创作者", runBlocking { repo.creators() }.single().name)
            val saved = runBlocking { repo.callProfile(ProfileOwner("creator", savedId)) }
            assertEquals("none", saved.avatarMode); assertEquals("none", saved.backgroundMode)
            assertTrue(errors.toString(), errors.isEmpty())
        }
    }
    private fun awaitRole(value: String) = compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction() and hasText(value)).fetchSemanticsNodes().isNotEmpty() }
    private fun capture(name: String) = compose.runOnIdle {
        captureHostLayout(compose.activity, name, 2f, "Actual embedded metadata + call-profile fields; real repository cancel, transaction rollback and commit assertions. No media picker or live call.")
    }
}
