package io.github.reyanna.simo.playback

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class TenBandEqualizerTest {
    private fun oneBand(index: Int, gain: Double, enabled: Boolean = true): EqualizerSettings = EqualizerSettings(
        enabled = enabled,
        bands = EqualizerSettings.DEFAULT_FREQUENCIES.mapIndexed { i, frequency -> EqualizerBand(frequency, if (i == index) gain else 0.0, enabled = i == index) },
    )

    private fun tone(frequency: Double, sampleRate: Int = 48000, frames: Int = sampleRate): FloatArray =
        FloatArray(frames) { (0.02 * sin(2 * PI * frequency * it / sampleRate)).toFloat() }

    private fun rms(samples: FloatArray, start: Int): Double = sqrt(samples.drop(start).sumOf { it.toDouble() * it } / (samples.size - start))

    @Test fun flatAndDisabledAreBitExact() {
        val input = FloatArray(4096) { ((it % 101) - 50) / 51f }
        for (settings in listOf(EqualizerSettings(), oneBand(5, 12.0, enabled = false))) {
            val output = input.copyOf()
            TenBandEqualizer(48000, 2).apply { configure(settings); processInterleaved(output) }
            assertArrayEquals(input, output, 0f)
        }
    }

    @Test fun everyBandProducesItsRequestedCenterGain() {
        for ((band, frequency) in EqualizerSettings.DEFAULT_FREQUENCIES.withIndex()) {
            for (gain in listOf(-12.0, 6.0, 12.0)) {
                val input = tone(frequency)
                val output = input.copyOf()
                TenBandEqualizer(48000, 1).apply { configure(oneBand(band, gain)); processInterleaved(output) }
                val measured = 20.0 * log10(rms(output, 24000) / rms(input, 24000))
                assertEquals("Band $frequency Hz at $gain dB", gain, measured, 0.025)
            }
        }
    }

    @Test fun stereoChannelsKeepIndependentHistory() {
        val left = tone(1000.0, frames = 12000)
        val stereo = FloatArray(left.size * 2) { if (it % 2 == 0) left[it / 2] else 0f }
        val mono = left.copyOf()
        TenBandEqualizer(48000, 2).apply { configure(oneBand(5, 12.0)); processInterleaved(stereo) }
        TenBandEqualizer(48000, 1).apply { configure(oneBand(5, 12.0)); processInterleaved(mono) }
        for (i in left.indices) {
            assertEquals(mono[i], stereo[i * 2], 0f)
            assertEquals(0f, stereo[i * 2 + 1], 0f)
        }
    }

    @Test fun splittingIntoPcmBuffersDoesNotChangeOutput() {
        val all = tone(500.0)
        val split = all.copyOf()
        val settings = EqualizerSettings(true, EqualizerSettings.DEFAULT_FREQUENCIES.mapIndexed { i, f -> EqualizerBand(f, i - 4.0, enabled = true) })
        TenBandEqualizer(48000, 1).apply { configure(settings); processInterleaved(all) }
        val equalizer = TenBandEqualizer(48000, 1).apply { configure(settings) }
        var offset = 0
        while (offset < split.size) {
            val length = minOf(127, split.size - offset)
            equalizer.processInterleaved(split, offset, length)
            offset += length
        }
        assertArrayEquals(all, split, 0f)
    }

    @Test fun bandsBeyondNyquistAreBypassedWithoutRetuning() {
        val input = tone(1000.0, sampleRate = 16000)
        for (index in listOf(8, 9)) {
            val output = input.copyOf()
            TenBandEqualizer(16000, 1).apply { configure(oneBand(index, 12.0)); processInterleaved(output) }
            assertArrayEquals(input, output, 0f)
        }
    }

    @Test fun resettingClearsFilterTail() {
        val equalizer = TenBandEqualizer(48000, 2).apply { configure(oneBand(0, 12.0)) }
        equalizer.processInterleaved(floatArrayOf(0.5f, -0.5f))
        equalizer.reset()
        val silence = FloatArray(4800)
        equalizer.processInterleaved(silence)
        assertTrue(silence.all { it == 0f })
    }

    @Test fun liveChangesAreFiniteAndReachTheNewGain() {
        val equalizer = TenBandEqualizer(48000, 1)
        equalizer.processInterleaved(tone(1000.0, frames = 4800))
        equalizer.configure(oneBand(5, 12.0))
        val input = tone(1000.0)
        val output = input.copyOf()
        equalizer.processInterleaved(output)
        assertTrue(output.all { it.isFinite() && abs(it) < 0.1f })
        assertEquals(12.0, 20 * log10(rms(output, 24000) / rms(input, 24000)), 0.025)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsPartialInterleavedFrames() { TenBandEqualizer(48000, 2).processInterleaved(FloatArray(3)) }
}
