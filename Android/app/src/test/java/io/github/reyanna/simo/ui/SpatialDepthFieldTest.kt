package io.github.reyanna.simo.ui

import io.github.reyanna.simo.ui.components.SpatialDepthField
import org.junit.Assert.*
import org.junit.Test

class SpatialDepthFieldTest {
    @Test fun percentileNormalizationRejectsNonfiniteAndConstantPredictions() {
        assertTrue(runCatching { SpatialDepthField.normalize(2, 2, floatArrayOf(0f, 1f, Float.NaN, 3f)) }.isFailure)
        assertTrue(runCatching { SpatialDepthField.normalize(2, 2, FloatArray(4) { 2f }) }.isFailure)
        assertTrue(runCatching { SpatialDepthField.normalize(2, 3, FloatArray(4)) }.isFailure)
    }
    @Test fun depthEdgesAndSmoothingRemainBounded() {
        val field = SpatialDepthField.normalize(20, 20, FloatArray(400) { it.toFloat() })
        assertEquals(0, field.values.first().toInt() and 255)
        assertEquals(255, field.values.last().toInt() and 255)
        val smooth = field.smoothed()
        assertTrue(smooth.all { it.isFinite() && it in 0f..1.00001f })
        assertTrue(smooth[20] < smooth[380])
    }
}
