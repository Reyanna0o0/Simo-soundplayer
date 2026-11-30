package io.github.reyanna.simo.playback

/** A failed network clock and playback intent are scoped to one queue occurrence. */
class NetworkRecoveryState {
    data class Plan(val positionMs: Long, val autoplay: Boolean)
    private var occurrence: String? = null
    private var positionMs = 0L
    private var wantsPlayback = false
    fun failed(id: String, position: Long, wasRequested: Boolean) {
        occurrence = id; positionMs = position.coerceAtLeast(0); wantsPlayback = wasRequested
    }
    fun cancelPlaybackIntent() { wantsPlayback = false }
    fun seek(id: String?, position: Long) { if (id != null && occurrence == id) positionMs = position.coerceAtLeast(0) }
    fun clear() { occurrence = null; positionMs = 0; wantsPlayback = false }
    fun plan(id: String, currentPosition: Long, currentlyRequested: Boolean): Plan =
        if (occurrence == id) Plan(positionMs, currentlyRequested || wantsPlayback)
        else Plan(currentPosition.coerceAtLeast(0), currentlyRequested)
}
