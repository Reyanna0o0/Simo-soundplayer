package io.github.reyanna.simo.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas as NativeCanvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RotateLeft
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.reyanna.simo.data.SubtitleCoverCrop
import io.github.reyanna.simo.SimoApplication
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

/** Original CoverCropSheet geometry: a normalized pan fraction stays stable when zoom changes. */
@Composable
fun ImageCropScreen(source: String, title: String, aspectRatio: Float? = null, onConfirm: (String) -> Unit,
    onCancel: () -> Unit, onError: (String) -> Unit, initialCrop: SubtitleCoverCrop? = null,
    onUseCrop: ((String,SubtitleCoverCrop) -> Unit)? = null) {
    val context = LocalContext.current
    val repository = (context.applicationContext as SimoApplication).repository
    val text = LocalStrings.current
    val scope = rememberCoroutineScope()
    var bitmap by remember(source) { mutableStateOf<Bitmap?>(null) }
    var failure by remember(source) { mutableStateOf<String?>(null) }
    var zoom by remember(source) { mutableFloatStateOf(initialCrop?.zoom ?: 1f) }
    var pan by remember(source) { mutableStateOf(Offset(initialCrop?.panX ?: 0f,initialCrop?.panY ?: 0f)) }
    var turns by remember(source) { mutableIntStateOf(initialCrop?.turns ?: 0) }
    var ratio by remember(source, aspectRatio) { mutableFloatStateOf(aspectRatio?.takeIf { it.isFinite() && it > 0 } ?: 4f / 3f) }
    var saving by remember { mutableStateOf(false) }
    val avatar = aspectRatio == 1f
    BackHandler { if (!saving) onCancel() }
    LaunchedEffect(source) {
        try {
            bitmap = withContext(Dispatchers.IO) {
                val file = repository.ownedAsset(source)
                val original = File(file.parentFile, file.nameWithoutExtension + ".source.jpg").takeIf { !avatar && it.isFile } ?: file
                require(original.canonicalPath.startsWith(repository.assetsDirectory.canonicalPath + File.separator) && original.isFile)
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(original)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val factor = minOf(1f, 2048f / maxOf(info.size.width, info.size.height))
                    decoder.setTargetSize(maxOf(1, (info.size.width * factor).roundToInt()), maxOf(1, (info.size.height * factor).roundToInt()))
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (e: Exception) { failure = text.text("无法读取所选图片。"); onError(e.message ?: e.toString()) }
    }
    fun reset() { zoom = 1f; pan = Offset.Zero }
    fun rotate(delta: Int) { turns = (turns + delta + 4) % 4; reset() }
    fun save() {
        val image = bitmap ?: return
        if (saving) return
        saving = true; failure = null
        val crop = CropTransform(zoom, pan.x, pan.y, turns, ratio)
        scope.launch {
            var produced: String? = null
            var delivered = false
            try {
                val relative = withContext(Dispatchers.IO) {
                    val directory = File(repository.assetsDirectory, "Covers").apply { check(mkdirs() || isDirectory) }
                    val id = UUID.randomUUID().toString()
                    val output = File(directory, "$id.jpg")
                    val temporary = File(directory, "$id.tmp")
                    val original = File(directory, "$id.source.jpg")
                    val rotatedWidth = if (turns % 2 == 0) image.width else image.height
                    val rotatedHeight = if (turns % 2 == 0) image.height else image.width
                    val cropWidth = minOf(rotatedWidth.toFloat(), rotatedHeight * ratio) / zoom
                    val width = maxOf(4, (cropWidth / 4).roundToInt() * 4)
                    val height = maxOf(1, (width / ratio).roundToInt())
                    val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    try {
                        val canvas = NativeCanvas(result); canvas.drawColor(android.graphics.Color.BLACK)
                        canvas.drawBitmap(image, crop.matrix(image.width, image.height, width.toFloat(), height.toFloat()), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                        temporary.outputStream().use { stream -> check(result.compress(Bitmap.CompressFormat.JPEG, 94, stream)) }
                        if (!avatar) original.outputStream().use { stream -> check(image.compress(Bitmap.CompressFormat.JPEG, 94, stream)) }
                        ensureActive()
                        check(temporary.renameTo(output)) { "Unable to finish crop file" }
                        "Covers/${output.name}".also { produced = it }
                    } catch (e: Exception) {
                        temporary.delete(); output.delete(); original.delete(); throw e
                    } finally { result.recycle() }
                }
                ensureActive()
                if (onUseCrop != null) onUseCrop(relative,SubtitleCoverCrop(crop.zoom,crop.panX,crop.panY,crop.turns)) else onConfirm(relative)
                delivered = true
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (e: Exception) { failure = e.message ?: e.toString(); onError(failure!!) }
            finally {
                if (!delivered) produced?.let { path -> withContext(NonCancellable + Dispatchers.IO) {
                    val file = repository.ownedAsset(path); file.delete(); File(file.parentFile, file.nameWithoutExtension + ".source.jpg").delete()
                } }
                saving = false
            }
        }
    }
    SimoPage { Column {
        NavigationBar(title, { if (!saving) onCancel() }) {
            SimoPillButton(text.text(if (saving) "正在保存…" else "使用"), ::save, enabled = bitmap != null && !saving)
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Box(Modifier.widthIn(max = 600.dp).fillMaxWidth().aspectRatio(ratio).background(Color.Black)) {
                val image = bitmap
                if (image != null) {
                    Canvas(Modifier.fillMaxSize().pointerInput(image, turns, ratio, saving) {
                        if (!saving) detectTransformGestures { _, movement, scale, _ ->
                            val next = (zoom * scale).coerceIn(1f, 5f)
                            val iw = if (turns % 2 == 0) image.width.toFloat() else image.height.toFloat()
                            val ih = if (turns % 2 == 0) image.height.toFloat() else image.width.toFloat()
                            val base = maxOf(size.width / iw, size.height / ih) * next
                            val travelX = maxOf(0f, (iw * base - size.width) / 2f)
                            val travelY = maxOf(0f, (ih * base - size.height) / 2f)
                            pan = Offset(if (travelX > 0) (pan.x + movement.x / travelX).coerceIn(-1f, 1f) else 0f,
                                if (travelY > 0) (pan.y + movement.y / travelY).coerceIn(-1f, 1f) else 0f)
                            zoom = next
                        }
                    }) {
                        drawIntoCanvas { target ->
                            val canvas = target.nativeCanvas; val saved = canvas.save(); canvas.clipRect(0f, 0f, size.width, size.height)
                            canvas.drawBitmap(image, CropTransform(zoom, pan.x, pan.y, turns, ratio).matrix(image.width, image.height, size.width, size.height), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                            if (avatar) {
                                val mask = android.graphics.Path().apply { fillType = android.graphics.Path.FillType.EVEN_ODD; addRect(0f, 0f, size.width, size.height, android.graphics.Path.Direction.CW); addCircle(size.width / 2, size.height / 2, minOf(size.width, size.height) / 2, android.graphics.Path.Direction.CW) }
                                canvas.drawPath(mask, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x80000000.toInt() })
                            }
                            canvas.restoreToCount(saved)
                        }
                        if (avatar) drawCircle(Color.White.copy(.9f), style = Stroke(1.dp.toPx()))
                    }
                } else SimoText(text.text("正在读取图片…"), Modifier.align(Alignment.Center), color = Color.White)
            }
            ValueSlider(zoom, 1f..5f, "${"%.2f".format(zoom)}×") { if (!saving) zoom = it }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                SymbolButton(Icons.Outlined.RotateLeft, text.text("向左旋转")) { if (!saving) rotate(-1) }
                SymbolButton(Icons.Outlined.RotateRight, text.text("向右旋转")) { if (!saving) rotate(1) }
                Spacer(Modifier.weight(1f))
                SimoPillButton(text.text("复位"), { if (!saving) { turns = 0; reset() } }, enabled = !saving)
            }
            if (aspectRatio == null) {
                SegmentedChoices(listOf("1" to "1:1", "1.3333334" to "4:3", "1.7777778" to "16:9"), ratio.toString()) { if (!saving) { ratio = it.toFloat(); reset() } }
                ValueSlider(ratio, .5f..2.4f, "${"%.2f".format(ratio)}:1") { if (!saving) { ratio = it; reset() } }
            }
            SimoText(text.text("拖动图片调整位置，双指或滑块缩放。"), color = SimoTheme.colors.secondary, style = SimoTheme.typography.footnote)
            failure?.let { SimoText(it, color = SimoTheme.colors.iconTint, style = SimoTheme.typography.footnote) }
        }
    } }
}

internal data class CropTransform(val zoom: Float, val panX: Float, val panY: Float, val turns: Int, val ratio: Float) {
    fun matrix(imageWidth: Int, imageHeight: Int, width: Float, height: Float): Matrix {
        val rotatedWidth = if (abs(turns) % 2 == 0) imageWidth.toFloat() else imageHeight.toFloat()
        val rotatedHeight = if (abs(turns) % 2 == 0) imageHeight.toFloat() else imageWidth.toFloat()
        val factor = maxOf(width / rotatedWidth, height / rotatedHeight) * zoom.coerceIn(1f, 5f)
        val offsetX = panX.coerceIn(-1f, 1f) * maxOf(0f, (rotatedWidth * factor - width) / 2f)
        val offsetY = panY.coerceIn(-1f, 1f) * maxOf(0f, (rotatedHeight * factor - height) / 2f)
        return Matrix().apply { postTranslate(-imageWidth / 2f, -imageHeight / 2f); postRotate((turns * 90).toFloat()); postScale(factor, factor); postTranslate(width / 2f + offsetX, height / 2f + offsetY) }
    }
}
