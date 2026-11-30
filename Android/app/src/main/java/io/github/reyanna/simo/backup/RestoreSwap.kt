package io.github.reyanna.simo.backup

import java.io.File

internal data class RestoreTarget(val name: String, val destination: File, val replacement: File)

/** Filesystem swaps are journaled before mutation. All steps can be retried after process death. */
internal class RestoreSwap(
    private val targets: List<RestoreTarget>,
    private val rollback: File,
    private val syncDirectory: (File) -> Unit,
    private val checkpoint: (String) -> Unit = {},
) {
    fun install(begin: (Set<String>) -> Unit, finish: () -> Unit) {
        require(targets.map { it.name }.distinct().size == targets.size)
        check(rollback.isDirectory || rollback.mkdirs())
        check(targets.none { File(rollback, it.name).exists() }) { "恢复回滚目录已存在，不能覆盖。" }
        syncDirectory(rollback.parentFile!!)
        begin(targets.filterNot { it.destination.exists() }.map { it.name }.toSet())
        checkpoint("installing")
        for (target in targets) {
            val old = File(rollback, target.name)
            if (target.destination.exists()) rename(target.destination, old)
            checkpoint("saved:${target.name}")
            if (target.replacement.exists()) rename(target.replacement, target.destination)
            else {
                check(target.destination.mkdirs()) { "无法创建恢复目录。" }
                syncDirectory(target.destination.parentFile!!)
            }
            checkpoint("installed:${target.name}")
        }
        finish()
        checkpoint("complete")
    }

    fun rollBack(absent: Set<String>) {
        require(absent.all { name -> targets.any { it.name == name } })
        for (target in targets) {
            val old = File(rollback, target.name)
            if (old.exists()) {
                if (target.destination.exists()) {
                    check(target.destination.deleteRecursively()) { "无法移除未完成的恢复资料。" }
                    syncDirectory(target.destination.parentFile!!)
                }
                checkpoint("removed:${target.name}")
                rename(old, target.destination)
            } else if (target.name in absent && target.destination.exists()) {
                check(target.destination.deleteRecursively()) { "无法移除未完成的恢复资料。" }
                syncDirectory(target.destination.parentFile!!)
            }
            checkpoint("restored:${target.name}")
        }
    }

    private fun rename(from: File, to: File) {
        check(to.parentFile!!.isDirectory || to.parentFile!!.mkdirs())
        check(!to.exists() && from.renameTo(to)) { "无法移动恢复资料，原媒体库仍保留。" }
        syncDirectory(from.parentFile!!)
        if (from.parentFile != to.parentFile) syncDirectory(to.parentFile!!)
    }
}

internal object BackupPaths {
    fun validToken(token: String): Boolean = runCatching { java.util.UUID.fromString(token).toString() == token }.getOrDefault(false)
    fun validEntry(path: String): Boolean = path == "manifest.json" ||
        (path.startsWith("files/WorkAssets/") || path.startsWith("files/SavedClips/") || path == "database/hibiki.db") &&
        path.length <= 4096 && path.none { it == '\\' || it.code < 32 || it.code == 127 } &&
        path.split('/').none { it.isEmpty() || it == "." || it == ".." }
}
