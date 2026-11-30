package io.github.reyanna.simo.ui

import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.widget.ImageView
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.reyanna.simo.ui.components.*
import kotlinx.coroutines.*
import kotlin.math.ceil

internal suspend fun loadAttachmentImage(context: Context, uri: Uri): Drawable = withContext(Dispatchers.IO) {
    ensureActive()
    val drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        val sample = ceil(maxOf(info.size.width, info.size.height) / 4096.0).toInt().coerceAtLeast(1)
        if (sample > 1) decoder.setTargetSampleSize(sample)
    }
    ensureActive(); drawable
}

@Composable
internal fun AttachmentImagePreview(uri: Uri, name: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current; val t = LocalStrings.current; val owner = LocalLifecycleOwner.current
    var drawable by remember(uri) { mutableStateOf<Drawable?>(null) }; var failure by remember(uri) { mutableStateOf(false) }
    var attempt by remember(uri) { mutableIntStateOf(0) }
    var zoom by remember(uri) { mutableFloatStateOf(1f) }; var offset by remember(uri) { mutableStateOf(Offset.Zero) }
    val transform = rememberTransformableState { scale, pan, _ -> zoom = (zoom * scale).coerceIn(1f, 6f); offset = if (zoom <= 1f) Offset.Zero else offset + pan }
    LaunchedEffect(uri, attempt) {
        failure = false; drawable = null
        try { drawable = loadAttachmentImage(context, uri) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failure = true }
    }
    DisposableEffect(drawable, owner) {
        val animated = drawable as? AnimatedImageDrawable
        fun active() { if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) animated?.start() else animated?.stop() }
        active()
        val observer = LifecycleEventObserver { _, _ -> active() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); animated?.stop() }
    }
    Box(modifier.fillMaxWidth().transformable(transform), contentAlignment = Alignment.Center) {
        when {
            failure -> Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SimoText(t.text("系统无法读取此图片格式，或文件已损坏。可通过导出按钮选择其他查看器。"))
                SimoPillButton(t.text("重试"), { attempt++ })
            }
            drawable == null -> SimoControlText(t.text("正在读取…"), Modifier.padding(20.dp))
            else -> AndroidView(factory = { ImageView(it).apply { scaleType = ImageView.ScaleType.FIT_CENTER; contentDescription = name } },
                update = { it.setImageDrawable(drawable) }, modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = offset.x; translationY = offset.y },
                onRelease = { it.setImageDrawable(null) })
        }
    }
}
