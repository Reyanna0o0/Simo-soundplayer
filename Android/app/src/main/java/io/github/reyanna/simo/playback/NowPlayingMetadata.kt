@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package io.github.reyanna.simo.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.media3.common.MediaMetadata
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.components.privacyBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max

internal data class NowPlayingAppearance(val private: Boolean, val covers: Map<Long, String?>)

internal fun nowPlayingAppearance(library: LibrarySnapshot) = NowPlayingAppearance(
    library.settings["obscureWorkCovers"] == "true",
    library.works.associate { work -> work.id to if (work.libraryKind == LibraryKind.PERSONAL)
        library.creators.firstOrNull { it.id == work.creatorId }?.avatarAssetPath else work.coverAssetPath ?: work.coverPath })

internal fun nowPlayingMetadata(item: QueueItem, private: Boolean, artwork: ByteArray? = null): MediaMetadata =
    MediaMetadata.Builder().setTitle(if (private) "厮磨" else item.trackTitle)
        .setArtist(if (private) "" else item.subtitle ?: item.workTitle)
        .setAlbumTitle(if (private) "" else item.workTitle)
        .setIsPlayable(true).setMediaType(if (item.isVideo) MediaMetadata.MEDIA_TYPE_VIDEO else MediaMetadata.MEDIA_TYPE_MUSIC)
        .setArtworkData(artwork ?: if (private) privacyPlaceholder else null, MediaMetadata.PICTURE_TYPE_FRONT_COVER).build()

private val privacyPlaceholder: ByteArray by lazy {
    val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF242321.toInt()) }
    try { ByteArrayOutputStream().use { output -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, output); output.toByteArray() } }
    finally { bitmap.recycle() }
}

/** Local artwork only, bounded before decoding; privacy failures never fall back to the original. */
internal suspend fun nowPlayingArtwork(context: Context, assets: File, path: String?, private: Boolean): ByteArray? = withContext(Dispatchers.IO) {
    if (path.isNullOrBlank()) return@withContext null
    val uri = when {
        path.startsWith('/') -> Uri.fromFile(File(path))
        path.startsWith("content://") || path.startsWith("file://") -> Uri.parse(path)
        path.contains("://") -> return@withContext null
        else -> Uri.fromFile(File(assets, path))
    }
    runCatching {
        val bitmap = if (private) privacyBitmap(context, uri) else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > 512) sample *= 2
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null,
                BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }) }
        } ?: return@runCatching null
        try { ByteArrayOutputStream().use { output -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, output); output.toByteArray() } }
        finally { bitmap.recycle() }
    }.getOrNull()
}
