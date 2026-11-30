package io.github.reyanna.simo.mediaexport

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class PcmToolsTest {
    private fun shorts(vararg values: Int) = ByteBuffer.allocate(values.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { values.forEach { putShort(it.toShort()) } }.array()
    @Test fun floatPcmClipsExtremaAndNonFiniteValuesSafely() {
        val input = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN).apply { listOf(-2f, -.5f, 0f, 2f, Float.NaN).forEach(::putFloat); flip() }
        assertArrayEquals(shorts(-32768, -16384, 0, 32767, 0), PcmConversion.toPcm16(input, PcmEncoding.FLOAT_32))
    }
    @Test fun packed24PreservesSignAndZero() {
        val bytes = byteArrayOf(0, 0, 0x80.toByte(), 0xff.toByte(), 0xff.toByte(), 0x7f, 0, 0, 0)
        assertArrayEquals(shorts(-32768, 32767, 0), PcmConversion.toPcm16(ByteBuffer.wrap(bytes), PcmEncoding.SIGNED_24))
    }
    @Test fun stereoDownmixAvoidsShortOverflowAndMonoDuplicates() {
        assertArrayEquals(shorts(32767, -32768, 0), PcmConversion.channels(shorts(32767, 32767, -32768, -32768, 1000, -1000), 2, 1))
        assertArrayEquals(shorts(123, 123, -456, -456), PcmConversion.channels(shorts(123, -456), 1, 2))
    }
    @Test fun wavHeaderMatchesRealStreamAndChannelFrames() {
        val path = Files.createTempFile("simo-wav-test-", ".wav")
        try {
            WavWriter(path.toFile(), PcmFormat(48000, 2)).use { writer -> repeat(100) { writer.write(shorts(1, -1, 2, -2)) }; assertEquals(200L, writer.frames) }
            val bytes = Files.readAllBytes(path); val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("RIFF", String(bytes.copyOfRange(0, 4), Charsets.US_ASCII)); assertEquals(bytes.size - 8, header.getInt(4))
            assertEquals(2, header.getShort(22).toInt()); assertEquals(48000, header.getInt(24)); assertEquals(192000, header.getInt(28))
            assertEquals(800, header.getInt(40)); assertEquals(844, bytes.size); assertEquals(1, header.getShort(44).toInt())
        } finally { Files.deleteIfExists(path) }
    }
    @Test fun boundedWaveformPreservesLatePeaksThroughCompaction() {
        val accumulator = WaveformAccumulator(16)
        val quiet = shorts(*IntArray(1024))
        repeat(100) { accumulator.add(quiet, 1) }
        accumulator.add(shorts(-32768), 1)
        val peaks = accumulator.finish()
        assertTrue(peaks.size <= 16); assertEquals(1f, peaks.max(), 0f); assertEquals(102401L, accumulator.frames)
    }
    @Test fun cafFloat64PreservesExactSamplesAndBigEndianChunkMetadata() {
        val path = Files.createTempFile("simo-caf-test-", ".caf")
        val samples = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).putDouble(.1234567890123).putDouble(-.9999999998).putDouble(.00000000009).array()
        try {
            CafWriter(path.toFile(), PcmFormat(44100, 1, PcmEncoding.FLOAT_64)).use { it.write(samples); assertEquals(3L, it.frames) }
            val bytes = Files.readAllBytes(path); val header = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            assertEquals("caff", String(bytes.copyOfRange(0, 4), Charsets.US_ASCII)); assertEquals(44100.0, header.getDouble(20), 0.0)
            assertEquals(3, header.getInt(32)); assertEquals(8, header.getInt(36)); assertEquals(64, header.getInt(48)); assertEquals(28L, header.getLong(56))
            assertArrayEquals(samples, bytes.copyOfRange(68, bytes.size))
        } finally { Files.deleteIfExists(path) }
    }
    @Test fun wavFloatAndInteger32PreserveLowBits() {
        for (encoding in listOf(PcmEncoding.SIGNED_32, PcmEncoding.FLOAT_32, PcmEncoding.FLOAT_64)) {
            val path = Files.createTempFile("simo-wav-precision-", ".wav")
            val data = ByteArray(encoding.bytesPerSample * 4) { (it * 7 + 3).toByte() }
            try {
                WavWriter(path.toFile(), PcmFormat(48000, 2, encoding)).use { it.write(data); assertEquals(2L, it.frames) }
                val bytes = Files.readAllBytes(path); val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                assertEquals(if (encoding == PcmEncoding.SIGNED_32) 1 else 3, header.getShort(20).toInt())
                assertEquals(encoding.bytesPerSample * 8, header.getShort(34).toInt()); assertArrayEquals(data, bytes.copyOfRange(44, bytes.size))
            } finally { Files.deleteIfExists(path) }
        }
    }
}
