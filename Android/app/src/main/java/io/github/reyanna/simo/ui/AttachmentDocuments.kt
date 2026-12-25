package io.github.reyanna.simo.ui

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.reyanna.simo.data.SimoRepository
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.screens.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.*
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.zip.ZipInputStream

internal data class DocumentChapter(val path: String, val title: String)
internal data class OfflineDocument(val chapters: List<DocumentChapter>, val resources: Map<String, ByteArray>, val mimeTypes: Map<String, String>, val warnings: List<String> = emptyList())

/** No archive entries are written to disk. Reject aliases and traversal before the bounded bytes enter the resource map. */
internal object AttachmentDocuments {
    const val origin = "https://simo-attachment.invalid/"
    const val maxEntryBytes = 8 * 1024 * 1024
    const val maxBookBytes = 64 * 1024 * 1024
    fun safePath(value: String): String {
        require(value.isNotEmpty() && !value.startsWith('/') && !value.contains('\\') && !value.contains(':') && value.none { it.code < 32 }) { "文档包含不安全的路径。" }
        val parts = value.split('/')
        require(parts.none { it == ".." || it == "." || it.isEmpty() }) { "文档包含不安全的路径。" }
        return value
    }
    private fun resolve(parent: String, href: String): String {
        val relative = URI(href)
        require(!relative.isAbsolute && relative.rawAuthority == null) { "电子书包含外部章节。" }
        val resolved = URI("/" + parent).resolve(relative).normalize()
        require(resolved.path.startsWith('/') && !resolved.path.startsWith("/../")) { "电子书路径无效。" }
        return safePath(resolved.path.removePrefix("/"))
    }
    private fun xml(bytes: ByteArray, visit: (XmlPullParser) -> Unit) {
        val text = bytes.toString(Charsets.UTF_8).replace("\u0000", "")
        require(!text.contains("<!DOCTYPE", true) && !text.contains("<!ENTITY", true)) { "电子书包含不支持的 XML 声明。" }
        val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        parser.setInput(ByteArrayInputStream(bytes), null)
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) { if (event == XmlPullParser.START_TAG) visit(parser); event = parser.next() }
    }
    suspend fun epub(input: java.io.InputStream): OfflineDocument {
        val resources = linkedMapOf<String, ByteArray>(); var total = 0; var count = 0
        ZipInputStream(input).use { zip ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = zip.nextEntry ?: break
                require(++count <= 2048) { "电子书文件过多，无法在 App 中打开。" }
                val name = safePath(entry.name.removeSuffix("/"))
                if (entry.isDirectory) continue
                require(name !in resources) { "电子书包含重复文件。" }
                require(entry.size <= maxEntryBytes) { "电子书单个文件超过 8 MB。" }
                val bytes = bounded(zip, maxEntryBytes)
                total += bytes.size; require(total <= maxBookBytes) { "电子书展开后超过 64 MB。" }
                resources[name] = bytes
            }
        }
        val container = resources["META-INF/container.xml"] ?: error("电子书缺少目录信息。")
        var packagePath: String? = null
        xml(container) { if (it.name == "rootfile" && packagePath == null) packagePath = it.getAttributeValue(null, "full-path")?.let(::safePath) }
        val packageName = packagePath ?: error("电子书缺少内容目录。")
        val manifest = linkedMapOf<String, Pair<String, String>>(); val order = mutableListOf<String>()
        xml(resources[packageName] ?: error("电子书目录文件不存在。")) { parser ->
            when (parser.name) {
                "item" -> {
                    val id = parser.getAttributeValue(null, "id"); val href = parser.getAttributeValue(null, "href"); val type = parser.getAttributeValue(null, "media-type")
                    if (id != null && href != null && type != null) manifest[id] = resolve(packageName, href) to type
                }
                "itemref" -> if (parser.getAttributeValue(null, "linear") != "no") parser.getAttributeValue(null, "idref")?.let(order::add)
            }
        }
        val chapters = order.mapNotNull { manifest[it] }.mapIndexed { index, (path, mime) ->
            require(mime in setOf("application/xhtml+xml", "text/html") && resources.containsKey(path)) { "电子书章节格式不受支持。" }
            val html = AttachmentTextEncoding.Automatic.decode(resources.getValue(path)) ?: error("无法读取电子书文字编码。")
            val title = Regex("(?is)<title[^>]*>(.*?)</title>").find(html)?.groupValues?.get(1)?.let { android.text.Html.fromHtml(it, 0).toString().trim() }.orEmpty()
            DocumentChapter(path, title.ifEmpty { "${index + 1}" })
        }
        require(chapters.isNotEmpty()) { "电子书没有可阅读的章节。" }
        resources["META-INF/encryption.xml"]?.let { encrypted ->
            val protected = mutableSetOf<String>()
            xml(encrypted) { if (it.name == "CipherReference") it.getAttributeValue(null, "URI")?.let { uri -> protected += safePath(URI(uri).path) } }
            require(chapters.none { it.path in protected }) { "这本电子书的正文已加密，无法在 App 中打开。" }
            protected.forEach(resources::remove)
        }
        return OfflineDocument(chapters, resources, manifest.values.associate { it.first to it.second })
    }
    suspend fun bounded(input: java.io.InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream(); val buffer = ByteArray(32 * 1024)
        while (true) { currentCoroutineContext().ensureActive(); val count = input.read(buffer); if (count < 0) break
            require(output.size().toLong() + count <= limit) { "文档过大，无法在 App 中打开。" }; output.write(buffer, 0, count) }
        return output.toByteArray()
    }
    suspend fun load(context: Context, uri: Uri, extension: String): OfflineDocument = withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(uri)?.use { input ->
            if (extension == "epub") return@use epub(input)
            val bytes = bounded(input, maxEntryBytes)
            val text = if (extension == "rtf") null else AttachmentTextEncoding.Automatic.decode(bytes) ?: error("无法识别文档文字编码。")
            var warnings = emptyList<String>()
            val html = when (extension) {
                "md", "markdown" -> org.commonmark.renderer.html.HtmlRenderer.builder().escapeHtml(true).sanitizeUrls(true).build()
                    .render(org.commonmark.parser.Parser.builder().build().parse(text.orEmpty()))
                "rtf" -> RtfDocument.read(bytes).let { warnings = it.warnings; it.html }
                else -> text.orEmpty()
            }
            OfflineDocument(listOf(DocumentChapter("index.html", "")), mapOf("index.html" to html.toByteArray()), mapOf("index.html" to "text/html"), warnings)
        } ?: error("无法读取附件。")
    }
    fun secureHtml(body: String, fontPx: Int, ink: String, canvas: String): ByteArray {
        val policy = "default-src 'none'; img-src data: https://simo-attachment.invalid; style-src 'unsafe-inline' https://simo-attachment.invalid; font-src data: https://simo-attachment.invalid; script-src 'none'; frame-src 'none'; object-src 'none'; connect-src 'none'; form-action 'none'; base-uri 'none'"
        val head = "<meta http-equiv=\"Content-Security-Policy\" content=\"$policy\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><style>html{background:$canvas;color:$ink;font-size:${fontPx}px}body{margin:16px;overflow-wrap:anywhere;line-height:1.55}img,svg,video{max-width:100%;height:auto}pre{white-space:pre-wrap}table{max-width:100%}a{color:inherit}body *{max-width:100%}</style>"
        // The first policy cannot be weakened by later metadata in a document.
        return ("<!doctype html><html><head>$head</head><body>$body</body></html>").toByteArray()
    }
}

