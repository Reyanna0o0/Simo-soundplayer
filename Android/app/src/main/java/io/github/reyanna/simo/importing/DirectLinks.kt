package io.github.reyanna.simo.importing

import android.content.Context
import android.text.Html
import io.github.reyanna.simo.data.*
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Response

private suspend fun <T> Call.consumeResponse(block: suspend (Response) -> T): T = coroutineScope {
    val call = this@consumeResponse
    val cancellation = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
    try { withContext(Dispatchers.IO) { call.execute().use { block(it) } } }
    finally { cancellation.cancel() }
}

data class SoundgasmPreview(val sourceUrl: String, val title: String, val uploader: String, val description: String, val audioUrl: String, val explicitCredits: String = "")

object DirectLinkValidator {
    fun canonical(input: String, host: String): String {
        val uri = URI(input.trim())
        require(uri.scheme?.lowercase() in setOf("http", "https") && uri.host?.lowercase() in setOf(host, "www.$host") && uri.userInfo == null && uri.port == -1) { "请输入作品的完整直链。" }
        val pieces = uri.rawPath.orEmpty().removePrefix("/").split('/')
        require(pieces.size == 3 && pieces[0] == "u") { "请粘贴单个作品的完整链接，不能使用主页或账号页。" }
        pieces.drop(1).forEach { piece ->
            val decoded = URLDecoder.decode(piece.replace("+", "%2B"), "UTF-8")
            require(decoded.isNotBlank() && decoded != "." && decoded != ".." && decoded.none { it == '/' || it == '\\' || Character.isISOControl(it) }) { "作品链接路径无效。" }
        }
        return "https://$host/${pieces.joinToString("/")}"
    }
}

class SoundgasmImporter(private val context: Context, private val repository: SimoRepository) {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    suspend fun preview(input: String): SoundgasmPreview = withContext(Dispatchers.IO) {
        val canonical = DirectLinkValidator.canonical(input, "soundgasm.net")
        val html = client.newCall(Request.Builder().url(canonical).header("User-Agent", "Simo/0.1.5 Android").build()).consumeResponse { response ->
            require(response.isSuccessful) { "无法读取 Soundgasm 页面。" }
            val body = response.body ?: error("页面内容为空。")
            require(body.contentLength() <= 2 * 1024 * 1024) { "页面过大。" }
            body.byteStream().use { inputStream -> String(inputStream.readBounded(2 * 1024 * 1024), Charsets.UTF_8) }
        }
        fun capture(pattern: String) = Regex(pattern, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(html)?.groupValues?.get(1)
        fun plain(value: String) = Html.fromHtml(value.replace(Regex("(?is)<(script|style)\\b[^>]*>.*?</\\1\\s*>"), ""), Html.FROM_HTML_MODE_LEGACY).toString().trim()
        val title = capture("<div\\b[^>]*\\bclass\\s*=\\s*[\"'][^\"']*\\bjp-title\\b[^\"']*[\"'][^>]*>(.*?)</div\\s*>")?.let(::plain)
        val audio = capture("\\bm4a\\s*:\\s*[\"'](https://media\\.soundgasm\\.net/sounds/[^\"'\\s]+)[\"']")
        require(!title.isNullOrBlank() && audio != null) { "没有读到 Soundgasm 音频，页面可能已失效或需要登录。尚未导入。" }
        val url = audio.toHttpUrl()
        require(url.host == "media.soundgasm.net" && url.encodedPath.startsWith("/sounds/") && url.encodedPath.endsWith(".m4a") && url.username.isEmpty() && url.password.isEmpty() && url.port == 443)
        val description = capture("<div\\b[^>]*\\bclass\\s*=\\s*[\"'][^\"']*\\bjp-description\\b[^\"']*[\"'][^>]*>(.*?)</div\\s*>")?.let(::plain).orEmpty()
        SoundgasmPreview(canonical, title, URI(canonical).path.split('/')[2], description, audio)
    }
    suspend fun commit(preview: SoundgasmPreview, libraryKind: LibraryKind, creatorId: Long? = null,
        onProgress: (received: Long, total: Long?) -> Unit = { _, _ -> }): Long = withContext(Dispatchers.IO) {
        require(repository.workForDirectLink("soundgasm", preview.sourceUrl, libraryKind) == null) { "这个 Soundgasm 链接已在所选媒体库中，已有作品保持原样。" }
        require(DirectLinkValidator.canonical(preview.sourceUrl, "soundgasm.net") == preview.sourceUrl)
        val audio = preview.audioUrl.toHttpUrl()
        require(audio.scheme == "https" && audio.host == "media.soundgasm.net" && audio.encodedPath.startsWith("/sounds/") && audio.encodedPath.endsWith(".m4a") && audio.username.isEmpty() && audio.password.isEmpty() && audio.port == 443) { "音频链接无效。" }
        val limit = 2L * 1024 * 1024 * 1024
        val relative = "Audio/${UUID.randomUUID()}.m4a"
        val destination = repository.ownedAsset(relative).apply { parentFile?.mkdirs() }
        var committed = false
        try {
            val call = client.newCall(Request.Builder().url(preview.audioUrl).build())
            call.consumeResponse { response ->
                    require(response.isSuccessful) { "音频下载失败。" }
                    val body = response.body ?: error("音频内容为空。")
                    val total = body.contentLength().takeIf { it >= 0 }
                    require(total == null || total <= limit) { "音频超过 2 GB，尚未导入。" }
                    var bytes = 0L; var lastProgress = 0L
                    onProgress(0, total)
                    body.byteStream().use { input -> destination.outputStream().use { output ->
                        val buffer = ByteArray(1024 * 1024)
                        while (true) { ensureActive(); val n = input.read(buffer); if (n < 0) break
                            bytes += n; require(bytes <= limit) { "音频超过 2 GB，尚未导入。" }; require(destination.parentFile!!.usableSpace > 256L * 1024 * 1024) { "本机可用空间不足。" }; output.write(buffer, 0, n)
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - lastProgress >= 100) { lastProgress = now; onProgress(bytes, total) }
                        }
                    } }
                    onProgress(bytes, total)
                    require(bytes > 0 && (body.contentLength() < 0 || body.contentLength() == bytes)) { "音频未完整下载。" }
            }
            val source = repository.ensureLocalSource("Soundgasm", repository.assetsDirectory.absolutePath)
            ensureActive()
            withContext(NonCancellable) {
                val work = repository.importWork(WorkRecord(title = preview.title, sourceId = source, libraryKind = libraryKind, creatorId = creatorId.takeIf { libraryKind == LibraryKind.PERSONAL },
                    folderPath = destination.path, folderRelativePath = relative), listOf(TrackRecord(fileName = preview.title + ".m4a",
                    filePath = destination.path, fileType = "m4a", title = preview.title, assetRelativePath = relative, fileSize = destination.length())),
                    directLink = DirectLinkImport("soundgasm", preview.sourceUrl, JSONObject().put("site", "soundgasm")
                        .put("sourceURL", preview.sourceUrl).put("uploadAccount", preview.uploader).put("title", preview.title)
                        .put("description", preview.description).put("explicitCredits", preview.explicitCredits).toString()))
                committed = true
                work
            }
        } finally { if (!committed) destination.delete() }
    }
}
