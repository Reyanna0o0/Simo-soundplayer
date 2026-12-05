package io.github.reyanna.simo.playback

/** Millisecond bounds shared by preview and the excerpt form. */
data class ClipRange(val startMs: Long, val endMs: Long) {
    fun valid(durationMs: Long) = startMs >= 0 && startMs < endMs && endMs <= durationMs
    fun nudgeStart(delta: Long) = copy(startMs = (startMs + delta).coerceIn(0, (endMs - 1).coerceAtLeast(0)))
    fun nudgeEnd(delta: Long, durationMs: Long) = copy(endMs = (endMs + delta).coerceIn((startMs + 1).coerceAtMost(durationMs), durationMs))
}
