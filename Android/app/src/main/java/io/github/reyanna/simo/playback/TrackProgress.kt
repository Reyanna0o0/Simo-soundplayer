package io.github.reyanna.simo.playback

import io.github.reyanna.simo.data.MediaRef
import io.github.reyanna.simo.data.QueueItem

/** Main-thread mirror of the most recent user action, including zero. Database writes may still be queued. */
internal class TrackProgress {
    private val latest = linkedMapOf<Long, Long>()

    fun record(item: QueueItem, position: Long, duration: Long?): Long {
        val value = ResumePolicy.resumePosition(position.coerceAtLeast(0), duration)
        if (item.mediaRef is MediaRef.Track) latest[item.trackId] = value
        return value
    }

    fun resume(item: QueueItem, fallback: Long = item.savedPositionMs): Long =
        if (item.mediaRef is MediaRef.Track)
            ResumePolicy.resumePosition(latest[item.trackId] ?: fallback, item.durationMs)
        else fallback

    fun retain(items: List<QueueItem>) {
        latest.keys.retainAll(items.mapTo(hashSetOf()) { it.trackId })
    }
}

internal fun adjacentIndex(index: Int, count: Int, offset: Int, wrap: Boolean): Int? {
    if (count <= 1 || index !in 0 until count) return null
    val next = index + offset
    return if (wrap) Math.floorMod(next, count) else next.takeIf { it in 0 until count }
}

/** A ready decoder with no advancing clock is different from a player still buffering data. */
internal class PlaybackClockGuard {
    enum class Action { WAIT, RETRY, STOP }
    private var id: String? = null
    private var last = 0L
    private var since = 0L
    private var attempted = false
    private var resumedAt: Long? = null

    fun reset() { id = null; attempted = false; resumedAt = null }

    fun check(occurrence: String, position: Long, now: Long, requested: Boolean, ready: Boolean): Action {
        if (!requested || id != occurrence) {
            reset()
            if (requested) id = occurrence
            last = position
            since = now
            return Action.WAIT
        }
        if (!ready || position != last) {
            if (ready && position > last) {
                val started = resumedAt ?: now.also { resumedAt = it }
                if (now - started >= 3_000) attempted = false
            } else resumedAt = null
            last = position
            since = now
            return Action.WAIT
        }
        if (now - since < 5_000) return Action.WAIT
        resumedAt = null
        since = now
        if (attempted) return Action.STOP
        attempted = true
        return Action.RETRY
    }
}
