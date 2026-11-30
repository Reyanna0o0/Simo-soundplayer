package io.github.reyanna.simo.playback

import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sin

/** Port of build 38's pure speaker policy. Times use a monotonic clock in milliseconds. */
class SpeakerProtectionPolicy(enabled: Boolean = true) {
    enum class Route { SPEAKER, OTHER, UNKNOWN }
    var enabled = enabled; private set
    var route = Route.UNKNOWN; private set
    var routeId = ""; private set
    private val activeOwners = mutableSetOf<String>()
    private var allowsSpeaker = false
    private var stableAfterMs = 0L
    private var playbackStartedAtMs = 0L
    val isMuted get() = enabled && route != Route.OTHER && !allowsSpeaker
    val isActive get() = activeOwners.isNotEmpty()

    fun setEnabled(value: Boolean) { enabled = value; allowsSpeaker = false }
    fun updateRoute(value: Route, id: String, nowMs: Long) {
        if (route == value && routeId == id) return
        route = value; routeId = id; allowsSpeaker = false
        ignoreAutomaticVolumeChanges(nowMs)
    }
    fun ignoreAutomaticVolumeChanges(nowMs: Long) { stableAfterMs = maxOf(stableAfterMs, nowMs + 750) }
    fun beginPlayback(owner: String, nowMs: Long) {
        if (activeOwners.isEmpty()) {
            allowsSpeaker = false; playbackStartedAtMs = nowMs
            ignoreAutomaticVolumeChanges(nowMs)
        }
        activeOwners.add(owner)
    }
    fun endPlayback(owner: String) {
        activeOwners.remove(owner)
        if (activeOwners.isEmpty()) allowsSpeaker = false
    }
    fun interrupt() { activeOwners.clear(); allowsSpeaker = false }
    fun volumeChanged(old: Float, new: Float, id: String, nowMs: Long) {
        if (enabled && route == Route.SPEAKER && isActive && id == routeId &&
            nowMs >= stableAfterMs && nowMs >= playbackStartedAtMs &&
            old.isFinite() && new.isFinite() && abs(new - old) > 0.0001f) allowsSpeaker = true
    }
    fun allowCurrentSpeakerPlayback() {
        if (isActive && route == Route.SPEAKER) allowsSpeaker = true
    }
}

/** The system granting audio focus is not itself a request to start playback. */
class PlaybackInterruptionState {
    var isInterrupted = false; private set
    private var requestedItemId: String? = null
    private var interruptedItemId: String? = null
    fun requestPlayback(itemId: String?) {
        requestedItemId = itemId; interruptedItemId = null; isInterrupted = false
    }
    fun cancelPlaybackIntent() { requestedItemId = null; interruptedItemId = null }
    fun begin(itemId: String?, wasPlaying: Boolean) {
        if (isInterrupted) return
        isInterrupted = true
        interruptedItemId = if (wasPlaying && requestedItemId == itemId) itemId else null
    }
    fun end(itemId: String?, systemAllowsResume: Boolean, appIsActive: Boolean): Boolean {
        if (!isInterrupted) return false
        isInterrupted = false
        val candidate = interruptedItemId
        interruptedItemId = null
        val resume = appIsActive && systemAllowsResume && candidate != null &&
            candidate == itemId && requestedItemId == itemId
        if (!resume) requestedItemId = null
        return resume
    }
}

object AudioMath {
    fun clampRate(value: Float) = if (value.isFinite()) value.coerceIn(.5f, 4f) else 1f
    fun clampCents(value: Float) = if (value.isFinite()) value.coerceIn(-1200f, 1200f) else 0f
    fun pitchRatio(cents: Float) = 2.0.pow(clampCents(cents) / 1200.0).toFloat()
    fun cents(from: Double, to: Double): Float =
        if (from > 0 && to > 0 && from.isFinite() && to.isFinite()) (1200 * log2(to / from)).toFloat() else 0f
    val cents432 get() = cents(440.0, 432.0)
    fun fade(progress: Float, equalPower: Boolean = true): Float {
        val p = progress.coerceIn(0f, 1f)
        return if (equalPower) sin(p * Math.PI / 2).toFloat() else p
    }
}

object ResumePolicy {
    fun shouldSave(positionMs: Long, durationMs: Long?) = positionMs >= 5_000 &&
        (durationMs == null || durationMs <= 0 || positionMs < durationMs - 10_000)
    fun resumePosition(savedMs: Long, durationMs: Long?) = if (shouldSave(savedMs, durationMs)) savedMs else 0L
    fun shouldMarkListened(positionMs: Long, durationMs: Long?) =
        durationMs != null && durationMs > 0 && positionMs.toDouble() / durationMs >= .9
}

sealed interface SleepTimer {
    data object Off : SleepTimer
    data class Deadline(val monotonicMs: Long) : SleepTimer
    data class EndOfTrack(val occurrenceId: String) : SleepTimer
    data class EndOfQueueItem(val occurrenceId: String) : SleepTimer
    fun shouldStop(nowMs: Long, finishedId: String? = null): Boolean = when (this) {
        Off -> false
        is Deadline -> nowMs >= monotonicMs
        is EndOfTrack -> finishedId == occurrenceId
        is EndOfQueueItem -> finishedId == occurrenceId
    }
    fun remainingSeconds(nowMs: Long): Long? = when (this) {
        is Deadline -> ((monotonicMs - nowMs).coerceAtLeast(0) + 999) / 1000
        else -> null
    }
    fun retainingValidTarget(order: List<String>, cursor: Int): SleepTimer = when (this) {
        Off, is Deadline -> this
        is EndOfTrack -> if (order.getOrNull(cursor) == occurrenceId) this else Off
        is EndOfQueueItem -> if (order.indexOf(occurrenceId) >= cursor && occurrenceId in order) this else Off
    }
    fun afterManualSelection(previousId: String?, order: List<String>, cursor: Int): SleepTimer {
        if (this is EndOfQueueItem && previousId == occurrenceId && order.getOrNull(cursor) != occurrenceId) return Off
        return retainingValidTarget(order, cursor)
    }
    companion object {
        fun minutes(value: Int, nowMs: Long): SleepTimer {
            require(value in 1..720)
            return Deadline(nowMs + value * 60_000L)
        }
    }
}
