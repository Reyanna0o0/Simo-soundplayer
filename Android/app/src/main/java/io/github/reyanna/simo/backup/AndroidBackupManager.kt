package io.github.reyanna.simo.backup

import io.github.reyanna.simo.data.LIBRARY_SCHEMA_VERSION

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import io.github.reyanna.simo.data.SimoRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import android.system.Os
import android.system.OsConstants
import io.github.reyanna.simo.data.JsonCodec
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class BackupProgress(val busy: Boolean = false, val fraction: Float = 0f, val operation: String = "")
data class PreparedRestore(val token: String, val files: Int, val bytes: Long, val createdAt: Long)

/** Android library archive. iOS v1 is deliberately rejected until an explicit cross-platform adapter exists. */
class AndroidBackupManager(private val context: Context, private val repository: SimoRepository) {
    private val mutableProgress = MutableStateFlow(BackupProgress())
    val progress = mutableProgress.asStateFlow()
    private val state = File(context.noBackupFilesDir, "library-restore").apply { mkdirs() }

    suspend fun export(destination: Uri) = operationLock.withLock { withContext(Dispatchers.IO) {
        val temp = File(context.cacheDir, "backup-${UUID.randomUUID()}").apply { mkdirs() }
        mutableProgress.value = BackupProgress(true, operation = "备份")
        try {
            repository.awaitReady()
            val snapshot = File(temp, "hibiki.db")
            repository.readDomain { db ->
                db.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { cursor ->
                    check(cursor.moveToFirst() && cursor.getInt(0) == 0 && cursor.getInt(1) == cursor.getInt(2)) { "数据库正在使用，请稍后再试。" }
                }
                repository.databaseFile.copyTo(snapshot)
            }
            val sources = linkedMapOf("database/hibiki.db" to snapshot)
            for (name in listOf("WorkAssets", "SavedClips")) {
                val folder = File(context.filesDir, name)
                if (folder.exists()) folder.walkTopDown().forEach { file ->
                    ensureActive()
                    require(!java.nio.file.Files.isSymbolicLink(file.toPath())) { "备份不包含符号链接。" }
                    if (file.isFile) sources["files/$name/${file.relativeTo(folder).invariantSeparatorsPath}"] = file
                }
            }
            val files = JSONArray()
            val checksums = mutableMapOf<String, String>()
            for ((index, pair) in sources.entries.withIndex()) {
                ensureActive()
                val hash = sha(pair.value) { ensureActive() }; checksums[pair.key] = hash
                files.put(JSONObject().put("path", pair.key).put("bytes", pair.value.length()).put("sha256", hash))
                mutableProgress.value = BackupProgress(true, index.toFloat() / sources.size * .4f, "备份")
            }
            val manifest = JSONObject().put("format", FORMAT).put("version", 1).put("schema", LIBRARY_SCHEMA_VERSION)
                .put("createdAt", System.currentTimeMillis()).put("filesRoot", context.filesDir.absolutePath)
                .put("files", files).put("externalMediaIncluded", false).put("credentialsIncluded", false)
            val archive = File(temp, "library.simobackup")
            ZipOutputStream(archive.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.json")); zip.write(manifest.toString().toByteArray()); zip.closeEntry()
                for ((index, pair) in sources.entries.withIndex()) {
                    ensureActive()
                    zip.putNextEntry(ZipEntry(pair.key))
                    val copiedHash = MessageDigest.getInstance("SHA-256")
                    pair.value.inputStream().use { input ->
                        val buffer = ByteArray(1024 * 1024)
                        while (true) {
                            ensureActive()
                            val count = input.read(buffer); if (count < 0) break
                            zip.write(buffer, 0, count); copiedHash.update(buffer, 0, count)
                        }
                    }
                    zip.closeEntry()
                    require(hex(copiedHash.digest()) == checksums[pair.key]) { "备份期间资料发生变化，请停止编辑或导入后重新备份。" }
                    mutableProgress.value = BackupProgress(true, .4f + .5f * index / sources.size, "备份")
                }
            }
            try {
                context.contentResolver.openOutputStream(destination, "wt")?.use { output -> archive.inputStream().use { input ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) { ensureActive(); val count = input.read(buffer); if (count < 0) break; output.write(buffer, 0, count) }
                    ensureActive()
                } } ?: error("无法写入所选位置。")
            } catch (failure: Throwable) {
                // The picker created this destination for this export; never leave a partial archive advertised as valid.
                runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, destination) }
                throw failure
            }
        } finally { temp.deleteRecursively(); mutableProgress.value = BackupProgress() }
    } }

    suspend fun prepareRestore(uri: Uri): PreparedRestore = operationLock.withLock { withContext(Dispatchers.IO) {
        val token = UUID.randomUUID().toString()
        val stage = File(state, "prepared-$token").apply { mkdirs() }
        mutableProgress.value = BackupProgress(true, operation = "校验备份")
        try {
            val seen = mutableSetOf<String>(); var total = 0L
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ZipInputStream(stream.buffered()).use { zip ->
                    while (true) {
                        ensureActive()
                        val entry = zip.nextEntry ?: break
                        require(!entry.isDirectory) { "备份条目格式不受支持。" }
                        val path = entry.name
                        require(validEntry(path) && seen.add(path) && seen.size <= 200_001) { "备份包含重复或无效路径。" }
                        val target = File(stage, path)
                        target.parentFile?.mkdirs()
                        var entryBytes = 0L
                        target.outputStream().use { output ->
                            val buffer = ByteArray(1024 * 1024)
                            while (true) {
                                ensureActive()
                                val length = zip.read(buffer); if (length < 0) break
                                entryBytes += length; total += length
                                require(total <= 512L * 1024 * 1024 * 1024 && stage.usableSpace >= 256L * 1024 * 1024) { "本机可用空间不足。" }
                                require(path != "manifest.json" || entryBytes <= 32L * 1024 * 1024) { "备份清单过大。" }
                                output.write(buffer, 0, length)
                            }
                            output.fd.sync()
                        }
                        zip.closeEntry()
                    }
                }
            } ?: error("无法读取备份。")
            val manifest = validateStage(context, stage, checkCancelled = { ensureActive() }) { done, count ->
                ensureActive()
                mutableProgress.value = BackupProgress(true, done.toFloat() / count.coerceAtLeast(1), "校验备份")
            }
            stage.walkBottomUp().filter { it.isDirectory }.forEach(::syncDirectory)
            syncDirectory(state)
            PreparedRestore(token, manifest.getJSONArray("files").length(), total, manifest.getLong("createdAt"))
        } catch (failure: Throwable) { stage.deleteRecursively(); throw failure }
        finally { mutableProgress.value = BackupProgress() }
    } }

    suspend fun cancelRestore(prepared: PreparedRestore) = operationLock.withLock { withContext(Dispatchers.IO) {
        require(validToken(prepared.token))
        val pending = File(state, "pending.json")
        check(!pending.exists() || JSONObject(pending.readText()).optString("token") != prepared.token) { "恢复已安排，请重新启动完成。" }
        check(File(state, "prepared-${prepared.token}").deleteRecursively()); Unit
    } }

    suspend fun scheduleRestore(prepared: PreparedRestore) = operationLock.withLock { withContext(Dispatchers.IO) {
        require(validToken(prepared.token))
        check(File(state, "prepared-${prepared.token}/database/hibiki.db").isFile)
        check(!File(state, "pending.json").exists()) { "已有待完成的恢复。" }
        atomicJson(File(state, "pending.json"), JSONObject().put("token", prepared.token).put("phase", "prepared"))
    } }

    companion object {
        private val operationLock = Mutex()
        fun canCancelPendingRestoreBeforeStart(context: Context): Boolean = runCatching {
            val state = File(context.noBackupFilesDir, "library-restore")
            val marker = File(state, "pending.json")
            if (!marker.isFile) return@runCatching false
            val record = JSONObject(marker.readText())
            val token = record.getString("token")
            validToken(token) && record.optString("phase") == "prepared" && !File(state, "rollback-$token").exists()
        }.getOrDefault(false)

        /** Only a prepared restore may be abandoned. An interrupted swap must finish rollback first. */
        suspend fun cancelPendingRestoreBeforeStart(context: Context) = operationLock.withLock { withContext(Dispatchers.IO) {
            check(canCancelPendingRestoreBeforeStart(context)) { "恢复已开始，请重试恢复或回滚。" }
            val state = File(context.noBackupFilesDir, "library-restore")
            val marker = File(state, "pending.json")
            val token = JSONObject(marker.readText()).getString("token")
            removeMarker(marker)
            File(state, "prepared-$token").deleteRecursively()
            Unit
        } }
        private const val FORMAT = "simo-android-library"
        private fun validToken(token: String) = BackupPaths.validToken(token)
        private fun validEntry(path: String) = BackupPaths.validEntry(path)
        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
        private fun sha(file: File, checkCancelled: () -> Unit = {}): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input -> val buffer = ByteArray(1024 * 1024); while (true) { checkCancelled(); val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) } }
            return hex(digest.digest())
        }
        private fun syncDirectory(directory: File) {
            check(directory.isDirectory)
            val descriptor = Os.open(directory.path, OsConstants.O_RDONLY, 0)
            try { Os.fsync(descriptor) } finally { Os.close(descriptor) }
        }
        private fun atomicJson(file: File, value: JSONObject) {
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.outputStream().use { it.write(value.toString().toByteArray()); it.fd.sync() }
            check(temp.renameTo(file)) { "无法保存恢复状态。" }
            syncDirectory(file.parentFile!!)
        }
        private fun removeMarker(marker: File) {
            check(marker.delete() || !marker.exists()) { "无法清除恢复状态。" }
            syncDirectory(marker.parentFile!!)
        }
        private fun validateStage(context: Context, stage: File, checkCancelled: () -> Unit = {}, progress: (Int, Int) -> Unit = { _, _ -> }): JSONObject {
            val manifestFile = File(stage, "manifest.json")
            require(manifestFile.isFile && manifestFile.length() <= 32L * 1024 * 1024) { "备份清单缺失或过大。" }
            val manifest = JSONObject(manifestFile.readText())
            require(manifest.optString("format") == FORMAT) { "这不是 Android 版厮磨的备份。iPhone 备份需要跨平台转换，当前不能直接恢复。" }
            require(manifest.getInt("version") == 1 && manifest.getInt("schema") in 1..LIBRARY_SCHEMA_VERSION) { "备份版本不受当前版本支持。" }
            require(manifest.getString("filesRoot").let { it.startsWith('/') && it != "/" && !it.endsWith('/') && it.none { c -> c.code < 32 } }) { "备份资料目录无效。" }
            val files = manifest.getJSONArray("files")
            require(files.length() in 1..200_000)
            val declared = mutableSetOf<String>()
            for (index in 0 until files.length()) {
                checkCancelled()
                val item = files.getJSONObject(index); val path = item.getString("path")
                require(path != "manifest.json" && validEntry(path) && declared.add(path)) { "备份清单包含冲突路径。" }
                val file = File(stage, path)
                val checksum = item.getString("sha256")
                require(checksum.matches(Regex("[0-9a-f]{64}")) && item.getLong("bytes") >= 0 && file.isFile &&
                    !java.nio.file.Files.isSymbolicLink(file.toPath()) && file.length() == item.getLong("bytes") && sha(file, checkCancelled) == checksum) { "备份文件不完整或校验失败。" }
                progress(index + 1, files.length())
            }
            val actual = mutableSetOf<String>()
            stage.walkTopDown().forEach { file ->
                require(!java.nio.file.Files.isSymbolicLink(file.toPath())) { "备份不包含符号链接。" }
                if (file.isFile) { require(actual.size <= 200_001); actual += file.relativeTo(stage).invariantSeparatorsPath }
            }
            require(actual == declared + "manifest.json" && "database/hibiki.db" in declared) { "备份内容与清单不一致。" }
            BackupDatabase.validate(context, File(stage, "database/hibiki.db"), manifest.getInt("schema"))
            return manifest
        }

        /** Called before any repository or media service opens the database. Crash paths roll back. */
        fun applyPendingBeforeDatabaseOpen(context: Context): String? = runCatching {
            val state = File(context.noBackupFilesDir, "library-restore")
            val marker = File(state, "pending.json")
            if (!marker.isFile) return null
            val record = JSONObject(marker.readText()); val token = record.getString("token")
            require(validToken(token))
            val stage = File(state, "prepared-$token")
            val rollback = File(state, "rollback-$token")
            val targets = listOf(
                RestoreTarget("database", context.getDatabasePath("hibiki.db").parentFile!!, File(stage, "database")),
                RestoreTarget("WorkAssets", File(context.filesDir, "WorkAssets"), File(stage, "files/WorkAssets")),
                RestoreTarget("SavedClips", File(context.filesDir, "SavedClips"), File(stage, "files/SavedClips")))
            val swap = RestoreSwap(targets, rollback, ::syncDirectory)
            fun rollBack() {
                val array = record.getJSONArray("absent")
                swap.rollBack((0 until array.length()).map { array.getString(it) }.toSet())
                removeMarker(marker)
            }
            when (record.getString("phase")) {
                "complete" -> { removeMarker(marker); stage.deleteRecursively(); return "整库恢复已完成。" }
                "installing" -> { rollBack(); return "上次恢复被中断，已还原原媒体库。" }
                "prepared" -> Unit
                else -> error("恢复状态无效。")
            }
            // Failed validation has not touched the live library. Clear only the pending
            // marker so a damaged candidate cannot permanently block the intact original.
            val manifest = try { validateStage(context, stage) } catch (_: Exception) {
                removeMarker(marker)
                stage.deleteRecursively()
                return "备份校验失败，恢复已取消，原媒体库保持不变。"
            }
            try {
                swap.install(begin = { absent ->
                    record.put("phase", "installing").put("absent", JSONArray(absent.toList())); atomicJson(marker, record)
                }, finish = {
                    relocateAndDisconnect(context, manifest)
                    record.put("phase", "complete"); atomicJson(marker, record)
                })
                removeMarker(marker)
                stage.deleteRecursively()
                "整库恢复完成。外部文件夹与 NAS 需要重新连接；原库回滚副本已保留。"
            } catch (failure: Throwable) {
                // Once complete is durably recorded the new library is committed. A
                // later cleanup failure must not revert a successfully completed restore.
                val durable = JSONObject(marker.readText())
                if (durable.getString("phase") == "installing") { rollBack() }
                else if (durable.getString("phase") == "prepared") { removeMarker(marker) }
                throw failure
            }
        }.getOrElse {
            if (File(context.noBackupFilesDir, "library-restore/pending.json").exists()) "恢复未完成，媒体库暂时停止打开。请关闭后重新启动以重试恢复：${it.message}"
            else "恢复未完成，原媒体库保持不变：${it.message}"
        }

        private fun relocateAndDisconnect(context: Context, manifest: JSONObject) {
            val previous = manifest.getString("filesRoot")
            val current = context.filesDir.absolutePath
            SQLiteDatabase.openDatabase(context.getDatabasePath("hibiki.db").path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.beginTransaction()
                try {
                    if (previous != current) {
                        for ((table, column) in listOf("source" to "root_path", "work" to "folder_path", "work" to "cover_path", "work" to "script_path", "track" to "file_path")) {
                            db.execSQL("UPDATE $table SET $column = ? || substr($column, ?) WHERE substr($column, 1, ?) = ?", arrayOf(current, previous.length + 1, previous.length + 1, "$previous/"))
                        }
                    }
                    // A library archive never imports credentials. Do not silently pair
                    // an archived endpoint with this device's pre-existing secret aliases.
                    val key = SimoRepository.NETWORK_SOURCES
                    val networks = db.rawQuery("SELECT value FROM app_setting WHERE key=?", arrayOf(key)).use { if (it.moveToFirst()) JsonCodec.networks(it.getString(0)) else emptyList() }
                    if (networks.isNotEmpty()) {
                        val disconnected = networks.map { it.copy(enabled = false, credentialReference = null, revision = UUID.randomUUID().toString()) }
                        db.execSQL("UPDATE app_setting SET value=? WHERE key=?", arrayOf(JsonCodec.networks(disconnected), key))
                    }
                    db.execSQL("UPDATE source SET enabled=0 WHERE type IN ('http','webdav','smb')")
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            }
            // SQLite CLOSE checkpoints its transaction; sync the database directory
            // before the durable complete marker can acknowledge the new library.
            syncDirectory(context.getDatabasePath("hibiki.db").parentFile!!)
        }
    }
}
