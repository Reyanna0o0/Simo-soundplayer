@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package io.github.reyanna.simo.network

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import io.github.reyanna.simo.data.NetworkSource
import io.github.reyanna.simo.data.NetworkTrackResource
import io.github.reyanna.simo.data.SimoRepository
import io.github.reyanna.simo.data.SourceKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class NetworkResourceAccess(private val credentials: CredentialProvider) {
    suspend fun list(source: NetworkSource, path: String = ""): List<NetworkEntry> = cancellable { token ->
        validateNetworkSource(source)
        when (source.kind) {
            SourceKind.WEBDAV -> HttpResourceAccess(source, credentials, token).list(path)
            SourceKind.SMB -> SmbResourceAccess(source, credentials, token).use { it.list(path) }
            SourceKind.HTTP -> {
                if (path.isNotEmpty()) throw NetworkAccessException(NetworkFailure.INVALID_PATH)
                val file = source.directHttpPath ?: throw NetworkAccessException(NetworkFailure.INVALID_ADDRESS)
                val metadata = HttpResourceAccess(source, credentials, token).inspect(file)
                listOf(NetworkEntry(file, file.substringAfterLast('/'), false, metadata.revision, metadata.mimeType))
            }
            else -> throw NetworkAccessException(NetworkFailure.INVALID_ADDRESS)
        }
    }

    suspend fun inspect(source: NetworkSource, path: String): NetworkMetadata = cancellable { token ->
        when (source.kind) {
            SourceKind.SMB -> SmbResourceAccess(source, credentials, token).use { it.inspect(path) }
            SourceKind.HTTP, SourceKind.WEBDAV -> HttpResourceAccess(source, credentials, token).inspect(path)
            else -> throw NetworkAccessException(NetworkFailure.INVALID_ADDRESS)
        }
    }

    internal fun open(source: NetworkSource, resource: NetworkTrackResource, token: NetworkCancellation): NetworkReadSession {
        if (resource.sourceId != source.id) throw NetworkAccessException(NetworkFailure.INVALID_PATH)
        return when (source.kind) {
            SourceKind.SMB -> {
                val smb = SmbResourceAccess(source, credentials, token)
                try { smb.open(resource.relativePath, resource.expectedRevision) } catch (failure: Exception) { smb.close(); throw failure }
            }
            SourceKind.HTTP, SourceKind.WEBDAV -> {
                val http = HttpResourceAccess(source, credentials, token)
                val initial = http.inspect(resource.relativePath)
                requireUnchanged(resource.expectedRevision, initial.revision)
                object : NetworkReadSession {
                    override val metadata = initial
                    override fun readRange(offset: Long, length: Int) = http.readRange(resource.relativePath, offset, length, initial.revision)
                    override fun close() { token.cancel() }
                }
            }
            else -> throw NetworkAccessException(NetworkFailure.INVALID_ADDRESS)
        }
    }

    /** A scan owns one connection. Playback keeps its own session and is never queued behind a full refresh. */
    internal suspend fun <T> withListing(source:NetworkSource, block:(io.github.reyanna.simo.catalog.Listing)->T):T = cancellable { token ->
        validateNetworkSource(source)
        var smb:SmbResourceAccess?=null
        val dav=if(source.kind==SourceKind.WEBDAV) HttpResourceAccess(source,credentials,token) else null
        try {
            if (source.kind==SourceKind.SMB) smb=SmbResourceAccess(source,credentials,token)
            block(io.github.reyanna.simo.catalog.Listing { path ->
                token.check()
                smb?.list(path) ?: dav?.list(path) ?: throw NetworkAccessException(NetworkFailure.INVALID_ADDRESS)
            })
        } finally { smb?.close() }
    }

    internal suspend fun copyPreview(source:NetworkSource, resource:NetworkTrackResource, dest:java.io.File) = cancellable { token ->
        validateNetworkSource(source)
        if (source.kind == SourceKind.WEBDAV) {
            require(source.id == resource.sourceId)
            return@cancellable HttpResourceAccess(source, credentials, token).copyPreview(resource, dest)
        }
        open(source,resource,token).use { session ->
            val size=session.metadata.revision.size ?: resource.byteCount ?: throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
            if (size !in 0..512L*1024*1024 || dest.parentFile!!.usableSpace < size + 32L*1024*1024)
                throw NetworkAccessException(NetworkFailure.LIMIT)
            dest.outputStream().buffered().use { out ->
                var offset=0L
                while (offset<size) {
                    token.check()
                    val need=minOf(size-offset,524288L).toInt()
                    val bytes=session.readRange(offset,need)
                    if (bytes.isEmpty() || bytes.size>need) throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
                    out.write(bytes)
                    offset+=bytes.size
                }
            }
        }
    }

    private suspend fun <T> cancellable(block: (NetworkCancellation) -> T): T = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            val token = NetworkCancellation()
            continuation.invokeOnCancellation { token.cancel() }
            try { val value = block(token); if (continuation.isActive) continuation.resume(value) }
            catch (failure: Exception) { if (continuation.isActive) continuation.resumeWithException(failure) }
            finally { token.cancel() }
        }
    }
}

