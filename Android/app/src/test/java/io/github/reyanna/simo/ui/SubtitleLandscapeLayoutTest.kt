package io.github.reyanna.simo.ui

import io.github.reyanna.simo.ui.screens.SubtitleLandscapeLayout
import org.junit.Assert.*
import org.junit.Test

class SubtitleLandscapeLayoutTest {
    @Test fun narrowLandscapeStillReservesReadableColumnAndDragTravel() {
        val layout = SubtitleLandscapeLayout(560f, 0f)
        assertEquals(216f, layout.boundary, .01f)
        assertEquals(60f, layout.minimum, .01f)
        assertEquals(236f, layout.maximum, .01f)
        assertTrue(560 - layout.maximum >= 324)
    }
    @Test fun wideLandscapeRestoresNormalizedPositionsAcrossSizes() {
        for (width in listOf(560f, 816f, 1024f)) for (value in listOf(-1f, -.4f, 0f, .75f, 1f)) {
            val layout = SubtitleLandscapeLayout(width, value)
            assertEquals(value, layout.valueAt(layout.boundary), .001f)
            assertTrue(layout.boundary >= 60f); assertTrue(width - layout.boundary >= 324f)
        }
        assertEquals(391.52f, SubtitleLandscapeLayout(816f, 0f).boundary, .01f)
    }
}
