package io.github.reyanna.simo.ui

import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.screens.*
import org.junit.Assert.*
import org.junit.Test

class WorkDetailReorderTest {
    private val a = MediaRef.Track(1)
    private val b = MediaRef.Track(2)
    private val document = MediaRef.Attachment(3)
    private val bonus = MediaRef.Track(4)
    private val initial = WorkDetailOrderSnapshot(emptyList(), listOf("main", "hidden", "bonus", "attachments", "empty"), listOf(
        WorkMediaOrder(a, "main", 10), WorkMediaOrder(b, "main", 20), WorkMediaOrder(document, "main", 30), WorkMediaOrder(bonus, "bonus", 40)))
    @Test fun itemInsertionUsesTheExactHoveredSideAndLeavesOtherGroupsIntact() {
        val before = WorkDetailReorder.plan(initial, WorkDetailDragContent.Item(document), WorkDetailDropTarget.Neighbor("main", a, false))!!
        assertEquals(listOf(document, a, b, bonus), before.items.map { it.ref })
        val after = WorkDetailReorder.plan(initial, WorkDetailDragContent.Item(a), WorkDetailDropTarget.Neighbor("main", b, true))!!
        assertEquals(listOf(b, a, document, bonus), after.items.map { it.ref })
        assertEquals(initial.categories, after.categories)
        assertEquals(listOf(0, 1, 2, 3), after.items.map { it.sortOrder })
    }
    @Test fun crossGroupAndEmptyGroupMovesPreserveEveryIdentity() {
        val atStart = WorkDetailReorder.plan(initial, WorkDetailDragContent.Item(document), WorkDetailDropTarget.GroupStart("bonus"))!!
        assertEquals(listOf(a, b, document, bonus), atStart.items.map { it.ref })
        assertEquals("bonus", atStart.items.single { it.ref == document }.categoryKey)
        val empty = WorkDetailReorder.plan(initial, WorkDetailDragContent.Item(a), WorkDetailDropTarget.GroupEnd("empty"))!!
        assertEquals(listOf(b, document, bonus, a), empty.items.map { it.ref })
        assertEquals(initial.items.map { it.ref }.toSet(), empty.items.map { it.ref }.toSet())
    }
    @Test fun groupMovesKeepHiddenGroupsAndMixedRowsTogether() {
        val result = WorkDetailReorder.plan(initial, WorkDetailDragContent.Group("bonus"), WorkDetailDropTarget.GroupEdge("main", false))!!
        assertEquals(listOf("bonus", "main", "hidden", "attachments", "empty"), result.categories)
        assertEquals(listOf(bonus, a, b, document), result.items.map { it.ref })
        assertEquals("main", result.items.single { it.ref == document }.categoryKey)
    }
    @Test fun hoveringOwnRowOrOriginalPositionDoesNotProduceAWrite() {
        assertNull(WorkDetailReorder.plan(initial, WorkDetailDragContent.Item(a), WorkDetailDropTarget.Neighbor("main", a, true)))
        assertNull(WorkDetailReorder.plan(initial, WorkDetailDragContent.Item(a), WorkDetailDropTarget.Neighbor("main", b, false)))
        assertNull(WorkDetailReorder.plan(initial, WorkDetailDragContent.Group("main"), WorkDetailDropTarget.GroupEdge("main", true)))
        assertNull(WorkDetailReorder.plan(initial, WorkDetailDragContent.Group("main"), WorkDetailDropTarget.GroupEdge("hidden", false)))
    }
    @Test fun invalidOrStaleNeighborCannotRedirectTheDrop() {
        assertThrows(IllegalArgumentException::class.java) { WorkDetailReorder.plan(initial, WorkDetailDragContent.Item(a), WorkDetailDropTarget.Neighbor("main", bonus, false)) }
        assertThrows(IllegalArgumentException::class.java) { WorkDetailReorder.plan(initial, WorkDetailDragContent.Item(a), WorkDetailDropTarget.GroupEnd("removed")) }
        assertThrows(IllegalArgumentException::class.java) { WorkDetailReorder.plan(initial.copy(items = initial.items + initial.items.first()), WorkDetailDragContent.Item(a), WorkDetailDropTarget.GroupEnd("bonus")) }
    }
    @Test fun autoscrollHasNoMotionInTheMiddleAndIsBoundedAtBothEdges() {
        assertEquals(0f, WorkDetailReorder.scrollPixelsPerFrame(300f, 0f, 600f, 1f), .001f)
        assertEquals(-15f, WorkDetailReorder.scrollPixelsPerFrame(-100f, 0f, 600f, 1f), .001f)
        assertEquals(15f, WorkDetailReorder.scrollPixelsPerFrame(700f, 0f, 600f, 1f), .001f)
        assertEquals(-7.5f, WorkDetailReorder.scrollPixelsPerFrame(32f, 0f, 600f, 1f), .001f)
        assertEquals(30f, WorkDetailReorder.scrollPixelsPerFrame(1200f, 0f, 1200f, 2f), .001f)
    }
}
