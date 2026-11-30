@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.reyanna.simo.ui

import android.app.Application
import android.media.AudioDeviceInfo
import android.net.Uri
import androidx.media3.common.Player
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class AttachmentVideoControllerTest {
    private class Engine : AttachmentVideoEngine {
        override val player: Player? = null
        override var onReady: () -> Unit = {}
        override var onFailure: (String) -> Unit = {}
        override var onPlayingChanged: (Boolean) -> Unit = {}
        val events = mutableListOf<String>(); var released = 0; var plays = 0; var playing = false
        override fun prepare(uri: Uri) { events += "prepare:$uri" }
        override fun play() { playing = true; plays++; events += "play"; onPlayingChanged(true) }
        override fun pause() { playing = false; events += "pause"; onPlayingChanged(false) }
        override fun setMuted(muted: Boolean) { events += "muted:$muted" }
        override fun release() { released++ }
    }
    private class Ownership : AttachmentVideoOwnership {
        var allowed = true; var focus = true; var ended = 0; var begins = 0
        var pause: () -> Unit = {}; var replace: () -> Unit = {}; var mute: (Boolean) -> Unit = {}
        val states = mutableListOf<Boolean>()
        override fun begin(onReplaced: () -> Unit, onExternalPause: () -> Unit, onMuted: (Boolean) -> Unit): String? {
            begins++; replace = onReplaced; pause = onExternalPause; mute = onMuted; onMuted(true); return "preview".takeIf { allowed }
        }
        override fun playing(token: String, playing: Boolean): Boolean { states += playing; if (!playing) mute(true); return !playing || focus }
        override fun route(token: String, devices: List<AudioDeviceInfo>) {}
        override fun end(token: String) { ended++ }
    }
    private val uri = Uri.parse("content://fixture/movie.mp4")

    @Test fun separatePlayerStartsMutedAndCloseReleasesExactlyOnceWithoutResumingOtherPlayback() = runTest {
        val lease = Ownership(); val engine = Engine()
        val controller = AttachmentVideoController(uri, this, lease, { it }, { engine })
        controller.open(); runCurrent()
        assertEquals("muted:true", engine.events.first()); assertEquals(0, engine.plays)
        engine.onReady(); assertEquals(AttachmentVideoPhase.READY, controller.state.value.phase); assertTrue(engine.playing)
        lease.mute(false); assertEquals("muted:false", engine.events.last())
        controller.close(); controller.close()
        assertFalse(engine.playing); assertEquals(1, engine.released); assertEquals(1, lease.ended)
        controller.retry(); controller.open(); assertEquals(1, lease.begins); assertEquals(1, engine.plays)
    }
    @Test fun leavingForegroundDuringPreparationSuppressesAutoplayAndReturningDoesNotResume() = runTest {
        val gate = CompletableDeferred<Uri>(); val engine = Engine(); val lease = Ownership()
        val controller = AttachmentVideoController(uri, this, lease, { gate.await() }, { engine })
        controller.open(); runCurrent(); controller.setForeground(false)
        gate.complete(uri); runCurrent(); engine.onReady()
        assertEquals(0, engine.plays); controller.setForeground(true); assertEquals(0, engine.plays)
        engine.play(); assertTrue(engine.playing)
        controller.setForeground(false); assertFalse(engine.playing)
        controller.setForeground(true); assertFalse(engine.playing)
        controller.close()
    }
    @Test fun externalInterruptionPausesAndRevokesPermissionWithoutAutomaticRestart() = runTest {
        val engine = Engine(); val lease = Ownership()
        val controller = AttachmentVideoController(uri, this, lease, { it }, { engine })
        controller.open(); runCurrent(); engine.onReady(); assertEquals(1, engine.plays)
        lease.pause(); assertFalse(engine.playing); assertFalse(lease.states.last())
        engine.onReady(); assertEquals(1, engine.plays)
        lease.focus = false; engine.play(); assertFalse(engine.playing)
        controller.close()
    }
    @Test fun failureReleasesPlayerAndRetryIgnoresStaleReadyCallback() = runTest {
        val lease = Ownership(); val first = Engine(); val second = Engine(); var factories = 0
        val controller = AttachmentVideoController(uri, this, lease, { it }, { if (factories++ == 0) first else second })
        controller.open(); runCurrent(); val stale = first.onReady
        first.onFailure("bad codec")
        assertEquals(AttachmentVideoPhase.FAILED, controller.state.value.phase); assertEquals(1, first.released)
        controller.retry(); runCurrent(); stale()
        assertEquals(0, first.plays); assertEquals(0, second.plays)
        second.onReady(); assertEquals(AttachmentVideoPhase.READY, controller.state.value.phase); assertEquals(1, second.plays)
        controller.close(); assertEquals(1, second.released)
    }
    @Test fun dismissWhilePreparingCancelsBeforePlayerCreationAndReplacementInvalidatesToken() = runTest {
        val gate = CompletableDeferred<Uri>(); val lease = Ownership(); var factories = 0
        val controller = AttachmentVideoController(uri, this, lease, { gate.await() }, { factories++; Engine() })
        controller.open(); runCurrent(); lease.replace(); gate.complete(uri); runCurrent()
        assertEquals(0, factories); assertEquals(1, lease.ended); assertEquals(AttachmentVideoPhase.CLOSED, controller.state.value.phase)
    }
    @Test fun backupDenialAndPreparationFailureStayVisibleAndCanRetry() = runTest {
        val lease = Ownership().apply { allowed = false }; val engine = Engine(); var attempts = 0
        val controller = AttachmentVideoController(uri, this, lease, { if (attempts++ == 0) error("missing file") else it }, { engine })
        controller.open(); runCurrent(); assertEquals(0, attempts); assertEquals(AttachmentVideoPhase.FAILED, controller.state.value.phase)
        lease.allowed = true; controller.retry(); runCurrent()
        assertEquals("missing file", controller.state.value.message)
        controller.retry(); runCurrent(); engine.onReady(); assertEquals(AttachmentVideoPhase.READY, controller.state.value.phase)
        controller.close()
    }
}
