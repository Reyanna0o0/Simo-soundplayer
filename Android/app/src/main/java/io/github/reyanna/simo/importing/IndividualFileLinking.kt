package io.github.reyanna.simo.importing

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import io.github.reyanna.simo.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

enum class LocalFileAvailability { AVAILABLE, MISSING, UNKNOWN }

/** Metadata only: an offline provider or lost permission is not proof of deletion. */
object LocalFileProbe {
    fun inspect(context: Context, path: String?): LocalFileAvailability {
        if (path == null) return LocalFileAvailability.UNKNOWN
        val uri = Uri.parse(path)
        return try {
            when(uri.scheme) {
                "content" -> context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) LocalFileAvailability.AVAILABLE else LocalFileAvailability.MISSING
                } ?: LocalFileAvailability.UNKNOWN
                "file", null -> if (Files.readAttributes(File(uri.path ?: path).toPath(), BasicFileAttributes::class.java).isRegularFile) LocalFileAvailability.AVAILABLE else LocalFileAvailability.UNKNOWN
                else -> LocalFileAvailability.UNKNOWN
            }
        } catch (_: SecurityException) { LocalFileAvailability.UNKNOWN
        } catch (_: FileNotFoundException) { LocalFileAvailability.MISSING
        } catch (_: NoSuchFileException) { LocalFileAvailability.MISSING
        } catch (_: Exception) { LocalFileAvailability.UNKNOWN }
    }
}

data class SelectedExternalFile(val uri: Uri, val name: String, val bytes: Long?) {
    companion object {
        fun read(context: Context, uri: Uri): SelectedExternalFile {
            require(uri.scheme == "content") { "请选择对应文件。" }
            return context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                require(cursor.moveToFirst()) { "无法读取所选文件。" }
                val name = cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                SelectedExternalFile(uri, name, if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else null)
            } ?: error("无法读取所选文件。")
        }
    }
}

/** Only the SAF grant and database reference are saved. No bytes are copied. */
suspend fun commitIndividualFileLink(context: Context, repository: SimoRepository,
    expected: IndividualFileLinkSnapshot, selected: SelectedExternalFile) = withContext(Dispatchers.IO) {
    require(SelectedExternalFile.read(context,selected.uri) == selected) { "文件资料在选择期间发生了变化，本次未更改关联，请重新选择。" }
    require(expected.accepts(selected.name)) { "请选择与原音轨或附件类型相同的文件。" }
    context.contentResolver.openFileDescriptor(selected.uri,"r")?.use { } ?: error("无法读取所选文件。")
    val retained = context.contentResolver.persistedUriPermissions.any { it.uri == selected.uri && it.isReadPermission }
    context.contentResolver.takePersistableUriPermission(selected.uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try { repository.saveIndividualFileLink(expected,selected.uri.toString(),selected.name) }
    catch (failure: Exception) {
        if (!retained) runCatching { context.contentResolver.releasePersistableUriPermission(selected.uri,Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        throw failure
    }
}
