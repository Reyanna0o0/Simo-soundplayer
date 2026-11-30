@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package io.github.reyanna.simo.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sinh

data class EqualizerBand(
    val frequencyHz: Double,
    val gainDb: Double = 0.0,
    val bandwidthOctaves: Double = 1.0,
    val enabled: Boolean = false,
) {
    init {
        require(frequencyHz.isFinite() && frequencyHz > 0.0)
        require(gainDb.isFinite() && gainDb in -24.0..24.0)
        require(bandwidthOctaves.isFinite() && bandwidthOctaves in 0.05..4.0)
    }
}

data class EqualizerSettings(
    val enabled: Boolean = false,
    val bands: List<EqualizerBand> = DEFAULT_FREQUENCIES.map { EqualizerBand(it) },
) {
    init { require(bands.size == 10) { "The Simo equalizer has exactly ten bands." } }

    companion object {
        // iOS AudioPlaybackEngine.swift, EqualizerBand.defaultFrequencies.
        val DEFAULT_FREQUENCIES = listOf(32.0, 64.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
    }
}

/**
 * Ten independent parametric biquads, one state per channel per band.
 * The peaking-EQ bandwidth formula is the RBJ octave-bandwidth form documented in
 * https://www.w3.org/TR/audio-eq-cookbook/ . This is a PCM DSP implementation,
 * independent of the Android Equalizer effect and its device-dependent band count.
 *
 * Samples are normalized floating-point PCM. Boosted output can exceed +/-1; the
 * output adapter saturates at the destination encoding boundary. No automatic
 * normalization is applied. Filters at/above Nyquist are bypassed, not retuned.
 * Call this core on one audio thread; the Media3 adapter accepts UI updates safely.
 */
class TenBandEqualizer(val sampleRate: Int, val channelCount: Int) {
    init { require(sampleRate > 0 && channelCount in 1..32) }

    private var settings = EqualizerSettings()
    private var bank = FilterBank(settings, sampleRate, channelCount)
    private var fadingBank: FilterBank? = null
    private var queuedSettings: EqualizerSettings? = null
    private var transitionFrame = 0
    private val transitionLength = (sampleRate / 100).coerceAtLeast(1) // 10 ms.
    private var processedFrames = 0L

    fun configure(newSettings: EqualizerSettings) {
        val copied = newSettings.copy(bands = newSettings.bands.toList())
        if (copied == settings && queuedSettings == null) return
        if (fadingBank != null) {
            queuedSettings = copied
            return
        }
        settings = copied
        val replacement = FilterBank(copied, sampleRate, channelCount)
        if (processedFrames == 0L) bank = replacement else {
            fadingBank = replacement
            transitionFrame = 0
        }
    }

    /** Discard filter history at seek, discontinuity, or a newly configured stream. */
    fun reset() {
        queuedSettings?.let { settings = it }
        queuedSettings = null
        bank = FilterBank(settings, sampleRate, channelCount)
        fadingBank = null
        transitionFrame = 0
        processedFrames = 0
    }

    fun processInterleaved(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset) {
        require(offset >= 0 && length >= 0 && offset <= samples.size - length)
        require(length % channelCount == 0) { "PCM input must contain complete channel frames." }
        var index = offset
        val end = offset + length
        while (index < end) {
            val next = fadingBank
            val mix = if (next == null) 0.0 else (transitionFrame + 1.0) / transitionLength
            for (channel in 0 until channelCount) {
                val input = samples[index].toDouble().let { if (it.isFinite()) it else 0.0 }
                val oldOutput = bank.process(input, channel)
                val output = if (next == null) oldOutput else oldOutput * (1.0 - mix) + next.process(input, channel) * mix
                samples[index++] = if (output.isFinite()) output.toFloat() else 0f
            }
            processedFrames++
            if (next != null && ++transitionFrame >= transitionLength) {
                bank = next
                fadingBank = null
                queuedSettings?.let { pending -> queuedSettings = null; configure(pending) }
            }
        }
    }

    private class FilterBank(settings: EqualizerSettings, sampleRate: Int, channels: Int) {
        private val filters = settings.bands.map { band ->
            if (!settings.enabled || !band.enabled || abs(band.gainDb) < 1e-12 || band.frequencyHz >= sampleRate / 2.0) null
            else Biquad(band, sampleRate, channels)
        }

        fun process(input: Double, channel: Int): Double {
            var output = input
            for (filter in filters) if (filter != null) output = filter.process(output, channel)
            return output
        }
    }

    private class Biquad(band: EqualizerBand, sampleRate: Int, channels: Int) {
        private val b0: Double
        private val b1: Double
        private val b2: Double
        private val a1: Double
        private val a2: Double
        private val z1 = DoubleArray(channels)
        private val z2 = DoubleArray(channels)

        init {
            val omega = 2.0 * PI * band.frequencyHz / sampleRate
            val sine = sin(omega)
            val alpha = sine * sinh((ln(2.0) / 2.0 * band.bandwidthOctaves * omega / sine).coerceAtMost(300.0))
            val amplitude = 10.0.pow(band.gainDb / 40.0)
            val a0 = 1.0 + alpha / amplitude
            b0 = (1.0 + alpha * amplitude) / a0
            b1 = -2.0 * cos(omega) / a0
            b2 = (1.0 - alpha * amplitude) / a0
            a1 = b1
            a2 = (1.0 - alpha / amplitude) / a0
        }

        fun process(input: Double, channel: Int): Double {
            val output = b0 * input + z1[channel]
            z1[channel] = b1 * input - a1 * output + z2[channel]
            z2[channel] = b2 * input - a2 * output
            return output
        }
    }
}

/** Always remains in the PCM chain so enabling EQ during playback takes effect. */
class TenBandEqualizerAudioProcessor : BaseAudioProcessor() {
    @Volatile private var requestedSettings = EqualizerSettings()
    private var appliedSettings: EqualizerSettings? = null
    private var equalizer: TenBandEqualizer? = null
    private var scratch = FloatArray(0)

    fun updateSettings(settings: EqualizerSettings) {
        requestedSettings = settings.copy(bands = settings.bands.toList())
    }

    fun currentSettings(): EqualizerSettings = requestedSettings.copy(bands = requestedSettings.bands.toList())

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun onFlush() {
        equalizer = if (inputAudioFormat.sampleRate > 0) TenBandEqualizer(inputAudioFormat.sampleRate, inputAudioFormat.channelCount) else null
        appliedSettings = null
    }

    override fun onReset() {
        equalizer = null
        appliedSettings = null
        scratch = FloatArray(0)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytes = inputBuffer.remaining()
        if (bytes == 0) return
        val processor = checkNotNull(equalizer) { "Audio processor must be configured and flushed first." }
        val settings = requestedSettings
        if (settings != appliedSettings) {
            processor.configure(settings)
            appliedSettings = settings
        }
        val sampleBytes = if (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) 4 else 2
        require(bytes % (sampleBytes * inputAudioFormat.channelCount) == 0)
        val sampleCount = bytes / sampleBytes
        if (scratch.size < sampleCount) scratch = FloatArray(sampleCount)
        inputBuffer.order(ByteOrder.nativeOrder())
        if (sampleBytes == 4) for (i in 0 until sampleCount) scratch[i] = inputBuffer.float
        else for (i in 0 until sampleCount) scratch[i] = inputBuffer.short.toFloat() / 32768f
        processor.processInterleaved(scratch, length = sampleCount)
        val output = replaceOutputBuffer(bytes)
        if (sampleBytes == 4) for (i in 0 until sampleCount) output.putFloat(scratch[i].coerceIn(-1f, 1f))
        else for (i in 0 until sampleCount) output.putShort((scratch[i].coerceIn(-1f, 1f) * 32768f).roundToInt().coerceIn(-32768, 32767).toShort())
        output.flip()
    }
}
