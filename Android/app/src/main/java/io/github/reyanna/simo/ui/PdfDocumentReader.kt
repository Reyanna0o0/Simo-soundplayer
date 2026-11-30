package io.github.reyanna.simo.ui

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.reyanna.simo.data.SimoRepository
import io.github.reyanna.simo.ui.components.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class PdfReadingAnchor(val page: Int = 0, val fraction: Float = 0f, val horizontal: Float = 0f, val zoom: Float = 1f) {
    fun normalized() = copy(page = page.coerceAtLeast(0), fraction = fraction.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f,
        horizontal = horizontal.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f, zoom = zoom.takeIf { it.isFinite() }?.coerceIn(1f, 6f) ?: 1f)
    fun encode() = normalized().let { JSONObject().put("page", it.page).put("fraction", it.fraction).put("horizontal", it.horizontal).put("zoom", it.zoom).toString() }
    companion object {
        fun decode(value: String?, legacyPage: Int = 0) = runCatching { JSONObject(value ?: "{}").let {
            PdfReadingAnchor(it.optInt("page", legacyPage), it.optDouble("fraction", 0.0).toFloat(), it.optDouble("horizontal", 0.0).toFloat(), it.optDouble("zoom", 1.0).toFloat()).normalized()
        } }.getOrDefault(PdfReadingAnchor(page = legacyPage.coerceAtLeast(0)))
    }
}
private class ReadablePdf(val renderer: PdfRenderer, val file: File, val ratios: List<Float>, val anchor: PdfReadingAnchor) {
    val lock = Mutex()
    suspend fun close() = withContext(NonCancellable + Dispatchers.IO) { lock.withLock { try { renderer.close() } finally { file.delete() } } }
}

/** Register inside the IO block, before withContext can cancel delivery of its return value. */
internal class PdfResourceHandoff<T>(private val dispose: suspend (T) -> Unit) {
    @Volatile private var resource: T? = null
    fun own(value: T): T { check(resource == null); resource = value; return value }
    suspend fun close() = withContext(NonCancellable) { val value = resource; resource = null; value?.let { dispose(it) } }
}

