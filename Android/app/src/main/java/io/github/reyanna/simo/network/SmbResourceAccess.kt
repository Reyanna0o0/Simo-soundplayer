package io.github.reyanna.simo.network

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileAllInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.auth.NtlmAuthenticator
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.paths.PathResolver
import io.github.reyanna.simo.data.NetworkSource
import io.github.reyanna.simo.data.ResourceRevision
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** Pure Java SMB2/3, read-only handles, no native libraries and no DFS escape. */
internal class SmbResourceAccess(
    source: NetworkSource,
    credentials: CredentialProvider,
    private val cancellation: NetworkCancellation,
) : Closeable {
    private val endpoint = URI(source.endpoint)
    private val rootParts = endpointComponents(endpoint)
    private val root = rootParts.drop(1)
    private val client: SMBClient
    private val connection: Connection
    private val session: Session
    private val share: DiskShare
    private val cancelRegistration: Closeable

    init {
        validateNetworkSource(source)
        val builder = SmbConfig.builder().withSecurityProvider(BCSecurityProvider())
            .withAuthenticators(NtlmAuthenticator.Factory())
            .withTimeout(20, TimeUnit.SECONDS).withSoTimeout(20, TimeUnit.SECONDS)
            .withBufferSize(HttpResourceAccess.MAX_RANGE_BYTES)
            .withDfsEnabled(false).withEncryptData(source.requiresSmbEncryption)
            .withSocketFactory(CancellableSocketFactory(cancellation))
        if (source.requiresSmbEncryption) builder.withDialects(SMB2Dialect.SMB_3_1_1, SMB2Dialect.SMB_3_0_2, SMB2Dialect.SMB_3_0)
        client = SMBClient(builder.build())
        var connected: Connection? = null
        var registration: Closeable? = null
        try {
            cancellation.check()
            connection = client.connect(endpoint.host.removeSurrounding("[", "]"), if (endpoint.port == -1) 445 else endpoint.port)
            connected = connection
            registration = cancellation.register { connection.close(true) }
            cancelRegistration = registration
            val credential = credentials.get(source.credentialReference)
            if (source.credentialReference != null && credential == null) throw NetworkAccessException(NetworkFailure.AUTHENTICATION)
            val authentication = if (credential == null) AuthenticationContext.anonymous()
            else AuthenticationContext(credential.username, credential.password, credential.domain)
            try { session = connection.authenticate(authentication) }
            finally { authentication.password.fill('\u0000'); credential?.close() }
            if (source.requiresSmbEncryption && !session.shouldEncryptData()) throw NetworkAccessException(NetworkFailure.PERMISSION)
            val connectedShare = (session.connectShare(rootParts.first()) as? DiskShare) ?: throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
            // SMBJ otherwise installs a SymlinkPathResolver even with DFS disabled.
            // Keep the authenticated tree, but do not reroute reads to another host/share.
            share = DiskShare(connectedShare.smbPath, connectedShare.treeConnect, PathResolver.LOCAL)
            cancellation.check()
        } catch (failure: Exception) {
            registration?.close()
            runCatching { connected?.close(true) }
            runCatching { client.close() }
            throw translateSmbFailure(failure, cancellation)
        }
    }

    fun inspect(path: String): NetworkMetadata = safely {
        share.open(remotePath(path), setOf(AccessMask.FILE_READ_ATTRIBUTES), emptySet(), SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN, setOf(SMB2CreateOptions.FILE_OPEN_REPARSE_POINT)).use {
            metadata(it.getFileInformation(FileAllInformation::class.java))
        }
    }

    fun list(path: String): List<NetworkEntry> = safely {
        share.openDirectory(remotePath(path), setOf(AccessMask.FILE_LIST_DIRECTORY, AccessMask.FILE_READ_ATTRIBUTES),
            setOf(FileAttributes.FILE_ATTRIBUTE_DIRECTORY), SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN, setOf(SMB2CreateOptions.FILE_DIRECTORY_FILE, SMB2CreateOptions.FILE_OPEN_REPARSE_POINT)).use { directory ->
            metadata(directory.getFileInformation(FileAllInformation::class.java))
            val entries = ArrayList<NetworkEntry>()
            for (entry in directory) {
                cancellation.check()
                if (entry.fileName == "." || entry.fileName == "..") continue
                validateComponent(entry.fileName)
                if (entries.size >= HttpResourceAccess.MAX_ENTRIES) throw NetworkAccessException(NetworkFailure.LIMIT)
                val relative = (relativeComponents(path) + entry.fileName).joinToString("/")
                if ((entry.fileAttributes and 0x400L) != 0L) continue // Do not follow reparse links outside the selected root.
                entries.add(NetworkEntry(relative, entry.fileName, (entry.fileAttributes and 0x10L) != 0L,
                    ResourceRevision(size = entry.endOfFile, modifiedAtMs = entry.lastWriteTime.toEpochMillis())))
            }
            entries
        }
    }

    fun open(path: String, expected: ResourceRevision?): NetworkReadSession = safely {
        val file = share.openFile(remotePath(path), setOf(AccessMask.FILE_READ_DATA, AccessMask.FILE_READ_ATTRIBUTES),
            setOf(FileAttributes.FILE_ATTRIBUTE_NORMAL), SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN,
            setOf(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE, SMB2CreateOptions.FILE_OPEN_REPARSE_POINT))
        try {
            val initial = metadata(file.getFileInformation(FileAllInformation::class.java))
            if (initial.isDirectory) throw NetworkAccessException(NetworkFailure.INVALID_PATH)
            requireUnchanged(expected, initial.revision)
            object : NetworkReadSession {
                override val metadata = initial
                override fun readRange(offset: Long, length: Int): ByteArray = safely {
                    require(length in 1..HttpResourceAccess.MAX_RANGE_BYTES && offset >= 0)
                    val before = metadata(file.getFileInformation(FileAllInformation::class.java))
                    requireUnchanged(initial.revision, before.revision)
                    val total = initial.revision.size ?: throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
                    if (offset > total || length.toLong() > total - offset) throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
                    val bytes = ByteArray(length)
                    var read = 0
                    while (read < length) {
                        cancellation.check()
                        val count = file.read(bytes, offset + read, read, length - read)
                        if (count <= 0) throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
                        read += count
                    }
                    requireUnchanged(initial.revision, metadata(file.getFileInformation(FileAllInformation::class.java)).revision)
                    bytes
                }
                override fun close() { this@SmbResourceAccess.close() }
            }
        } catch (failure: Exception) { runCatching { file.close() }; throw failure }
    }

    private fun remotePath(path: String): String = (root + relativeComponents(path)).joinToString("\\")
    private fun metadata(info: FileAllInformation): NetworkMetadata {
        if ((info.basicInformation.fileAttributes and 0x400L) != 0L) throw NetworkAccessException(NetworkFailure.INVALID_PATH)
        return NetworkMetadata(ResourceRevision(size = info.standardInformation.endOfFile, modifiedAtMs = info.basicInformation.lastWriteTime.toEpochMillis()), info.standardInformation.isDirectory)
    }
    private inline fun <T> safely(block: () -> T): T = try { cancellation.check(); block() }
    catch (failure: Exception) { throw translateSmbFailure(failure, cancellation) }

    override fun close() {
        cancelRegistration.close()
        // Force closes the transport, also interrupting a pending read. Server handles
        // are released with the session; no network logoff wait is imposed on a seek.
        runCatching { connection.close(true) }
        runCatching { client.close() }
    }
}

