package io.github.reyanna.simo.network

import io.github.reyanna.simo.data.NetworkSource
import io.github.reyanna.simo.data.ResourceRevision
import okhttp3.Call
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.ForwardingSource
import okio.buffer
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.SocketTimeoutException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

internal class HttpPathScope(endpoint: String) {
    private val components = endpointComponents(URI(endpoint))
    val root = endpoint.toHttpUrl().newBuilder().apply { if (!endpoint.endsWith('/')) addPathSegment("") }.build()

    fun url(path: String, directory: Boolean = false): HttpUrl = root.newBuilder().apply {
        relativeComponents(path).forEach(::addPathSegment)
        if (directory && path.isNotEmpty()) addPathSegment("")
    }.build()

    fun contains(url: HttpUrl): Boolean = try {
        val parts = endpointComponents(url.toUri())
        url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null &&
            root.scheme == url.scheme && root.host == url.host && root.port == url.port &&
            parts.size >= components.size && parts.take(components.size) == components
    } catch (_: Exception) { false }

    fun directChild(href: String, requested: String): String? {
        // Validate raw components before HttpUrl can normalize any traversal.
        val uri = try { URI(href) } catch (_: Exception) { throw NetworkAccessException(NetworkFailure.INVALID_PATH) }
        endpointComponents(uri)
        val requestedUrl = url(requested, directory = true)
        val resolved = requestedUrl.resolve(href) ?: throw NetworkAccessException(NetworkFailure.INVALID_PATH)
        if (!contains(resolved)) throw NetworkAccessException(NetworkFailure.INVALID_PATH)
        val parent = endpointComponents(requestedUrl.toUri())
        val child = endpointComponents(resolved.toUri())
        if (child == parent) return null
        if (child.size != parent.size + 1 || child.take(parent.size) != parent) throw NetworkAccessException(NetworkFailure.INVALID_PATH)
        return (relativeComponents(requested) + child.last()).joinToString("/")
    }
}

internal data class HttpByteRange(val start: Long, val end: Long, val total: Long) {
    companion object {
        fun parse(value: String?): HttpByteRange {
            val match = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matchEntire(value.orEmpty().trim())
                ?: throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
            val values = match.groupValues.drop(1).map { it.toLongOrNull() ?: throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE) }
            val range = HttpByteRange(values[0], values[1], values[2])
            if (range.start < 0 || range.end < range.start || range.total <= range.end) throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
            return range
        }
    }
}

