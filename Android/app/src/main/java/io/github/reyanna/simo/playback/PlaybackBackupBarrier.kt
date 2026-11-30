package io.github.reyanna.simo.playback

/** Held before quiescing playback, so no remote play or seek can race the snapshot. */
internal class PlaybackBackupBarrier {
    private var depth = 0
    val isLocked get() = depth > 0
    suspend fun <T> run(quiesce: suspend () -> Unit, operation: suspend () -> T): T {
        depth++
        try { quiesce(); return operation() }
        finally { depth-- }
    }
}