private class CancellableSocketFactory(private val cancellation: NetworkCancellation) : SocketFactory() {
    private fun open(host: InetSocketAddress?, local: InetSocketAddress? = null): Socket {
        cancellation.check()
        val socket = Socket()
        cancellation.register { socket.close() }
        try {
            if (local != null) socket.bind(local)
            if (host != null) socket.connect(host, 20_000)
            socket.soTimeout = 20_000
            cancellation.check()
            return socket
        } catch (failure: Exception) { runCatching { socket.close() }; throw failure }
    }
    override fun createSocket(): Socket = open(null)
    override fun createSocket(host: String, port: Int): Socket = open(InetSocketAddress(host, port))
    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket = open(InetSocketAddress(host, port), InetSocketAddress(localHost, localPort))
    override fun createSocket(host: InetAddress, port: Int): Socket = open(InetSocketAddress(host, port))
    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket = open(InetSocketAddress(address, port), InetSocketAddress(localAddress, localPort))
}

private fun translateSmbFailure(failure: Exception, cancellation: NetworkCancellation): NetworkAccessException {
    cancellation.check()
    if (failure is NetworkAccessException) return failure
    val code = (failure as? SMBApiException)?.statusCode
    return NetworkAccessException(when {
        failure is SocketTimeoutException -> NetworkFailure.TIMEOUT
        code in setOf(0xC000006DL, 0xC000006AL, 0xC0000064L) -> NetworkFailure.AUTHENTICATION
        code == 0xC0000022L -> NetworkFailure.PERMISSION
        code in setOf(0xC0000034L, 0xC000003AL, 0xC000000FL, 0xC00000CCL) -> NetworkFailure.NOT_FOUND
        else -> NetworkFailure.UNAVAILABLE
    })
}