@Composable
internal fun PdfDocumentView(uri: Uri, repository: SimoRepository, id: Long, modifier: Modifier, onError: (String) -> Unit) {
    val context = LocalContext.current; val text = LocalStrings.current
    val lifecycle = LocalLifecycleOwner.current; val scope = rememberCoroutineScope()
    var document by remember(uri) { mutableStateOf<ReadablePdf?>(null) }
    var error by remember(uri) { mutableStateOf<String?>(null) }; var attempt by remember(uri) { mutableIntStateOf(0) }
    var anchor by remember(uri) { mutableStateOf<PdfReadingAnchor?>(null) }
    val latestAnchor by rememberUpdatedState(anchor)
    suspend fun save(value: PdfReadingAnchor) = repository.saveAttachmentReadingPosition(id, "pdf", value.encode())
    LaunchedEffect(uri, attempt) {
        error = null; anchor = null
        val ownership = PdfResourceHandoff<ReadablePdf> { it.close() }
        try {
            val initial = PdfReadingAnchor.decode(repository.attachmentReadingPosition(id, "pdf"), repository.snapshot().settings["attachment.pdf.page.$id"]?.toIntOrNull() ?: 0)
            val opened = withContext(Dispatchers.IO) {
                val file = File(context.cacheDir, "pdf-${UUID.randomUUID()}.pdf")
                var renderer: PdfRenderer? = null
                try {
                    context.contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use { output ->
                        val buffer = ByteArray(65536)
                        while (true) { ensureActive(); val n = input.read(buffer); if (n < 0) break
                            require(file.parentFile!!.usableSpace > 128L * 1024 * 1024) { "空间不足，无法打开 PDF。" }; output.write(buffer, 0, n) }
                    } } ?: error("无法读取 PDF。")
                    val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    renderer = try { PdfRenderer(descriptor) } catch (failure: Throwable) { descriptor.close(); throw failure }
                    val pdf = renderer!!
                    require(pdf.pageCount > 0) { "PDF 没有可读取的页面。" }
                    val ratios = (0 until pdf.pageCount).map { page -> ensureActive(); pdf.openPage(page).use { it.height.toFloat() / it.width } }
                    ownership.own(ReadablePdf(pdf, file, ratios, initial.copy(page = initial.page.coerceAtMost(pdf.pageCount - 1))))
                } catch (failure: Throwable) { renderer?.close(); file.delete(); throw failure }
            }
            document = opened; awaitCancellation()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.localizedMessage ?: text.text("无法读取 PDF。"); onError(error!!) }
        finally { document = null; ownership.close() }
    }
    // Coalesce scrolling writes; disposal/stop commits the most recent page-space anchor as well.
    LaunchedEffect(anchor) { anchor?.let {
        try { delay(250); save(it) } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { onError(failure.localizedMessage.orEmpty()) }
    } }
    DisposableEffect(id, lifecycle) {
        fun flush() { latestAnchor?.let { value -> scope.launch(NonCancellable) { runCatching { save(value) } } } }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) flush() }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer); flush() }
    }
    val pdf = document
    when {
        error != null -> Column(modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { SimoText(text.text(error!!)); SimoPillButton(text.text("重试"), { attempt++ }) }
        pdf == null -> Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { SimoText(text.text("正在读取…")) }
        else -> ZoomablePdfPages(pdf.ratios, pdf.anchor, modifier, { anchor = it }) { page, width ->
            var bitmap by remember(pdf, page) { mutableStateOf<Bitmap?>(null) }
            LaunchedEffect(pdf, page, width) {
                delay(120)
                try { bitmap = withContext(Dispatchers.IO) { pdf.lock.withLock {
                    pdf.renderer.openPage(page).use { opened ->
                        val desiredWidth = maxOf(1200, width).coerceAtMost(2400)
                        val ratio = opened.height.toDouble() / opened.width
                        val limitedWidth = minOf(desiredWidth, sqrt(4_000_000.0 / ratio).toInt()).coerceAtLeast(1)
                        Bitmap.createBitmap(limitedWidth, (limitedWidth * ratio).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also { image ->
                            image.eraseColor(android.graphics.Color.WHITE); opened.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                } } } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { error = failure.localizedMessage ?: text.text("无法读取 PDF。"); onError(error!!) }
            }
            bitmap?.let { Image(it.asImageBitmap(), text.text("第 {#0} 页", page + 1), Modifier.fillMaxSize()) }
        }
    }
}

@Composable
internal fun ZoomablePdfPages(ratios: List<Float>, initial: PdfReadingAnchor, modifier: Modifier = Modifier,
    onPosition: (PdfReadingAnchor) -> Unit, pageContent: @Composable BoxScope.(Int, Int) -> Unit) {
    val text = LocalStrings.current; val scope = rememberCoroutineScope(); val density = LocalDensity.current
    val list = rememberLazyListState(initial.page.coerceIn(0, ratios.lastIndex.coerceAtLeast(0)))
    val horizontal = rememberScrollState()
    var zoom by remember { mutableFloatStateOf(initial.normalized().zoom) }
    var initialized by remember { mutableStateOf(false) }
    var appliedWidth by remember { mutableFloatStateOf(0f) }
    var appliedZoom by remember { mutableFloatStateOf(zoom) }
    var stableAnchor by remember { mutableStateOf(initial.normalized()) }
    val latestPosition by rememberUpdatedState(onPosition)
    Column(modifier.fillMaxWidth().clipToBounds().testTag("PdfReader").semantics {
        stateDescription = "${(zoom * 100).roundToInt()}%"
        customActions = listOf(
            CustomAccessibilityAction(text.text("放大")) { zoom = (zoom * 1.25f).coerceAtMost(6f); true },
            CustomAccessibilityAction(text.text("缩小")) { zoom = (zoom / 1.25f).coerceAtLeast(1f); true },
            CustomAccessibilityAction(text.text("适合宽度")) { zoom = 1f; true })
    }) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            val viewportWidth = maxWidth
            val baseWidth = with(density) { viewportWidth.toPx() }
            val latestWidth by rememberUpdatedState(baseWidth)
            val transform = rememberTransformableState { factor, pan, _ ->
                zoom = (zoom * factor).coerceIn(1f, 6f)
                scope.launch { horizontal.scrollBy(-pan.x); list.scrollBy(-pan.y) }
            }
            LaunchedEffect(zoom, baseWidth) {
                if (baseWidth <= 0 || ratios.isEmpty()) return@LaunchedEffect
                // stableAnchor was captured using the previous applied width/zoom, before remeasurement.
                val target = stableAnchor
                val page = target.page.coerceIn(ratios.indices)
                initialized = false
                withFrameNanos { }
                list.scrollToItem(page, (target.fraction * baseWidth * zoom * ratios[page]).roundToInt())
                horizontal.scrollTo((target.horizontal * baseWidth * zoom).roundToInt())
                appliedWidth = baseWidth; appliedZoom = zoom
                initialized = true
            }
            val positioned = initialized && appliedWidth == baseWidth && appliedZoom == zoom
            LaunchedEffect(list, horizontal, baseWidth, zoom, positioned) {
                if (!positioned || baseWidth <= 0 || ratios.isEmpty()) return@LaunchedEffect
                snapshotFlow {
                    if (!initialized || appliedWidth != latestWidth || appliedZoom != zoom) null
                    else { val page = list.firstVisibleItemIndex.coerceIn(ratios.indices)
                        PdfReadingAnchor(page, list.firstVisibleItemScrollOffset / (appliedWidth * appliedZoom * ratios[page]), horizontal.value / (appliedWidth * appliedZoom), appliedZoom).normalized()
                    }
                }.filterNotNull().distinctUntilChanged().collect { stableAnchor = it; latestPosition(it) }
            }
            Box(Modifier.fillMaxSize().transformable(transform, canPan = { zoom > 1.001f }).horizontalScroll(horizontal).testTag("PdfViewport")) {
                LazyColumn(Modifier.width(viewportWidth * zoom).fillMaxHeight().testTag("PdfPages"), state = list, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(ratios.size) { page -> Box(Modifier.fillMaxWidth().aspectRatio(1f / ratios[page]).background(Color.White).testTag("PdfPage-$page")) {
                        pageContent(page, (baseWidth * zoom).roundToInt())
                    } }
                }
            }
        }
    }
}
