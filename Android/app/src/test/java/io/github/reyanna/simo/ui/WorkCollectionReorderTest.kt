package io.github.reyanna.simo.ui

import io.github.reyanna.simo.ui.screens.reorderWorkIds
import org.junit.Assert.*
import org.junit.Test

class WorkCollectionReorderTest {
    @Test fun hoveredSideControlsInsertionWithoutLosingFilteredItems() {
        val ids = listOf(4L, 8L, 12L)
        assertEquals(listOf(8L, 4L, 12L), reorderWorkIds(ids, 4, 12, false))
        assertEquals(listOf(8L, 12L, 4L), reorderWorkIds(ids, 4, 12, true))
        assertEquals(listOf(12L, 4L, 8L), reorderWorkIds(ids, 12, 4, false))
        assertEquals(listOf(4L, 8L, 12L), ids)
    }
    @Test fun ownPositionAndInvalidSnapshotProduceNoCommit() {
        val ids = listOf(1L, 2L, 3L)
        assertNull(reorderWorkIds(ids, 1, 1, true))
        assertNull(reorderWorkIds(ids, 1, 2, false))
        assertNull(reorderWorkIds(ids, 1, 4, false))
        assertNull(reorderWorkIds(listOf(1, 1, 2), 1, 2, false))
    }
}
