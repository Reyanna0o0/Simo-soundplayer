package io.github.reyanna.simo.ui.screens

import androidx.compose.ui.geometry.Offset

internal data class WorkCollectionDrag(val ids: List<Long>, val moving: Long, val pointer: Offset,
    val target: Long? = null, val after: Boolean = false)

/** A hovered edge is a proposal only. Returning null also makes a stationary long press a no-op. */
internal fun reorderWorkIds(ids: List<Long>, moving: Long, target: Long, after: Boolean): List<Long>? {
    if (ids.distinct().size != ids.size || moving !in ids || target !in ids || moving == target) return null
    val result = ids.filter { it != moving }.toMutableList()
    result.add(result.indexOf(target) + if (after) 1 else 0, moving)
    return result.takeUnless { it == ids }
}
