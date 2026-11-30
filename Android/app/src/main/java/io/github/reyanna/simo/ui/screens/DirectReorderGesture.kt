package io.github.reyanna.simo.ui.screens

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import kotlinx.coroutines.CancellationException

/**
 * The detector lives outside the lazy container's scrollable modifier so it survives autoscroll.
 * Normal gestures remain untouched. Once a valid long press starts reordering, consume movement
 * in Initial pass: otherwise the inner scrollable consumes the first move and cancels the drag.
 */
internal suspend fun PointerInputScope.detectDirectReorderGestures(
    onDragStart: (Offset) -> Boolean,
    onDrag: (PointerInputChange, Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val pressed = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
        if (!onDragStart(pressed.position)) return@awaitEachGesture
        var finished = false
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == pressed.id }
                if (change == null || change.isConsumed || event.changes.count { it.pressed } > 1) {
                    onDragCancel(); finished = true; break
                }
                if (!change.pressed) {
                    change.consume(); onDragEnd(); finished = true; break
                }
                val delta = change.position - change.previousPosition
                change.consume()
                onDrag(change, delta)
            }
        } catch (cancelled: CancellationException) {
            if (!finished) onDragCancel()
            throw cancelled
        }
    }
}