internal class HttpResourceAccess(
    private val source: NetworkSource,
    private val credentials: CredentialProvider,
    private val cancellation: NetworkCancellation,
    private val client: OkHttpClient = CLIENT,
) {
    private val scope = HttpPathScope(source.endpoint)

    init { validateNetworkSource(source) }

    fun inspect(path: String): NetworkMetadata = execute(request("HEAD", path)).use { response ->
        checkStatus(response, 200)
        requireIdentity(response)
        metadata(response)
    }

    fun list(path: String): List<NetworkEntry> {
        val request = request("PROPFIND", path, directory = true).newBuilder()
            .header("Depth", "1")
            .method("PROPFIND", DAV_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType())).build()
        return execute(request).use { response ->
            checkStatus(response, 207)
            requireIdentity(response)
            val bytes = boundedBody(response, MAX_LIST_BYTES)
            val records = DavMultistatus.parse(bytes)
            val identities = HashSet<String>()
            records.mapNotNull { record ->
                val relative = scope.directChild(record.href, path) ?: return@mapNotNull null
                if (!identities.add(relative)) throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
                NetworkEntry(relative, relative.substringAfterLast('/'), record.metadata.isDirectory, record.metadata.revision, record.metadata.mimeType)
            }.also { if (it.size > MAX_ENTRIES) throw NetworkAccessException(NetworkFailure.LIMIT) }
        }
    }

    /** Documents are opened whole. A basic WebDAV GET works without HEAD or byte ranges.
     * The playback session still requires accurate byte ranges for seeking. */
    fun copyPreview(resource: io.github.reyanna.simo.data.NetworkTrackResource, dest: java.io.File) {
        val limit = minOf(512L * 1024 * 1024, dest.parentFile!!.usableSpace - 32L * 1024 * 1024)
        val expected = resource.expectedRevision
        if ((expected?.size ?: resource.byteCount ?: 0L) !in 0..limit) throw NetworkAccessException(NetworkFailure.LIMIT)
        execute(request("GET", resource.relativePath)).use { response ->
            checkStatus(response, 200)
            requireIdentity(response)
            val revision = metadata(response).revision
            requireUnchanged(expected, revision)
            if ((revision.size ?: 0L) !in 0..limit) throw NetworkAccessException(NetworkFailure.LIMIT)
            val input = response.body?.byteStream() ?: throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
            var total = 0L
            dest.outputStream().buffered().use { out ->
                val buffer = ByteArray(65536)
                while (true) {
                    cancellation.check()
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > limit) throw NetworkAccessException(NetworkFailure.LIMIT)
                    out.write(buffer, 0, n)
                }
            }
            requireUnchanged(expected, revision.copy(size = total))
            if (revision.size != null && revision.size != total) throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
        }
    }

    fun readRange(path: String, offset: Long, length: Int, expected: ResourceRevision): ByteArray {
        require(length in 1..MAX_RANGE_BYTES && offset >= 0 && offset <= Long.MAX_VALUE - length)
        val last = offset + length - 1
        val builder = request("GET", path).newBuilder().header("Range", "bytes=$offset-$last")
        expected.etag?.takeIf { it.startsWith('"') && it.endsWith('"') }?.let { builder.header("If-Range", it) }
        return execute(builder.build()).use { response ->
            if (response.code == 200) {
                requireUnchanged(expected, metadata(response).revision)
                throw NetworkAccessException(NetworkFailure.RANGE_UNSUPPORTED)
            }
            checkStatus(response, 206)
            requireIdentity(response)
            val range = HttpByteRange.parse(response.header("Content-Range"))
            if (range.start != offset || range.end != minOf(last, range.total - 1)) throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
            val expectedBytes = (range.end - range.start + 1).toInt()
            response.header("Content-Length")?.let {
                if (it.toLongOrNull() != expectedBytes.toLong()) throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
            }
            requireUnchanged(expected, metadata(response, range.total).revision)
            boundedBody(response, expectedBytes).also {
                if (it.size != expectedBytes) throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
            }
        }
    }

    private fun request(method: String, path: String, directory: Boolean = false): Request {
        cancellation.check()
        val builder = Request.Builder().url(scope.url(path, directory)).header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-cache").header("User-Agent", "Simo-Android/0.1.5")
        if (method == "HEAD") builder.head() else if (method == "GET") builder.get()
        source.credentialReference?.let { reference ->
            val credential = credentials.get(reference) ?: throw NetworkAccessException(NetworkFailure.AUTHENTICATION)
            credential.use {
                if (it.domain.isNotEmpty() || ':' in it.username || it.username.any { c -> c.code < 32 } || it.password.any { c -> c == '\u0000' }) throw NetworkAccessException(NetworkFailure.AUTHENTICATION)
                builder.header("Authorization", Credentials.basic(it.username, String(it.password), Charsets.UTF_8))
            }
        }
        return builder.build()
    }

    private fun execute(initial: Request): Response {
        var request = initial
        repeat(6) { hop ->
            cancellation.check()
            val call = client.newCall(request)
            val registration = cancellation.register(call::cancel)
            val response = try { call.execute() } catch (_: SocketTimeoutException) {
                registration.close(); cancellation.check(); throw NetworkAccessException(NetworkFailure.TIMEOUT)
            } catch (_: Exception) {
                registration.close(); cancellation.check(); throw NetworkAccessException(NetworkFailure.UNAVAILABLE)
            }
            // Keep cancellation active through body consumption, not only until response headers.
            val wrapped = response.newBuilder().body(response.body?.let { body -> object : okhttp3.ResponseBody() {
                private val registeredSource = object : ForwardingSource(body.source()) {
                    override fun close() { try { super.close() } finally { registration.close() } }
                }.buffer()
                override fun contentType() = body.contentType()
                override fun contentLength() = body.contentLength()
                override fun source() = registeredSource
            } }).build()
            if (response.code !in setOf(301, 302, 303, 307, 308)) return wrapped
            wrapped.use {
                val location = it.header("Location") ?: throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
                val raw = try { URI(location) } catch (_: Exception) { throw NetworkAccessException(NetworkFailure.INVALID_PATH) }
                endpointComponents(raw)
                val next = request.url.resolve(location) ?: throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
                // Reject all cross-origin/root redirects before any credentials are forwarded.
                if (!scope.contains(next) || hop == 5 || (it.code == 303 && request.method == "PROPFIND")) throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
                request = request.newBuilder().url(next).build()
            }
        }
        throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
    }

    private fun boundedBody(response: Response, maximum: Int): ByteArray {
        response.header("Content-Length")?.let {
            val size = it.toLongOrNull() ?: throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
            if (size < 0 || size > maximum) throw NetworkAccessException(NetworkFailure.LIMIT)
        }
        val body = response.body ?: throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
        try {
            return body.byteStream().use { stream ->
                val output = ByteArrayOutputStream(minOf(maximum, 65536))
                val buffer = ByteArray(16384)
                while (true) {
                    cancellation.check()
                    val count = stream.read(buffer, 0, minOf(buffer.size, maximum - output.size() + 1))
                    if (count == -1) break
                    if (count == 0) continue
                    if (output.size() + count > maximum) throw NetworkAccessException(NetworkFailure.LIMIT)
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } catch (failure: NetworkAccessException) { throw failure }
        catch (_: SocketTimeoutException) { cancellation.check(); throw NetworkAccessException(NetworkFailure.TIMEOUT) }
        catch (_: Exception) { cancellation.check(); throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE) }
    }

    private fun metadata(response: Response, total: Long? = null): NetworkMetadata {
        val length = total ?: response.header("Content-Length")?.let { it.toLongOrNull()?.takeIf { n -> n >= 0 } ?: throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE) }
        return NetworkMetadata(ResourceRevision(length, response.header("ETag"), parseHttpDate(response.header("Last-Modified"))), mimeType = response.header("Content-Type"))
    }

    private fun requireIdentity(response: Response) {
        if (response.header("Content-Encoding")?.lowercase()?.let { it != "identity" } == true) throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
    }

    private fun checkStatus(response: Response, expected: Int) {
        if (response.code == expected) return
        throw NetworkAccessException(when (response.code) { 401 -> NetworkFailure.AUTHENTICATION; 403 -> NetworkFailure.PERMISSION; 404 -> NetworkFailure.NOT_FOUND; 412, 416 -> NetworkFailure.CHANGED; else -> NetworkFailure.INVALID_RESPONSE })
    }

    companion object {
        const val MAX_RANGE_BYTES = 1_048_576
        const val MAX_LIST_BYTES = 2_097_152
        const val MAX_ENTRIES = 2000
        private const val DAV_BODY = "<?xml version=\"1.0\" encoding=\"utf-8\"?><d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/><d:getcontentlength/><d:getcontenttype/><d:getetag/><d:getlastmodified/></d:prop></d:propfind>"
        private val CLIENT = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(20, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false).build()
    }
}

internal fun parseHttpDate(value: String?): Long? = value?.let {
    runCatching { ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
}
