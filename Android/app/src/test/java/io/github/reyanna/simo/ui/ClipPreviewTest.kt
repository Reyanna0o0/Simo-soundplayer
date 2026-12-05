package io.github.reyanna.simo.ui

import android.media.AudioDeviceInfo
import io.github.reyanna.simo.playback.ClipRange
import org.junit.Assert.*
import org.junit.Test

class ClipPreviewTest {
    private class Ownership : AttachmentVideoOwnership {
        var externalPause: () -> Unit = {}; var replace: () -> Unit = {}; var muted: (Boolean) -> Unit = {}
        var focus = false; var allowed = true; var ended = 0
        override fun begin(onReplaced: () -> Unit, onExternalPause: () -> Unit, onMuted: (Boolean) -> Unit): String {
            replace = onReplaced; externalPause = onExternalPause; muted = onMuted; onMuted(true); return "lease"
        }
        override fun playing(token: String, playing: Boolean): Boolean { focus = playing && allowed; return !playing || allowed }
        override fun route(token: String, devices: List<AudioDeviceInfo>) {}
        override fun end(token: String) { ended++; focus = false }
    }
    private class Audio : ClipPreviewAudio {
        override var onEnded: () -> Unit = {}; override var onError: (String) -> Unit = {}
        override var positionMs = 0L
        var played: ClipRange? = null; var paused = false; var released = false; var muted = false
        override fun play(range: ClipRange) { played = range; positionMs = range.startMs; paused = false }
        override fun pause() { paused = true }
        override fun mute(value: Boolean) { muted = value }
        override fun release() { released = true }
    }
    @Test fun reachesEndWithoutAnyQueueAdvanceAndCanReplay() {
        val ownership = Ownership(); val engines = mutableListOf<Audio>()
        val controller = ClipPreviewController(ownership) { Audio().also(engines::add) }
        val range = ClipRange(44000, 45000)
        controller.play(range); assertTrue(ownership.focus); assertTrue(engines[0].muted)
        engines[0].positionMs = 44500; controller.poll(); assertEquals(44500L, controller.state.value.positionMs)
        engines[0].onEnded(); assertFalse(controller.state.value.playing); assertFalse(ownership.focus)
        assertEquals(45000L, controller.state.value.positionMs)
        controller.play(range); assertTrue(engines[0].released); assertEquals(range, engines[1].played)
        controller.close(); assertTrue(engines[1].released); assertEquals(1, ownership.ended)
    }
    @Test fun interruptionPausesPreviewAndDoesNotReviveOnAStatePoll() {
        val ownership = Ownership(); val audio = Audio()
        val controller = ClipPreviewController(ownership) { audio }
        controller.play(ClipRange(1000, 3000)); ownership.externalPause()
        controller.poll(); assertFalse(controller.state.value.playing); assertTrue(audio.paused); assertFalse(ownership.focus)
        controller.close()
    }
    @Test fun staleEndCannotStopANewRangeOrReplacedOwner() {
        val owner = Ownership(); val engines = mutableListOf<Audio>()
        val controller = ClipPreviewController(owner) { Audio().also(engines::add) }
        controller.play(ClipRange(1000, 2000)); val stale = engines[0].onEnded
        controller.play(ClipRange(3000, 4000)); stale(); assertTrue(controller.state.value.playing)
        assertEquals(3000L, controller.state.value.positionMs)
        owner.replace(); assertFalse(controller.state.value.playing); assertTrue(engines[1].released)
        controller.play(ClipRange(5000, 6000)); assertEquals(2, engines.size)
    }
    @Test fun deniedFocusNeverStartsAudioAndFailureCanBeRetried() {
        val owner = Ownership().apply { allowed = false }; val engines = mutableListOf<Audio>()
        val controller = ClipPreviewController(owner) { Audio().also(engines::add) }
        controller.play(ClipRange(1, 500)); assertNull(engines[0].played); assertTrue(engines[0].released)
        assertNotNull(controller.state.value.error); assertFalse(owner.focus)
        owner.allowed = true; controller.play(ClipRange(1, 500)); assertTrue(controller.state.value.playing)
        engines[1].onError("unavailable"); assertFalse(controller.state.value.playing); assertFalse(owner.focus)
        controller.close()
    }
    @Test fun endpointsClampWithoutCrossingAndRetainMillisecondPrecision() {
        assertEquals(ClipRange(0, 350), ClipRange(100, 350).nudgeStart(-500))
        assertEquals(ClipRange(349, 350), ClipRange(100, 350).nudgeStart(500))
        assertEquals(ClipRange(100, 101), ClipRange(100, 350).nudgeEnd(-500, 1000))
        assertEquals(ClipRange(100, 1000), ClipRange(100, 900).nudgeEnd(500, 1000))
        assertTrue(ClipRange(999, 1000).valid(1000)); assertFalse(ClipRange(1000, 1000).valid(1000))
    }
}
