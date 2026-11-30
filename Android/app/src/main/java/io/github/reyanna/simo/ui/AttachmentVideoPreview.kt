@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package io.github.reyanna.simo.ui

import android.content.Context
import android.media.AudioDeviceInfo
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import io.github.reyanna.simo.mediaexport.LocalMediaCompatibility
import io.github.reyanna.simo.playback.PlaybackRuntime
import io.github.reyanna.simo.playback.TenBandEqualizerAudioProcessor
import io.github.reyanna.simo.playback.createSimoRenderers
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class AttachmentVideoPhase { LOADING, READY, FAILED, CLOSED }
internal data class AttachmentVideoState(val phase: AttachmentVideoPhase = AttachmentVideoPhase.LOADING, val message: String? = null, val muted: Boolean = true)
internal interface AttachmentVideoEngine {
    val player: Player?
    var onReady: () -> Unit
    var onFailure: (String) -> Unit
    var onPlayingChanged: (Boolean) -> Unit
    fun prepare(uri: Uri)
    fun play()
    fun pause()
    fun setMuted(muted: Boolean)
    fun release()
}
internal interface AttachmentVideoOwnership {
    fun begin(onReplaced: () -> Unit, onExternalPause: () -> Unit, onMuted: (Boolean) -> Unit): String?
    fun playing(token: String, playing: Boolean): Boolean
    fun route(token: String, devices: List<AudioDeviceInfo>)
    fun end(token: String)
}
private object RuntimeVideoOwnership : AttachmentVideoOwnership {
    override fun begin(onReplaced: () -> Unit, onExternalPause: () -> Unit, onMuted: (Boolean) -> Unit) = PlaybackRuntime.beginVideoPreview(onReplaced, onExternalPause, onMuted)
    override fun playing(token: String, playing: Boolean) = PlaybackRuntime.setVideoPreviewPlaying(token, playing)
    override fun route(token: String, devices: List<AudioDeviceInfo>) { PlaybackRuntime.updateVideoPreviewRoute(token, devices) }
    override fun end(token: String) { PlaybackRuntime.endVideoPreview(token) }
}

/** One attachment presentation owns a separate player; fullscreen changes only its surface. */
internal class AttachmentVideoController(
    private val uri: Uri,
    private val scope: CoroutineScope,
    private val ownership: AttachmentVideoOwnership,
    private val prepare: suspend (Uri) -> Uri,
    private val factory: ((List<AudioDeviceInfo>) -> Unit) -> AttachmentVideoEngine,
) {
    private val mutableState = MutableStateFlow(AttachmentVideoState())
    val state = mutableState.asStateFlow()
    private var engine: AttachmentVideoEngine? = null
    val player get() = engine?.player
    private var token: String? = null
    private var loading: Job? = null
    private var generation = 0
    private var closed = false
    private var foreground = true
    private var autoplay = true
    private var opened = false

    fun open() {
        if (opened || closed) return
        opened = true
        token = ownership.begin(::close, ::pause, ::mute)
        if (token == null) { fail("当前无法打开视频预览，请等待资料操作完成后重试。"); return }
        load()
    }
    fun setForeground(active: Boolean) { foreground = active; if (!active) pause() }
    fun pause() {
        autoplay = false
        engine?.pause()
        token?.let { ownership.playing(it, false) }
    }
    private fun mute(muted: Boolean) { engine?.setMuted(muted); mutableState.value = mutableState.value.copy(muted = muted) }
    fun retry() {
        if (closed) return
        autoplay = foreground
        if (token == null) token = ownership.begin(::close, ::pause, ::mute)
        if (token == null) { fail("当前无法打开视频预览，请等待资料操作完成后重试。"); return }
        load()
    }
    private fun load() {
        loading?.cancel(); generation++
        clearPlayer()
        val expected = generation
        mutableState.value = mutableState.value.copy(phase = AttachmentVideoPhase.LOADING, message = null)
        loading = scope.launch {
            try {
                val playable = prepare(uri)
                ensureActive()
                if (closed || generation != expected) return@launch
                val next = factory { devices -> if (!closed && generation == expected) token?.let { ownership.route(it, devices) } }
                engine = next
                next.setMuted(mutableState.value.muted)
                next.onReady = {
                    if (!closed && generation == expected && engine === next) {
                        mutableState.value = mutableState.value.copy(phase = AttachmentVideoPhase.READY)
                        if (autoplay && foreground) { autoplay = false; requestPlay(next) }
                    }
                }
                next.onPlayingChanged = { playing ->
                    if (!closed && generation == expected && engine === next) {
                        if (playing) { if (!foreground || token?.let { ownership.playing(it, true) } != true) next.pause() }
                        else { autoplay = false; token?.let { ownership.playing(it, false) } }
                    }
                }
                next.onFailure = { message -> if (!closed && generation == expected && engine === next) fail(message) }
                next.prepare(playable)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if (!closed && generation == expected) fail(failure.message ?: "无法读取视频。") }
        }
    }
    private fun requestPlay(current: AttachmentVideoEngine) {
        if (token?.let { ownership.playing(it, true) } == true) current.play()
        else fail("无法取得视频播放权限，请稍后重试。")
    }
    private fun clearPlayer() {
        val previous = engine; engine = null
        previous?.apply { onReady = {}; onFailure = {}; onPlayingChanged = {}; pause(); release() }
        token?.let { ownership.playing(it, false) }
    }
    private fun fail(message: String) { clearPlayer(); mutableState.value = mutableState.value.copy(phase = AttachmentVideoPhase.FAILED, message = message) }
    fun close() {
        if (closed) return
        closed = true; generation++; loading?.cancel(); loading = null
        clearPlayer(); token?.let(ownership::end); token = null
        mutableState.value = mutableState.value.copy(phase = AttachmentVideoPhase.CLOSED)
    }
}

