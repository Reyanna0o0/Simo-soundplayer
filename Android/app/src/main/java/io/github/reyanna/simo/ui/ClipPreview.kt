@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package io.github.reyanna.simo.ui

import android.content.Context
import android.media.AudioDeviceInfo
import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import io.github.reyanna.simo.core.SubtitleTime
import io.github.reyanna.simo.playback.*
import io.github.reyanna.simo.ui.components.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal interface ClipPreviewAudio {
    var onEnded: () -> Unit
    var onError: (String) -> Unit
    val positionMs: Long
    fun play(range: ClipRange)
    fun pause()
    fun mute(value: Boolean)
    fun release()
}
internal data class ClipPreviewState(val playing: Boolean = false, val positionMs: Long? = null, val error: String? = null)
internal class ClipPreviewController(
    private val ownership: AttachmentVideoOwnership,
    private val factory: ((List<AudioDeviceInfo>) -> Unit) -> ClipPreviewAudio,
) {
    private val mutable = MutableStateFlow(ClipPreviewState())
    val state = mutable.asStateFlow()
    private var token: String? = null
    private var audio: ClipPreviewAudio? = null
    private var generation = 0
    private var closed = false
    private var muted = true
    fun play(range: ClipRange) {
        if (closed || range.startMs < 0 || range.endMs <= range.startMs) return
        pause(); clearAudio()
        if (token == null) token = ownership.begin(::close, ::pause) { value -> muted = value; audio?.mute(value) }
        val lease = token ?: return fail("未能开始播放。")
        val expected = ++generation
        try {
            val next = factory { devices -> if (expected == generation) ownership.route(lease, devices) }
            audio = next; next.mute(muted)
            next.onEnded = {
                if (!closed && generation == expected) {
                    pause(); mutable.value = ClipPreviewState(positionMs = range.endMs)
                }
            }
            next.onError = { message -> if (!closed && generation == expected) fail(message) }
            if (!ownership.playing(lease, true)) { fail("无法取得音频播放权限，请稍后重试。"); return }
            mutable.value = ClipPreviewState(playing = true, positionMs = range.startMs)
            next.play(range)
        } catch (failure: Exception) { fail(failure.message ?: "未能开始播放。") }
    }
    fun poll() { if (mutable.value.playing) audio?.let { mutable.value = mutable.value.copy(positionMs = it.positionMs) } }
    fun pause() {
        audio?.pause(); token?.let { ownership.playing(it, false) }
        mutable.value = mutable.value.copy(playing = false)
    }
    private fun clearAudio() {
        generation++; audio?.apply { onEnded = {}; onError = {}; release() }; audio = null
    }
    private fun fail(message: String) { pause(); clearAudio(); mutable.value = mutable.value.copy(error = message) }
    fun close() {
        if (closed) return
        closed = true; pause(); clearAudio(); token?.let(ownership::end); token = null
    }
}
private object ClipPreviewOwnership : AttachmentVideoOwnership {
    override fun begin(onReplaced: () -> Unit, onExternalPause: () -> Unit, onMuted: (Boolean) -> Unit) = PlaybackRuntime.beginVideoPreview(onReplaced, onExternalPause, onMuted)
    override fun playing(token: String, playing: Boolean) = PlaybackRuntime.setVideoPreviewPlaying(token, playing)
    override fun route(token: String, devices: List<AudioDeviceInfo>) { PlaybackRuntime.updateVideoPreviewRoute(token, devices) }
    override fun end(token: String) { PlaybackRuntime.endVideoPreview(token) }
}
private class ExoClipPreview(context: Context, private val uri: Uri, routes: (List<AudioDeviceInfo>) -> Unit) : ClipPreviewAudio {
    private val engine = ExoPlayer.Builder(context, createSimoRenderers(context, TenBandEqualizerAudioProcessor(), routes)).build().apply {
        volume = 0f
        setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), false)
        setHandleAudioBecomingNoisy(false)
        playbackParameters = PlaybackRuntime.service?.engine?.playbackParameters ?: PlaybackParameters.DEFAULT
        repeatMode = Player.REPEAT_MODE_OFF
    }
    private var range = ClipRange(0, 1)
    override val positionMs get() = (range.startMs + engine.currentPosition).coerceIn(range.startMs, range.endMs)
    override var onEnded: () -> Unit = {}
    override var onError: (String) -> Unit = {}
    init { engine.addListener(object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) onEnded() }
        override fun onPlayerError(error: PlaybackException) { onError(error.localizedMessage ?: "未能开始播放。") }
    }) }
    override fun play(range: ClipRange) {
        this.range = range
        engine.setMediaItem(MediaItem.Builder().setUri(uri).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionMs(range.startMs).setEndPositionMs(range.endMs).build()).build())
        engine.prepare(); engine.play()
    }
    override fun pause() = engine.pause()
    override fun mute(value: Boolean) { engine.volume = if (value) 0f else 1f }
    override fun release() = engine.release()
}

@Composable internal fun ClipPreviewButton(uri: String, range: ClipRange, enabled: Boolean, onError: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current; val owner = LocalLifecycleOwner.current; val t = LocalStrings.current
    val controller = remember(uri) { ClipPreviewController(ClipPreviewOwnership) { routes -> ExoClipPreview(context, Uri.parse(uri), routes) } }
    val state by controller.state.collectAsState()
    DisposableEffect(controller, owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) controller.pause()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); controller.close() }
    }
    LaunchedEffect(controller, range, enabled) { controller.pause() }
    LaunchedEffect(state.error) { state.error?.let { onError(t.text(it)) } }
    LaunchedEffect(controller, state.playing) { while (state.playing) { delay(100); controller.poll() } }
    val label = t.text(if (state.playing) "暂停试听" else "从开始位置试听") + (state.positionMs?.let { "  ${SubtitleTime.vtt(it)}" } ?: "")
    SimoPillButton(label, { if (state.playing) controller.pause() else controller.play(range) }, modifier.testTag("clipPreview"), enabled)
}
