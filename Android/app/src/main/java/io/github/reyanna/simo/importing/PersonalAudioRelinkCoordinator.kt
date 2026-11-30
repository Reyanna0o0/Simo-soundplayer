package io.github.reyanna.simo.importing

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.github.reyanna.simo.core.MediaClassification
import io.github.reyanna.simo.data.OwnedAudioRelinkSnapshot
import io.github.reyanna.simo.data.SimoRepository
import io.github.reyanna.simo.data.TrackRecord
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

internal fun interface RelinkAudioProbe { suspend fun durationMs(file: File): Long }

/** Validate decoded audio in the copied file with the same probe as normal owned imports. */
private object AndroidRelinkAudioProbe : RelinkAudioProbe {
    override suspend fun durationMs(file: File): Long = LocalAudioImportProbe.durationMs(file)
}

class PendingPersonalAudioRelink internal constructor(
    internal val owner: PersonalAudioRelinkCoordinator,
    val expected: OwnedAudioRelinkSnapshot,
    val replacement: TrackRecord,
    val operationId: String,
    internal val digest: String,
) {
    internal val lock = Mutex()
    internal var committed = false
    internal var discarded = false
    val previousFileName get() = expected.track.fileName
    val previousDurationMs get() = expected.track.durationMs
    val selectedFileName get() = replacement.fileName
    val durationMs get() = replacement.durationMs ?: 0
    val byteCount get() = replacement.fileSize ?: 0
}

/** Owns only this selection's new copy. Earlier owned copies and the selected original are never removed. */
class PersonalAudioRelinkCoordinator private constructor(
    private val context: Context,
    private val repository: SimoRepository,
    private val probe: RelinkAudioProbe,
) {
    constructor(context: Context, repository: SimoRepository) : this(context.applicationContext, repository, AndroidRelinkAudioProbe)
    internal constructor(context: Context, repository: SimoRepository, testProbe: RelinkAudioProbe, @Suppress("UNUSED_PARAMETER") testing: Unit) : this(context, repository, testProbe)

    suspend fun prepare(workId: Long, trackId: Long, uri: Uri): PendingPersonalAudioRelink {
        var copy: File? = null
        try {
            return withContext(Dispatchers.IO) {
                val expected = repository.ownedAudioRelinkSnapshot(workId, trackId)
                require(uri.scheme in setOf("file", "content")) { "请选择本机或文件应用中的音频。" }
                val name = displayName(uri)
                val extension = name.substringAfterLast('.', "").lowercase()
                require(extension in MediaClassification.audioTypes) { "请选择支持的音频文件。" }
                val relative = "Audio/${UUID.randomUUID()}.$extension"
                val target = repository.ownedAsset(relative)
                copy = target
                check(target.parentFile!!.mkdirs() || target.parentFile!!.isDirectory)
                val digest = MessageDigest.getInstance("SHA-256")
                var bytes = 0L
                context.contentResolver.openInputStream(uri)?.use { input -> target.outputStream().use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer); if (count < 0) break
                        bytes += count
                        require(bytes <= 512L * 1024 * 1024 * 1024 && target.parentFile!!.usableSpace > 256L * 1024 * 1024) { "本机可用空间不足。" }
                        output.write(buffer, 0, count); digest.update(buffer, 0, count)
                    }
                    output.fd.sync()
                } } ?: error("无法读取所选音频。")
                require(bytes > 0) { "新音频文件为空。" }
                val duration = probe.durationMs(target)
                require(duration > 0) { "新音频时长无效，请重新选择。" }
                ensureActive()
                PendingPersonalAudioRelink(this@PersonalAudioRelinkCoordinator, expected,
                    TrackRecord(workId = workId, fileName = name, filePath = target.absolutePath, fileType = extension,
                        durationMs = duration, fileSize = bytes, fileMtimeMs = target.lastModified(), assetRelativePath = relative),
                    UUID.randomUUID().toString(), hex(digest.digest()))
            }
        } catch (failure: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) { copy?.delete() }
            throw failure
        }
    }

    suspend fun commit(pending: PendingPersonalAudioRelink): TrackRecord = pending.lock.withLock {
        check(pending.owner === this && !pending.committed && !pending.discarded) { "这次音频选择已处理，请重新选择音频。" }
        try {
            validateCopy(pending)
            currentCoroutineContext().ensureActive()
            // A cancellation arriving after commit must never delete the database's current file.
            withContext(NonCancellable) {
                repository.replaceOwnedAudio(pending.expected, pending.replacement, pending.operationId).also { pending.committed = true }
            }
        } catch (failure: Throwable) {
            if (!pending.committed) {
                pending.discarded = true
                withContext(NonCancellable + Dispatchers.IO) { pending.replacement.assetRelativePath?.let { repository.ownedAsset(it).delete() } }
            }
            throw failure
        }
    }

    suspend fun cancel(pending: PendingPersonalAudioRelink) = pending.lock.withLock {
        check(pending.owner === this)
        if (!pending.committed && !pending.discarded) {
            pending.discarded = true
            withContext(NonCancellable + Dispatchers.IO) { pending.replacement.assetRelativePath?.let { repository.ownedAsset(it).delete() } }
        }
    }

    private suspend fun validateCopy(pending: PendingPersonalAudioRelink) = withContext(Dispatchers.IO) {
        val replacement = pending.replacement
        val relative = replacement.assetRelativePath ?: error("新音频副本无法读取或已发生变化，请重新选择。")
        val file = repository.ownedAsset(relative)
        require(relative.startsWith("Audio/") && file.isFile && !Files.isSymbolicLink(file.toPath()) &&
            file.canonicalPath.startsWith(repository.assetsDirectory.canonicalPath + File.separator) &&
            file.absolutePath == replacement.filePath && file.length() == replacement.fileSize && file.lastModified() == replacement.fileMtimeMs) {
            "新音频副本无法读取或已发生变化，请重新选择。"
        }
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) { ensureActive(); val size = input.read(buffer); if (size < 0) break; hash.update(buffer, 0, size) }
        }
        require(hex(hash.digest()) == pending.digest) { "新音频副本无法读取或已发生变化，请重新选择。" }
    }

    private fun displayName(uri: Uri): String = if (uri.scheme == "file") File(uri.path.orEmpty()).name else
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: uri.lastPathSegment ?: "音频"
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
}