private class ExoAttachmentVideoEngine(context: Context, routes: (List<AudioDeviceInfo>) -> Unit) : AttachmentVideoEngine {
    private val engine = ExoPlayer.Builder(context, createSimoRenderers(context, TenBandEqualizerAudioProcessor(), routes)).build().apply {
        volume = 0f
        setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), false)
        setHandleAudioBecomingNoisy(false)
    }
    override val player: Player = engine
    override var onReady: () -> Unit = {}
    override var onFailure: (String) -> Unit = {}
    override var onPlayingChanged: (Boolean) -> Unit = {}
    init { engine.addListener(object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) onReady()
            if (playbackState == Player.STATE_ENDED) engine.pause()
        }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = onPlayingChanged(playWhenReady)
        override fun onPlayerError(error: PlaybackException) = onFailure("此视频的封装或编码不受系统支持，或文件已损坏。可重试，或通过导出按钮选择其他播放器。")
    }) }
    override fun prepare(uri: Uri) { engine.setMediaItem(MediaItem.fromUri(uri)); engine.prepare() }
    override fun play() = engine.play()
    override fun pause() = engine.pause()
    override fun setMuted(muted: Boolean) { engine.volume = if (muted) 0f else 1f }
    override fun release() = engine.release()
}

@Composable
internal fun AttachmentVideoPreview(uri: Uri, modifier: Modifier = Modifier) {
    val context = LocalContext.current; val scope = rememberCoroutineScope(); val owner = LocalLifecycleOwner.current
    val controller = remember(uri) { AttachmentVideoController(uri, scope, RuntimeVideoOwnership,
        { LocalMediaCompatibility(context).resolvePlayable(it) }, { routes -> ExoAttachmentVideoEngine(context, routes) }) }
    val state by controller.state.collectAsState()
    var fullscreen by remember(uri) { mutableStateOf(false) }
    DisposableEffect(controller, owner) {
        controller.setForeground(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        controller.open()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> controller.setForeground(true)
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> controller.setForeground(false)
                Lifecycle.Event.ON_DESTROY -> controller.close()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); controller.close() }
    }
    Box(modifier.fillMaxWidth().background(Color.Black), contentAlignment = Alignment.Center) {
        if (!fullscreen) AttachmentVideoContent(uri, controller, state, false, { fullscreen = it }, Modifier.fillMaxSize())
    }
    if (fullscreen) Dialog(onDismissRequest = { fullscreen = false }, properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        AttachmentVideoContent(uri, controller, state, true, { fullscreen = it }, Modifier.fillMaxSize().background(Color.Black).systemBarsPadding())
    }
}

@Composable
private fun AttachmentVideoContent(uri: Uri, controller: AttachmentVideoController, state: AttachmentVideoState, fullscreen: Boolean,
                                   onFullscreen: (Boolean) -> Unit, modifier: Modifier) {
    val t = LocalStrings.current
    Column(modifier.background(SimoTheme.colors.background).testTag("attachmentVideoPreview"), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            when (state.phase) {
                AttachmentVideoPhase.LOADING -> SimoText(t.text(if (uri.lastPathSegment.orEmpty().endsWith(".avi", true)) "正在准备 AVI 视频…" else "正在读取视频…"), Modifier.padding(20.dp))
                AttachmentVideoPhase.FAILED -> Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SimoControlText(t.text("系统无法播放这个视频")); SimoText(t.text(state.message.orEmpty()))
                    SimoPillButton(t.text("重试"), controller::retry)
                }
                AttachmentVideoPhase.CLOSED -> SimoText(t.text("视频预览已结束"), Modifier.padding(20.dp))
                AttachmentVideoPhase.READY -> controller.player?.let { player ->
                    AndroidView(factory = { PlayerView(it).apply { useController = true; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setShowNextButton(false); setShowPreviousButton(false); setShowShuffleButton(false)
                    } }, update = { view -> view.player = player; view.setFullscreenButtonState(fullscreen); view.setFullscreenButtonClickListener { onFullscreen(it) } },
                        modifier = Modifier.fillMaxSize(), onRelease = { it.player = null })
                }
            }
        }
        if (state.phase == AttachmentVideoPhase.READY && state.muted) Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SimoControlText(t.text("外放保护已静音"))
            SimoPillButton(t.text("允许本次外放"), { PlaybackRuntime.allowSpeaker() })
        }
        if (fullscreen && state.phase != AttachmentVideoPhase.READY) SimoPillButton(t.text("完成"), { onFullscreen(false) }, Modifier.padding(12.dp))
    }
}
