package io.github.reyanna.simo.ui.components

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class ArtworkAssets(val bitmap: Bitmap?, val specification: LaunchArtworkSpecification?, val error: String?)

/**
 * Mount once above the full window on cold launch. Completion removes the transparent layer.
 * The user-approved PNG is revealed through its original mask geometry, never redrawn.
 */
@Composable
fun LaunchArtwork(
    onCompletion: () -> Unit,
    modifier: Modifier = Modifier,
    reduceMotion: Boolean = false,
    onAssetError: (String) -> Unit = {},
) {
    val assets by rememberArtworkAssets(onAssetError)
    val completion by rememberUpdatedState(onCompletion)
    var start by remember { mutableStateOf<Long?>(null) }
    var elapsed by remember { mutableDoubleStateOf(0.0) }
    var completed by remember { mutableStateOf(false) }
    var hasReducedMotion by remember { mutableStateOf(reduceMotion) }
    val effectiveReduceMotion = reduceMotion || hasReducedMotion
    LaunchedEffect(reduceMotion) { if (reduceMotion) hasReducedMotion = true }
    val drawingDuration = assets?.specification?.duration ?: LaunchArtworkTiming.defaultDrawingDuration
    LaunchedEffect(assets, effectiveReduceMotion) {
        if (assets == null || completed) return@LaunchedEffect
        val exit = if (effectiveReduceMotion) LaunchArtworkTiming.reducedMotionExitDuration else LaunchArtworkTiming.exitDuration
        while (!completed) {
            withFrameNanos { frame ->
                // A single frame clock keeps production and deterministic Compose animation time aligned.
                val beginning = start ?: frame.also { start = it }
                elapsed = ((frame - beginning) / 1_000_000_000.0).coerceAtLeast(0.0)
            }
            if (elapsed >= drawingDuration + exit) {
                completed = true
                completion()
            }
        }
    }
    ArtworkFrame(
        assets = assets,
        progress = LaunchArtworkTiming.progress(elapsed, drawingDuration, effectiveReduceMotion),
        modifier = modifier.graphicsLayer {
            alpha = if (completed) 0f else LaunchArtworkTiming.opacity(elapsed, drawingDuration, effectiveReduceMotion)
        },
    )
}

/** A deterministic normalized time frame for previews and screenshot validation. */
@Composable
fun LaunchArtworkFrame(
    progress: Float,
    modifier: Modifier = Modifier,
    onAssetError: (String) -> Unit = {},
) {
    val assets by rememberArtworkAssets(onAssetError)
    ArtworkFrame(assets, if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f, modifier)
}

/** The same original mask in image coordinates, without launch-screen background or placement. */
@Composable
fun LaunchArtworkSourceFrame(progress: Float, modifier: Modifier, onAssetError: (String) -> Unit = {}) {
    val assets by rememberArtworkAssets(onAssetError)
    val renderer = remember(assets) { ArtworkRenderer(assets) }
    Canvas(modifier) {
        drawIntoCanvas { renderer.draw(it.nativeCanvas, size.width, size.height, progress.coerceIn(0f, 1f), RectF(0f, 0f, size.width, size.height)) }
    }
}

@Composable
private fun rememberArtworkAssets(onAssetError: (String) -> Unit): androidx.compose.runtime.State<ArtworkAssets?> {
    val manager = LocalContext.current.applicationContext.assets
    val reportError by rememberUpdatedState(onAssetError)
    return produceState<ArtworkAssets?>(initialValue = null, manager) {
        val result = withContext(Dispatchers.IO) { loadArtworkAssets(manager) }
        value = result
        result.error?.let(reportError)
    }
}

