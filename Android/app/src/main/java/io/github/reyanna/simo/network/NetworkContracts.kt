package io.github.reyanna.simo.network

import io.github.reyanna.simo.data.NetworkSource
import io.github.reyanna.simo.data.ResourceRevision
import io.github.reyanna.simo.data.SourceKind
import java.io.Closeable
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

enum class NetworkFailure { INVALID_ADDRESS, INVALID_PATH, AUTHENTICATION, PERMISSION, NOT_FOUND, CHANGED, RANGE_UNSUPPORTED, INVALID_RESPONSE, LIMIT, CANCELLED, UNAVAILABLE, TIMEOUT }

class NetworkAccessException(val reason: NetworkFailure) : IOException(when (reason) {
    NetworkFailure.INVALID_ADDRESS -> "网络地址或连接选项无效。"
    NetworkFailure.INVALID_PATH -> "网络文件路径无效或超出所选目录。"
    NetworkFailure.AUTHENTICATION -> "请重新输入网络来源的用户名和密码。"
    NetworkFailure.PERMISSION -> "服务器拒绝访问此文件或目录。"
    NetworkFailure.NOT_FOUND -> "网络文件不存在，请检查来源或重新关联。"
    NetworkFailure.CHANGED -> "网络文件或来源已改变，请重新核对后再播放。"
    NetworkFailure.RANGE_UNSUPPORTED -> "服务器没有正确支持分段读取，暂时无法流式播放。"
    NetworkFailure.INVALID_RESPONSE -> "服务器返回的文件信息或内容无效。"
    NetworkFailure.LIMIT -> "目录或响应过大，请选择更小的目录。"
    NetworkFailure.CANCELLED -> "网络操作已取消。"
    NetworkFailure.UNAVAILABLE -> "网络来源暂时不可用，请检查连接。"
    NetworkFailure.TIMEOUT -> "网络连接超时，请重试。"
})

data class NetworkMetadata(val revision: ResourceRevision, val isDirectory: Boolean = false, val mimeType: String? = null)
data class NetworkEntry(val relativePath: String, val name: String, val isDirectory: Boolean,
                        val revision: ResourceRevision = ResourceRevision(), val mimeType: String? = null)

class NetworkCredential(val username: String, password: CharArray, val domain: String = "") : Closeable {
    val password: CharArray = password.copyOf()
    override fun close() { password.fill('\u0000') }
    override fun toString() = "NetworkCredential(<redacted>)"
}

fun interface CredentialProvider { fun get(reference: String?): NetworkCredential? }

class NetworkCancellation {
    private val cancelled = AtomicBoolean(false)
    private val ids = AtomicInteger()
    private val callbacks = ConcurrentHashMap<Int, () -> Unit>()
    fun check() { if (cancelled.get() || Thread.currentThread().isInterrupted) throw NetworkAccessException(NetworkFailure.CANCELLED) }
    fun register(callback: () -> Unit): Closeable {
        val id = ids.incrementAndGet()
        callbacks[id] = callback
        if (cancelled.get()) callbacks.remove(id)?.let { runCatching(it) }
        return Closeable { callbacks.remove(id) }
    }
    fun cancel() {
        if (cancelled.compareAndSet(false, true)) {
            callbacks.values.forEach { runCatching(it) }
            callbacks.clear()
        }
    }
}

internal interface NetworkReadSession : Closeable {
    val metadata: NetworkMetadata
    fun readRange(offset: Long, length: Int): ByteArray
}

internal fun requireUnchanged(expected: ResourceRevision?, actual: ResourceRevision) {
    if (expected == null) return
    if ((expected.size != null && actual.size != null && expected.size != actual.size) ||
        (expected.etag != null && actual.etag != null && expected.etag != actual.etag) ||
        (expected.modifiedAtMs != null && actual.modifiedAtMs != null && expected.modifiedAtMs != actual.modifiedAtMs) ||
        (expected.contentHash != null && actual.contentHash != null && expected.contentHash != actual.contentHash)) {
        throw NetworkAccessException(NetworkFailure.CHANGED)
    }
}

internal fun relativeComponents(path: String): List<String> {
    if (path.isEmpty()) return emptyList()
    val parts = path.split('/')
    parts.forEach(::validateComponent)
    return parts
}

internal fun validateComponent(component: String) {
    if (component.isEmpty() || component == "." || component == ".." || component.any { it == '/' || it == '\\' || it.code < 32 }) {
        throw NetworkAccessException(NetworkFailure.INVALID_PATH)
    }
    if ('%' in component) {
        val again = runCatching { URLDecoder.decode(component.replace("+", "%2B"), "UTF-8") }.getOrNull()
        if (again != null && again != component && (again == "." || again == ".." || again.any { it == '/' || it == '\\' || it.code < 32 })) {
            throw NetworkAccessException(NetworkFailure.INVALID_PATH)
        }
    }
}

internal fun endpointComponents(uri: URI): List<String> {
    val raw = uri.rawPath.orEmpty()
    val parts = raw.removePrefix("/").removeSuffix("/")
    if (parts.isEmpty()) return emptyList()
    return parts.split('/').map { part ->
        val decoded = try { URLDecoder.decode(part.replace("+", "%2B"), "UTF-8") }
        catch (_: IllegalArgumentException) { throw NetworkAccessException(NetworkFailure.INVALID_PATH) }
        validateComponent(decoded); decoded
    }
}

fun validateNetworkSource(source: NetworkSource) {
    val uri = try { URI(source.endpoint) } catch (_: Exception) { throw NetworkAccessException(NetworkFailure.INVALID_ADDRESS) }
    if (source.name.isBlank() || uri.host.isNullOrBlank() || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) {
        throw NetworkAccessException(NetworkFailure.INVALID_ADDRESS)
    }
    val components = endpointComponents(uri)
    when (source.kind) {
        SourceKind.SMB -> if (uri.scheme != "smb" || components.isEmpty()) throw NetworkAccessException(NetworkFailure.INVALID_ADDRESS)
        SourceKind.HTTP, SourceKind.WEBDAV -> {
            if (uri.scheme !in setOf("http", "https") || (uri.scheme == "http" && !source.allowsInsecureHttp)) throw NetworkAccessException(NetworkFailure.INVALID_ADDRESS)
            source.directHttpPath?.let(::relativeComponents)
        }
        else -> throw NetworkAccessException(NetworkFailure.INVALID_ADDRESS)
    }
    if (!source.enabled) throw NetworkAccessException(NetworkFailure.UNAVAILABLE)
}