/** Network locators contain only a database ID; no endpoint or credential is in the media URI. */
fun createSimoDataSourceFactory(
    context: Context,
    repository: SimoRepository,
    credentials: CredentialProvider = CredentialStore(context),
): DataSource.Factory {
    val access = NetworkResourceAccess(credentials)
    return DataSource.Factory {
        val network = NetworkTrackDataSource(access,
            resolve = { trackId, attachment ->
                val resource = runBlocking { if (attachment) repository.networkAttachmentResource(trackId) else repository.networkTrackResource(trackId) } ?: throw NetworkAccessException(NetworkFailure.NOT_FOUND)
                val source = repository.state.value.networkSources.firstOrNull { it.id == resource.sourceId && it.enabled }
                    ?: throw NetworkAccessException(NetworkFailure.UNAVAILABLE)
                source to resource
            },
            isCurrent = { source -> repository.state.value.networkSources.any { it.id == source.id && it.enabled && it.revision == source.revision } })
        val local = DefaultDataSource.Factory(context).createDataSource()
        object : DataSource {
            private var selected: DataSource? = null
            override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) { network.addTransferListener(transferListener); local.addTransferListener(transferListener) }
            override fun open(dataSpec: DataSpec): Long {
                // HTTP resources must be registered so their per-source cleartext and
                // credential policy cannot be bypassed through a raw playback URI.
                if (dataSpec.uri.scheme in setOf("http", "https", "smb")) throw NetworkAccessException(NetworkFailure.INVALID_ADDRESS)
                selected = if (dataSpec.uri.scheme == "simo-network") network else local
                return selected!!.open(dataSpec)
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = checkNotNull(selected).read(buffer, offset, length)
            override fun getUri(): Uri? = selected?.uri
            override fun getResponseHeaders(): Map<String, List<String>> = selected?.responseHeaders.orEmpty()
            override fun close() { try { selected?.close() } finally { selected = null } }
        }
    }
}

/** Reopen a timed-out transport once at the same offset. Never weaken revision or cancellation checks. */
internal class PlaybackRanges(
    initial: NetworkReadSession,
    private val reopen: () -> NetworkReadSession,
    private val checkCurrent: () -> Unit,
) : java.io.Closeable {
    private var session = initial
    private val revision = initial.metadata.revision
    private var retryAvailable = true
    private var window = 128 * 1024
    fun next(offset: Long, remaining: Long): ByteArray {
        checkCurrent()
        val length = minOf(remaining, window.toLong()).toInt()
        val bytes = try { session.readRange(offset, length) }
        catch (failure: NetworkAccessException) {
            if (!retryAvailable || failure.reason !in setOf(NetworkFailure.TIMEOUT, NetworkFailure.UNAVAILABLE)) throw failure
            retryAvailable = false
            session.close()
            checkCurrent()
            session = reopen()
            checkCurrent()
            val current = session.metadata.revision
            if (revision.size != current.size || (revision.etag != null && revision.etag != current.etag) ||
                (revision.modifiedAtMs != null && revision.modifiedAtMs != current.modifiedAtMs))
                throw NetworkAccessException(NetworkFailure.CHANGED)
            requireUnchanged(revision, current)
            session.readRange(offset, length)
        }
        checkCurrent()
        if (bytes.size != length) throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
        window = minOf(window * 2, HttpResourceAccess.MAX_RANGE_BYTES)
        return bytes
    }
    override fun close() = session.close()
}

