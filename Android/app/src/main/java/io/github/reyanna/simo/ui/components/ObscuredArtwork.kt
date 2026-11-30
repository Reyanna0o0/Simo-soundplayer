package io.github.reyanna.simo.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import kotlin.math.max
import kotlin.math.roundToInt

val LocalCoverPrivacy = staticCompositionLocalOf { false }

/** CPU-rendered privacy artwork also works on Android 10/11, where Modifier.blur is a no-op. */
@Composable
fun ObscuredArtwork(model: Any?, modifier: Modifier = Modifier, contentScale: ContentScale = ContentScale.Crop) {
    val context = LocalContext.current.applicationContext
    val blurred by produceState<Bitmap?>(null, model) {
        value = null
        value = withContext(Dispatchers.IO) { runCatching { privacyBitmap(context, model) }.getOrNull() }
    }
    // No fallback ever renders the original when the user has enabled privacy.
    blurred?.let { Image(it.asImageBitmap(), null, modifier, contentScale = contentScale) }
}

internal fun privacyBitmap(context: Context, model: Any?): Bitmap? {
    val decoded = if (model is Bitmap) model else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsStream = openArtwork(context, model) ?: return null
        boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > 192) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        openArtwork(context, model)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
    }
    val ratio = 64f / max(decoded.width, decoded.height)
    val width = (decoded.width * ratio).roundToInt().coerceAtLeast(1)
    val height = (decoded.height * ratio).roundToInt().coerceAtLeast(1)
    val small = Bitmap.createScaledBitmap(decoded, width, height, true)
    var pixels = IntArray(width * height)
    small.getPixels(pixels, 0, width, 0, 0, width, height)
    // Three separable box passes approximate a Gaussian without RenderScript or GPU APIs.
    repeat(3) {
        pixels = boxPass(pixels, width, height, horizontal = true)
        pixels = boxPass(pixels, width, height, horizontal = false)
    }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

private fun boxPass(source: IntArray, width: Int, height: Int, horizontal: Boolean): IntArray {
    val result = IntArray(source.size)
    val radius = 4
    for (y in 0 until height) for (x in 0 until width) {
        var alpha = 0; var red = 0; var green = 0; var blue = 0
        for (offset in -radius..radius) {
            val xx = if (horizontal) (x + offset).coerceIn(0, width - 1) else x
            val yy = if (horizontal) y else (y + offset).coerceIn(0, height - 1)
            val color = source[yy * width + xx]
            alpha += color ushr 24; red += color ushr 16 and 255; green += color ushr 8 and 255; blue += color and 255
        }
        val count = radius * 2 + 1
        result[y * width + x] = ((alpha / count) shl 24) or ((red / count) shl 16) or ((green / count) shl 8) or (blue / count)
    }
    return result
}

private fun openArtwork(context: Context, model: Any?): InputStream? = when (model) {
    is File -> model.inputStream()
    is Int -> context.resources.openRawResource(model)
    is Uri -> if (model.scheme == "file" && model.path?.startsWith("/android_asset/") == true)
        context.assets.open(model.path!!.removePrefix("/android_asset/")) else context.contentResolver.openInputStream(model)
    is String -> if (model.startsWith("content:") || model.startsWith("file:")) openArtwork(context, Uri.parse(model))
        else if (model.startsWith("/")) File(model).inputStream() else null
    else -> null
}
