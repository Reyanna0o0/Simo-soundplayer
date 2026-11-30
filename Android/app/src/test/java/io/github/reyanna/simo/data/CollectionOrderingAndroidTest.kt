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
class CollectionOrderingAndroidTest {
    private suspend fun repository(): SimoRepository {
        val context = ApplicationProvider.getApplicationContext<Application>()
        context.deleteDatabase("hibiki.db")
        return SimoRepository(context).also { it.awaitReady() }
    }
    @Test fun orderingOnePlaylistKindDoesNotChangeTheOtherAndRejectsStaleMembership() = runBlocking<Unit> {
        repository().use { repo ->
            repo.savePlaylistGroup("音乐甲", false); repo.savePlaylistGroup("音乐乙", false)
            repo.savePlaylistGroup("摘选甲", true); repo.savePlaylistGroup("摘选乙", true)
            val songs = repo.playlistGroups(false).map { it.id }; val clips = repo.playlistGroups(true)
            repo.reorderPlaylistGroups(false, songs, songs.reversed())
            assertEquals(songs.reversed(), repo.playlistGroups(false).map { it.id })
            assertEquals(clips, repo.playlistGroups(true))
            repo.savePlaylistGroup("音乐丙", false)
            val current = repo.playlistGroups(false)
            assertNotNull(runCatching { repo.reorderPlaylistGroups(false, songs, songs) }.exceptionOrNull())
            assertEquals(current, repo.playlistGroups(false))
        }
    }
    @Test fun favoritesRetainMembershipAndDefaultCannotBeRemoved() = runBlocking<Unit> {
        repository().use { repo ->
            val group = repo.saveFavoriteGroup("常听")
            val source = repo.saveSource(LibrarySource(name = "文件夹"))
            val work = repo.saveWork(WorkRecord(title = "作品", sourceId = source))
            repo.setFavoriteMembership(work, setOf(group))
            val expected = repo.favoriteGroups().map { it.id }
            repo.reorderFavoriteGroups(expected, expected.reversed())
            assertEquals(expected.reversed(), repo.favoriteGroups().map { it.id })
            assertTrue(repo.work(work)!!.favorite)
            assertEquals(setOf(group), repo.snapshot().favoriteMembership[work])
            assertNotNull(runCatching { repo.removeFavoriteGroup(1) }.exceptionOrNull())
            assertEquals(expected.reversed(), repo.favoriteGroups().map { it.id })
        }
    }
}
