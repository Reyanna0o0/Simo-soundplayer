@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package io.github.reyanna.simo.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.util.concurrent.atomic.AtomicLong

/**
 * Creates the PCM-only audio path used by audio and video playback.
 * onRouteChanged always runs on main. Empty means unknown, never "headphones".
 * Consumers must retain speaker protection if ANY returned route is a speaker.
 */
fun createSimoRenderers(
    context: Context,
    equalizer: TenBandEqualizerAudioProcessor,
    onRouteChanged: (List<AudioDeviceInfo>) -> Unit,
): RenderersFactory = object : DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink {
        val routes = ObservedAudioTrackProvider(onRouteChanged)
        val sink = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(false)
            .setEnableAudioTrackPlaybackParams(false)
            .setAudioTrackProvider(routes)
            .setAudioProcessors(arrayOf(equalizer))
            .setAudioOffloadSupportProvider { _, _ -> AudioOffloadSupport.DEFAULT_UNSUPPORTED }
            .build()
        return object : ForwardingAudioSink(sink) {
            override fun supportsFormat(format: Format): Boolean = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED
            override fun getFormatSupport(format: Format): Int =
                if (format.sampleMimeType == MimeTypes.AUDIO_RAW) super.getFormatSupport(format) else AudioSink.SINK_FORMAT_UNSUPPORTED
            override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport = AudioOffloadSupport.DEFAULT_UNSUPPORTED
            override fun flush() { routes.clear(); super.flush() }
            override fun reset() { routes.clear(); super.reset() }
        }
    }
}

private class ObservedAudioTrackProvider(
    private val onRouteChanged: (List<AudioDeviceInfo>) -> Unit,
) : DefaultAudioSink.AudioTrackProvider {
    private val main = Handler(Looper.getMainLooper())
    private val generation = AtomicLong()
    private var observed: Pair<AudioTrack, AudioRouting.OnRoutingChangedListener>? = null

    @Synchronized
    override fun getAudioTrack(
        audioTrackConfig: AudioSink.AudioTrackConfig,
        audioAttributes: AudioAttributes,
        audioSessionId: Int,
        context: Context?,
    ): AudioTrack {
        clear()
        val token = generation.incrementAndGet()
        val track = DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(audioTrackConfig, audioAttributes, audioSessionId, context)
        val listener = AudioRouting.OnRoutingChangedListener { router ->
            if (generation.get() == token) publish(router, token)
        }
        observed = track to listener
        track.addOnRoutingChangedListener(listener, main)
        publish(track, token)
        return track
    }

    @Synchronized
    fun clear() {
        val token = generation.incrementAndGet()
        observed?.let { (track, listener) -> track.removeOnRoutingChangedListener(listener) }
        observed = null
        main.post { if (generation.get() == token) onRouteChanged(emptyList()) }
    }

    private fun publish(router: AudioRouting, token: Long) {
        main.post {
            if (generation.get() != token) return@post
            val devices = runCatching {
                if (Build.VERSION.SDK_INT >= 36) router.routedDevices.toList()
                else listOfNotNull(router.routedDevice)
            }.getOrDefault(emptyList())
            onRouteChanged(devices)
        }
    }
}
