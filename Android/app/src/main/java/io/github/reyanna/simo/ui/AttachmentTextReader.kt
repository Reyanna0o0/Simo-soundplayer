package io.github.reyanna.simo.ui

import android.content.Context
import android.net.Uri
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.reyanna.simo.core.SubtitleTextDecoder
import io.github.reyanna.simo.data.SimoRepository
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.screens.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream

enum class AttachmentTextEncoding(val title: String, val charset: String?) {
    Automatic("自动识别", null), Utf8("UTF-8", "UTF-8"), Utf16("UTF-16", "UTF-16"),
    ShiftJis("Shift-JIS（日文）", "Shift_JIS"), Gb18030("GB18030 / GBK（简体）", "GB18030"), Big5("Big5（繁体）", "Big5");
    fun decode(bytes: ByteArray): String? = (if (bytes.isEmpty()) "" else SubtitleTextDecoder.decode(bytes, charset))?.trim('\uFEFF')
}

internal suspend fun readAttachmentText(context: Context, uri: Uri, encoding: AttachmentTextEncoding): String = withContext(Dispatchers.IO) {
    val limit = 8 * 1024 * 1024
    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
        val output = ByteArrayOutputStream(); val buffer = ByteArray(32 * 1024)
        while (true) {
            ensureActive(); val count = input.read(buffer); if (count < 0) break
            require(output.size() + count <= limit) { "文字文件超过 8 MB，请使用分享按钮在其他阅读器中打开。" }
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    } ?: error("无法读取附件。")
    ensureActive()
    encoding.decode(bytes) ?: error("无法用这个编码读取，请换一种文字编码。")
}

@Composable
fun AttachmentTextReader(uri: Uri, repository: SimoRepository, attachmentId: Long, settings: Map<String, String>, modifier: Modifier = Modifier) {
    val context = LocalContext.current; val t = LocalStrings.current
    var encoding by remember(uri) { mutableStateOf(AttachmentTextEncoding.Automatic) }
    var choosing by remember { mutableStateOf(false) }
    var text by remember(uri) { mutableStateOf<String?>(null) }
    var loading by remember(uri) { mutableStateOf(true) }
    var failure by remember(uri) { mutableStateOf<String?>(null) }
    LaunchedEffect(uri, encoding) {
        loading = true; failure = null
        try { text = readAttachmentText(context, uri, encoding) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { text = null; failure = error.message ?: error.toString() }
        finally { loading = false }
    }
    Column(modifier) {
        SimoActionRow(t.text("文字编码"), subtitle = t.text(encoding.title), onClick = { choosing = true })
        SimoSeparator()
        when {
            loading -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = androidx.compose.ui.Alignment.Center) { SimoControlText(t.text("正在读取文字…")) }
            failure != null -> Column(Modifier.weight(1f).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SimoControlText(t.text("无法读取文字"), style = SimoTheme.typography.headline)
                SimoText(t.text(failure.orEmpty()))
            }
            text.isNullOrEmpty() -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = androidx.compose.ui.Alignment.Center) { SimoText(t.text("这个文件没有文字")) }
            else -> RememberingAttachmentText(text.orEmpty(), attachmentId, settings, repository, Modifier.weight(1f))
        }
    }
    if (choosing) SimoChoiceDialog(t.text("文字编码"), { choosing = false }) {
        AttachmentTextEncoding.entries.forEach { choice -> ChoiceRow(t.text(choice.title), choice == encoding) { encoding = choice; choosing = false } }
    }
}

@Composable
private fun RememberingAttachmentText(text: String, id: Long, settings: Map<String, String>, repository: SimoRepository, modifier: Modifier) {
    val t = LocalStrings.current
    val key = "attachment.textPosition.$id"
    val initial = remember(id) { settings[key]?.let { runCatching { JSONObject(it).getInt("offset") }.getOrNull() } }
    val oldPixels = remember(id) { settings["attachment.reading.$id"]?.toIntOrNull() ?: 0 }
    var position by remember(id) { mutableStateOf<Int?>(null) }
    var positionError by remember { mutableStateOf<String?>(null) }
    val latestPosition by rememberUpdatedState(position)
    val latestLength by rememberUpdatedState(text.length)
    LaunchedEffect(id, position) {
        if (id==0L) return@LaunchedEffect
        val offset = position ?: return@LaunchedEffect
        delay(200)
        try { repository.setPreference(key, JSONObject().put("offset", offset).put("length", text.length).toString()); positionError = null }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { positionError = t.text("阅读位置暂时未能保存。") }
    }
    val owner = LocalLifecycleOwner.current
    fun flushPosition() {
        if (id==0L) return
        latestPosition?.let { offset -> runCatching { runBlocking(Dispatchers.IO) {
            repository.setPreference(key, JSONObject().put("offset", offset).put("length", latestLength).toString())
        } } }
    }
    DisposableEffect(id, owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) flushPosition() }
        owner.lifecycle.addObserver(observer)
        onDispose {
        owner.lifecycle.removeObserver(observer)
        flushPosition()
    } }
    val density = LocalDensity.current
    val font = with(density) { 17.sp.toPx() }
    val ink = SimoTheme.colors.ink.toArgb()
    val latestOnPosition by rememberUpdatedState<(Int) -> Unit>({ position = it })
    Column(modifier) {
        AndroidView(factory = { RememberingTextView(it, initial, oldPixels) }, update = {
            it.onPosition = { value -> latestOnPosition(value) }
            it.bind(text, font, ink)
        }, modifier = Modifier.weight(1f).fillMaxWidth())
        SimoControlText(t.text("阅读进度 {#0}%", ((position ?: initial ?: 0).toDouble() / text.length.coerceAtLeast(1) * 100).toInt().coerceIn(0, 100)),
            Modifier.fillMaxWidth().padding(vertical = 5.dp), style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        positionError?.let { SimoText(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = SimoTheme.typography.caption) }
    }
}

/** UTF-16 character anchors survive font and viewport changes; legacy pixel anchors migrate on first layout. */
private class RememberingTextView(context: Context, initialOffset: Int?, private var legacyPixels: Int?) : ScrollView(context) {
    private val content = TextView(context).apply { setTextIsSelectable(true); setPadding(dp(14), dp(16), dp(14), dp(24)) }
    private var offset = initialOffset ?: 0
    private var restoring = true
    private var lastWidth = 0
    var onPosition: (Int) -> Unit = {}
    init { addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)); if (initialOffset != null) legacyPixels = null }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    fun bind(text: String, fontPx: Float, ink: Int) {
        val changed = content.text.toString() != text || kotlin.math.abs(content.textSize - fontPx) > .1f
        content.setTextColor(ink)
        if (changed) { restoring = true; content.text = text; content.setTextSize(TypedValue.COMPLEX_UNIT_PX, fontPx); restore() }
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (lastWidth != width) { lastWidth = width; restore() }
    }
    private fun restore() {
        restoring = true
        post {
            val layout = content.layout ?: return@post
            val target = legacyPixels ?: layout.getLineTop(layout.getLineForOffset(offset.coerceIn(0, content.text.length)))
            legacyPixels = null
            scrollTo(0, target.coerceIn(0, (content.height - height).coerceAtLeast(0)))
            restoring = false; capture()
        }
    }
    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) { super.onScrollChanged(l, t, oldl, oldt); if (!restoring) capture() }
    private fun capture() { content.layout?.let { layout -> offset = layout.getLineStart(layout.getLineForVertical((scrollY - content.paddingTop).coerceAtLeast(0))); onPosition(offset) } }
}
