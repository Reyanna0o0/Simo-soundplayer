package io.github.reyanna.simo.playback

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import io.github.reyanna.simo.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiHostNowPlayingMetadataTest {
    private val item = QueueItem(MediaRef.Track(1), 2, "私密作品", "私密曲目", subtitle = "创作者")
    @Test fun privacyImmediatelyReplacesTitlesAndOldArtworkEvenWhileNewImageIsLoading() {
        val private = nowPlayingMetadata(item, true)
        assertEquals("厮磨", private.title); assertEquals("", private.artist); assertEquals("", private.albumTitle)
        assertNotNull(private.artworkData) // masks embedded cover art as well as an earlier public cover
        val normal = nowPlayingMetadata(item, false, byteArrayOf(1, 2, 3))
        assertEquals("私密曲目", normal.title); assertEquals("创作者", normal.artist); assertEquals("私密作品", normal.albumTitle)
        assertArrayEquals(byteArrayOf(1, 2, 3), normal.artworkData)
    }
    @Test fun bothLibrariesUseTheSameCoverAsTheirPlayerAndChangesInvalidateAppearance() {
        val work = WorkRecord(id = 2, title = "作品", sourceId = 1, coverAssetPath = "Covers/work.png")
        val personal = work.copy(id = 3, libraryKind = LibraryKind.PERSONAL, creatorId = 8)
        val library = LibrarySnapshot(works = listOf(work, personal), creators = listOf(CreatorRecord(id = 8, name = "作者", avatarAssetPath = "Avatars/author.png")))
        val before = nowPlayingAppearance(library)
        assertEquals("Covers/work.png", before.covers[2]); assertEquals("Avatars/author.png", before.covers[3])
        assertNotEquals(before, nowPlayingAppearance(library.copy(settings = mapOf("obscureWorkCovers" to "true"))))
        assertNotEquals(before, nowPlayingAppearance(library.copy(works = listOf(work.copy(coverAssetPath = "Covers/new.png"), personal))))
    }
    @Test fun artworkIsDecodedLocallyAndPrivacyReturnsABlurredCopyWithoutChangingOriginal() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val directory = File(context.cacheDir, "metadata-${UUID.randomUUID()}").apply { mkdirs() }
        val file = File(directory, "cover.png")
        try {
            val original = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
            for (y in 0 until 128) for (x in 0 until 128) original.setPixel(x, y, if ((x / 8 + y / 8) % 2 == 0) 0xFFFFFFFF.toInt() else 0xFF000000.toInt())
            file.outputStream().use { original.compress(Bitmap.CompressFormat.PNG, 100, it) }; original.recycle()
            val originalBytes = file.readBytes()
            val normal = nowPlayingArtwork(context, directory, "cover.png", false)!!
            val obscured = nowPlayingArtwork(context, directory, "cover.png", true)!!
            val normalImage = BitmapFactory.decodeByteArray(normal, 0, normal.size)
            val blurredImage = BitmapFactory.decodeByteArray(obscured, 0, obscured.size)
            assertEquals(128, normalImage.width); assertEquals(64, blurredImage.width)
            assertTrue((blurredImage.getPixel(32, 32) and 255) in 20..235)
            assertArrayEquals(originalBytes, file.readBytes())
            assertNull(nowPlayingArtwork(context, directory, "missing.png", true))
            assertNull(nowPlayingArtwork(context, directory, "https://example.invalid/cover.png", false))
            normalImage.recycle(); blurredImage.recycle()
        } finally { directory.deleteRecursively() }
    }
}
