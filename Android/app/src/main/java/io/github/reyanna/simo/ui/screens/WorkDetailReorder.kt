package io.github.reyanna.simo.ui.screens

import androidx.compose.ui.geometry.Offset
import io.github.reyanna.simo.data.MediaRef
import io.github.reyanna.simo.data.WorkMediaOrder

/** Immutable gesture snapshot: hovering never writes the library or moves its source rows. */
internal data class WorkDetailOrderSnapshot(
    val storedCategoryOrder: List<String>,
    val categories: List<String>,
    val items: List<WorkMediaOrder>,
)
internal sealed interface WorkDetailDragContent {
    data class Group(val category: String) : WorkDetailDragContent
    data class Item(val ref: MediaRef) : WorkDetailDragContent
}
internal sealed interface WorkDetailDropTarget {
    val category: String
    data class GroupStart(override val category: String) : WorkDetailDropTarget
    data class GroupEnd(override val category: String) : WorkDetailDropTarget
    data class Neighbor(override val category: String, val ref: MediaRef, val after: Boolean) : WorkDetailDropTarget
    data class GroupEdge(override val category: String, val after: Boolean) : WorkDetailDropTarget
}
internal data class WorkDetailOrderPlan(val categories: List<String>, val items: List<WorkMediaOrder>)
internal data class WorkDetailDragSession(
    val snapshot: WorkDetailOrderSnapshot,
    val content: WorkDetailDragContent,
    val label: String,
    val pointer: Offset,
    val target: WorkDetailDropTarget? = null,
)
internal object WorkDetailReorder {
    fun plan(snapshot: WorkDetailOrderSnapshot, moving: WorkDetailDragContent, target: WorkDetailDropTarget): WorkDetailOrderPlan? {
        require(snapshot.categories.isNotEmpty() && snapshot.categories.all(String::isNotBlank) && snapshot.categories.distinct().size == snapshot.categories.size)
        require(snapshot.items.map { it.ref }.distinct().size == snapshot.items.size && snapshot.items.all { it.categoryKey in snapshot.categories && it.ref !is MediaRef.Clip })
        require(target.category in snapshot.categories)
        val groups = snapshot.categories.associateWith { category -> snapshot.items.filter { it.categoryKey == category }.sortedBy { it.sortOrder }.toMutableList() }.toMutableMap()
        var categories = snapshot.categories
        if (target is WorkDetailDropTarget.Neighbor) require(groups.getValue(target.category).any { it.ref == target.ref })
        when (moving) {
            is WorkDetailDragContent.Group -> {
                require(moving.category in categories)
                if (moving.category == target.category) return null
                val after = when (target) {
                    is WorkDetailDropTarget.GroupEdge -> target.after
                    is WorkDetailDropTarget.GroupStart -> false
                    else -> true
                }
                val reordered = categories.filter { it != moving.category }.toMutableList()
                reordered.add(reordered.indexOf(target.category) + if (after) 1 else 0, moving.category)
                if (reordered == categories) return null
                categories = reordered
            }
            is WorkDetailDragContent.Item -> {
                require(target !is WorkDetailDropTarget.GroupEdge)
                val source = snapshot.items.single { it.ref == moving.ref }
                if (target is WorkDetailDropTarget.Neighbor && target.ref == moving.ref) return null
                val oldTarget = groups.getValue(target.category).map { it.ref }
                groups.values.forEach { items -> items.removeAll { it.ref == moving.ref } }
                val destination = groups.getValue(target.category)
                val insertion = when (target) {
                    is WorkDetailDropTarget.GroupStart -> 0
                    is WorkDetailDropTarget.GroupEnd -> destination.size
                    is WorkDetailDropTarget.Neighbor -> destination.indexOfFirst { it.ref == target.ref }.also { require(it >= 0) } + if (target.after) 1 else 0
                    else -> error("An item requires an item or group boundary")
                }
                destination.add(insertion, source.copy(categoryKey = target.category))
                if (source.categoryKey == target.category && oldTarget == destination.map { it.ref }) return null
            }
        }
        val ordered = categories.flatMap { groups.getValue(it) }.mapIndexed { index, item -> item.copy(sortOrder = index) }
        return WorkDetailOrderPlan(categories, ordered)
    }

    /** 900 dp/s at an edge, smoothly reduced inside its 64 dp activation band. */
    fun scrollPixelsPerFrame(pointerY: Float, top: Float, bottom: Float, density: Float): Float {
        if (bottom <= top || density <= 0f) return 0f
        val band = minOf(64f * density, (bottom - top) / 3f)
        val speed = 15f * density
        return when {
            pointerY < top + band -> -speed * ((top + band - pointerY) / band).coerceIn(0f, 1f)
            pointerY > bottom - band -> speed * ((pointerY - bottom + band) / band).coerceIn(0f, 1f)
            else -> 0f
        }
    }
}