@Composable
internal fun AttachmentDocumentReader(uri: Uri, extension: String, id: Long, repository: SimoRepository, settings: Map<String, String>, modifier: Modifier = Modifier,
                                      onOpenExternally: (() -> Unit)? = null, openingExternally: Boolean = false) {
    val context = LocalContext.current; val t = LocalStrings.current; val scope = rememberCoroutineScope()
    var document by remember(uri) { mutableStateOf<OfflineDocument?>(null) }; var failure by remember(uri) { mutableStateOf<String?>(null) }
    var chapter by remember(id) { mutableIntStateOf(settings["attachment.document.chapter.$id"]?.toIntOrNull() ?: 0) }
    var choosing by remember { mutableStateOf(false) }; var webView by remember { mutableStateOf<WebView?>(null) }
    LaunchedEffect(uri, extension) { try { document = AttachmentDocuments.load(context, uri, extension); chapter = chapter.coerceIn(0, document!!.chapters.lastIndex) }
        catch (cancelled: CancellationException) { throw cancelled } catch (e: Exception) { failure = e.message } }
    val fontPx = (17 * LocalDensity.current.fontScale).toInt().coerceAtLeast(12)
    val ink = "#%06X".format(SimoTheme.colors.ink.toArgb() and 0xFFFFFF)
    val canvas = "#%06X".format(SimoTheme.colors.background.toArgb() and 0xFFFFFF)
    DisposableEffect(uri) { onDispose { webView?.apply { stopLoading(); destroy() }; webView = null } }
    Column(modifier.fillMaxWidth()) {
        val book = document
        when {
            failure != null -> SimoText(t.text(failure.orEmpty()), Modifier.padding(20.dp))
            book == null -> SimoControlText(t.text("正在读取…"), Modifier.padding(20.dp))
            else -> {
                if (book.warnings.isNotEmpty()) Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    book.warnings.forEach { SimoText(t.text(it), style = SimoTheme.typography.caption) }
                    onOpenExternally?.let { SimoPillButton(t.text("用本机应用查看完整文件"), it, enabled = !openingExternally) }
                }
                if (book.chapters.size > 1) SimoActionRow(t.text("章节"), subtitle = "${chapter + 1} / ${book.chapters.size} · ${book.chapters[chapter].title}", onClick = { choosing = true })
                val path = book.chapters[chapter].path
                key(uri, path, fontPx, ink, canvas) {
                    AndroidView(factory = { ctx -> WebView(ctx).apply {
                        webView = this
                        this.settings.javaScriptEnabled = false; this.settings.domStorageEnabled = false
                        this.settings.allowFileAccess = false; this.settings.allowContentAccess = false; this.settings.blockNetworkLoads = true
                        this.settings.setSupportMultipleWindows(false); this.settings.setSupportZoom(true); this.settings.builtInZoomControls = true; this.settings.displayZoomControls = false
                        this.settings.mediaPlaybackRequiresUserGesture = true
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) = true
                            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse {
                                val requestUri = request?.url
                                val resourcePath = requestUri?.path?.removePrefix("/")
                                val data = if (requestUri?.scheme == "https" && requestUri.host == "simo-attachment.invalid") book.resources[resourcePath] else null
                                if (data == null) return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                                val mime = book.mimeTypes[resourcePath] ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(resourcePath?.substringAfterLast('.')) ?: "application/octet-stream"
                                return WebResourceResponse(mime, null, ByteArrayInputStream(data))
                            }
                        }
                        val raw = AttachmentTextEncoding.Automatic.decode(book.resources.getValue(path)).orEmpty()
                        loadDataWithBaseURL(AttachmentDocuments.origin + path, AttachmentDocuments.secureHtml(raw, fontPx, ink, canvas).toString(Charsets.UTF_8), "text/html", "UTF-8", null)
                    } }, modifier = Modifier.weight(1f).fillMaxWidth(), onRelease = { it.stopLoading(); it.destroy(); if (webView === it) webView = null })
                }
            }
        }
    }
    if (choosing) SimoChoiceDialog(t.text("章节"), { choosing = false }, detent = SimoSheetDetent.Large) {
        document?.chapters?.forEachIndexed { index, item -> ChoiceRow("${index + 1} · ${item.title}", index == chapter) {
            chapter = index; choosing = false
            if(id!=0L) scope.launch { try { repository.setPreference("attachment.document.chapter.$id", index.toString()) } catch (e: Exception) { failure = e.message } }
        } }
    }
}