private class NetworkTrackDataSource(
    private val access: NetworkResourceAccess,
    private val resolve: (Long, Boolean) -> Pair<NetworkSource, NetworkTrackResource>,
    private val isCurrent: (NetworkSource) -> Boolean,
) : BaseDataSource(true) {
    @Volatile private var token = NetworkCancellation()
    @Volatile private var session: PlaybackRanges? = null
    private var source: NetworkSource? = null
    private var currentUri: Uri? = null
    private var offset = 0L
    private var remaining = 0L
    private var chunk = ByteArray(0)
    private var chunkOffset = 0
    private var started = false

    override fun open(dataSpec: DataSpec): Long {
        close()
        token = NetworkCancellation()
        val operation = token
        transferInitializing(dataSpec)
        val uri = dataSpec.uri
        if (uri.host !in setOf("track","attachment") || uri.pathSegments.size != 1 || uri.query != null || uri.fragment != null) throw NetworkAccessException(NetworkFailure.INVALID_PATH)
        val id = uri.lastPathSegment?.toLongOrNull()?.takeIf { it > 0 } ?: throw NetworkAccessException(NetworkFailure.INVALID_PATH)
        val resolved = resolve(id, uri.host=="attachment")
        operation.check()
        val opened = access.open(resolved.first, resolved.second, operation)
        try {
            operation.check()
            val total = opened.metadata.revision.size ?: throw NetworkAccessException(NetworkFailure.RANGE_UNSUPPORTED)
            if (dataSpec.position < 0 || dataSpec.position > total) throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
            if (resolved.second.byteCount != null && resolved.second.byteCount != total) throw NetworkAccessException(NetworkFailure.CHANGED)
            val available = total - dataSpec.position
            remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) available else minOf(available, dataSpec.length)
            source = resolved.first
            session = PlaybackRanges(opened, { access.open(resolved.first, resolved.second, operation) }) {
                operation.check()
                if (!isCurrent(resolved.first)) throw NetworkAccessException(NetworkFailure.CHANGED)
            }
            currentUri = uri; offset = dataSpec.position
            started = true; transferStarted(dataSpec)
            return remaining
        } catch (failure: Exception) { opened.close(); throw failure }
    }

    override fun read(buffer: ByteArray, targetOffset: Int, length: Int): Int {
        require(targetOffset >= 0 && length >= 0 && targetOffset <= buffer.size - length)
        if (length == 0) return 0
        token.check()
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val currentSource = source ?: throw NetworkAccessException(NetworkFailure.UNAVAILABLE)
        if (!isCurrent(currentSource)) throw NetworkAccessException(NetworkFailure.CHANGED)
        if (chunkOffset == chunk.size) {
            chunk = (session ?: throw NetworkAccessException(NetworkFailure.CANCELLED)).next(offset, remaining)
            chunkOffset = 0
        }
        token.check()
        if (!isCurrent(currentSource)) throw NetworkAccessException(NetworkFailure.CHANGED)
        val copied = minOf(length, chunk.size - chunkOffset, remaining.toInt().takeIf { remaining <= Int.MAX_VALUE } ?: Int.MAX_VALUE)
        chunk.copyInto(buffer, targetOffset, chunkOffset, chunkOffset + copied)
        chunkOffset += copied; offset += copied; remaining -= copied
        bytesTransferred(copied)
        return copied
    }

    override fun getUri(): Uri? = currentUri
    override fun close() {
        token.cancel()
        val opened = session; session = null
        try { opened?.close() } finally {
            source = null; currentUri = null; remaining = 0; chunk = ByteArray(0); chunkOffset = 0
            if (started) { started = false; transferEnded() }
        }
    }
}
