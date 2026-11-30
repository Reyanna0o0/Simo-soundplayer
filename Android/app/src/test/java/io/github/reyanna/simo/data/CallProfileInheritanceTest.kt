package io.github.reyanna.simo.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class CallProfileInheritanceTest {
    private suspend fun repository(): SimoRepository {
        val context = ApplicationProvider.getApplicationContext<Application>()
        context.deleteDatabase("hibiki.db")
        return SimoRepository(context).also { it.awaitReady() }
    }
    @Test fun personalWorkWithoutCreatorDoesNotSilentlyUseWorkCover() = runBlocking<Unit> {
        repository().use { repo ->
            val source = repo.saveSource(LibrarySource(name = "素材"))
            val work = repo.saveWork(WorkRecord(title = "个人", sourceId = source, libraryKind = LibraryKind.PERSONAL, coverAssetPath = "Covers/work.jpg"))
            val result = repo.effectiveCallProfile(work)
            assertNull(result.avatarAssetPath); assertNull(result.backgroundAssetPath)
        }
    }
    @Test fun collectionInheritsCoverWhilePersonalBackgroundKeepsCreatorAvatarAndFraming() = runBlocking<Unit> {
        repository().use { repo ->
            val source = repo.saveSource(LibrarySource(name = "素材"))
            val collection = repo.saveWork(WorkRecord(title = "合集", sourceId = source, coverAssetPath = "Covers/work.jpg", seiyuuNames = listOf("同名", "同名")))
            val inherited = repo.effectiveCallProfile(collection)
            assertEquals("Covers/work.jpg", inherited.avatarAssetPath)
            assertEquals("Covers/work.jpg", inherited.backgroundAssetPath)
            assertEquals("合集", inherited.roleName)
            val creator = repo.saveCreator(CreatorRecord(name = "作者", avatarAssetPath = "Covers/creator.jpg"))
            val frame = CallFraming(zoom = 1.3, spatialEffectEnabled = true)
            repo.saveCallProfile(ProfileOwner("creator", creator), CallProfile(backgroundMode = "avatar", backgroundFraming = frame))
            val personal = repo.saveWork(WorkRecord(title = "个人", sourceId = source, libraryKind = LibraryKind.PERSONAL, creatorId = creator, folderRelativePath = "personal", folderPath = "fixture/personal"))
            repo.saveCallProfile(ProfileOwner("work", personal), CallProfile(avatarMode = "custom", avatarAssetPath = "Covers/override.jpg"))
            val result = repo.effectiveCallProfile(personal)
            assertEquals("Covers/override.jpg", result.avatarAssetPath)
            assertEquals("Covers/creator.jpg", result.backgroundAssetPath)
            assertEquals(frame, result.backgroundFraming)
            assertEquals("作者", result.roleName)
        }
    }
}