private fun loadArtworkAssets(manager: AssetManager): ArtworkAssets {
    val errors = mutableListOf<String>()
    val bitmap = try {
        manager.open("original/splash-original.png").use { BitmapFactory.decodeStream(it) }
            ?: error("PNG decoding returned no image")
    } catch (failure: Exception) {
        errors += "Opening artwork: ${failure.message}"
        null
    }
    val spec = try {
        val text = manager.open("original/splash-motion.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        LaunchArtworkSpecification.parse(text)
    } catch (failure: Exception) {
        errors += "Opening artwork motion: ${failure.message}"
        null
    }
    return ArtworkAssets(bitmap, spec, errors.takeIf { it.isNotEmpty() }?.joinToString("; "))
}

@Composable
private fun ArtworkFrame(assets: ArtworkAssets?, progress: Float, modifier: Modifier) {
    val renderer = remember(assets) { ArtworkRenderer(assets) }
    Canvas(modifier.fillMaxSize().semantics { contentDescription = "厮磨" }) {
        drawRect(Color(0xFFFAF8F2))
        drawIntoCanvas { renderer.draw(it.nativeCanvas, size.width, size.height, progress) }
    }
}

private class ArtworkRenderer(private val assets: ArtworkAssets?) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val clear = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    private val image = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val sourceIn = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
    }
    private val segment = Path()
    private val measurements = assets?.specification?.tracks?.associate { it.id to PathMeasure(it.path, false) }.orEmpty()

    fun draw(canvas: AndroidCanvas, width: Float, height: Float, time: Float, frameOverride: RectF? = null) {
        val bitmap = assets?.bitmap ?: return
        val spec = assets.specification
        if (spec == null) {
            // Same damaged-motion fallback as iOS: keep the original PNG visible, fit to viewport.
            val scale = minOf(width / bitmap.width, height / bitmap.height)
            val w = bitmap.width * scale
            val h = bitmap.height * scale
            canvas.drawBitmap(bitmap, null, RectF((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2), image)
            return
        }
        val frame = frameOverride?.let { LaunchArtworkSpecification.ImageFrame(it.left, it.top, it.width(), it.height()) } ?: spec.imageFrame(width, height)
        val checkpoint = canvas.save()
        canvas.translate(frame.x, frame.y)
        canvas.scale(frame.width / spec.sourceWidth, frame.height / spec.sourceHeight)
        val bounds = RectF(0f, 0f, spec.sourceWidth, spec.sourceHeight)
        if (time >= 1f) canvas.drawBitmap(bitmap, null, bounds, image)
        else {
            val layer = canvas.saveLayer(bounds, null)
            val drawing = spec.drawing(time.toDouble())
            for (track in spec.tracks) {
                val amount = track.progress(drawing)
                if (amount <= 0f) continue
                val clip = canvas.save()
                track.clipBelowY?.let { canvas.clipRect(0f, it, spec.sourceWidth, spec.sourceHeight) }
                drawTrack(canvas, track, amount, track.width)
                canvas.restoreToCount(clip)
            }
            for (area in spec.areaReveals) {
                val amount = area.progress(drawing)
                if (amount > 0f) canvas.drawRect(area.x, area.y + area.height * (1 - amount),
                    area.x + area.width, area.y + area.height, fill)
            }
            val crossing = spec.crossing
            if (drawing < crossing.activeUntil) {
                val heart = spec.tracks.firstOrNull { it.id == crossing.track }
                if (heart != null) {
                    canvas.drawCircle(crossing.x, crossing.y, crossing.radius, clear)
                    val amount = heart.progress(drawing)
                    if (amount > 0f) drawTrack(canvas, heart, amount, crossing.strokeWidth)
                }
            }
            canvas.drawBitmap(bitmap, null, bounds, sourceIn)
            canvas.restoreToCount(layer)
        }
        canvas.restoreToCount(checkpoint)
    }

    private fun drawTrack(canvas: AndroidCanvas, track: LaunchArtworkSpecification.Track, amount: Float, width: Float) {
        val measure = measurements[track.id] ?: return
        segment.reset()
        measure.getSegment(0f, measure.length * amount, segment, true)
        stroke.strokeWidth = width
        canvas.drawPath(segment, stroke)
    }
}
