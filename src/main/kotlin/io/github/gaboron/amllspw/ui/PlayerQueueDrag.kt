package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

internal data class PlayerQueueDrag(val id: String, val y: Float)

internal val queueHandleWidth = 48.dp

internal fun Modifier.queueDrag(
    entries: List<PlayerQueueEntry>,
    list: LazyListState,
    onDrag: (PlayerQueueDrag?) -> Unit,
    onDrop: (PlayerQueueMove) -> Unit,
): Modifier = pointerInput(entries, list) {
    val handle = queueHandleWidth.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (down.position.x < size.width - handle) return@awaitEachGesture
        val row = list.layoutInfo.visibleItemsInfo.firstOrNull { down.position.y >= it.offset && down.position.y < it.offset + it.size }
            ?: return@awaitEachGesture
        val id = entries.getOrNull(row.index)?.id ?: return@awaitEachGesture

        val mouse = down.type == PointerType.Mouse
        if (mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
        // Touch and pen can start an ordinary scroll even over the handle. Hold it to claim
        // the gesture. A mouse can pick up the handle as soon as it moves vertically.
        var dragging = !mouse
        if (mouse) down.consume()
        else {
            val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            if (held.id != down.id || currentEvent.changes.any { it.id != down.id && it.pressed }) return@awaitEachGesture
            onDrag(PlayerQueueDrag(id, held.position.y))
        }
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.singleOrNull { it.id == down.id } ?: break
                if (event.changes.any { it.id != down.id && it.pressed }) break
                if (change.changedToUpIgnoreConsumed()) {
                    if (dragging) {
                        change.consume()
                        list.layoutInfo.queueSlot(change.position.y)?.let { slot -> queueMoveAt(entries, id, slot)?.let(onDrop) }
                    }
                    break
                }
                if (!change.pressed || change.isConsumed) break
                if (!dragging) {
                    val distance = change.position - down.position
                    if (abs(distance.x) > viewConfiguration.touchSlop && abs(distance.x) > abs(distance.y)) break
                    if (abs(distance.y) < viewConfiguration.touchSlop) continue
                    dragging = true
                }
                change.consume()
                onDrag(PlayerQueueDrag(id, change.position.y))
            }
        } finally {
            onDrag(null)
        }
    }
}

internal fun LazyListLayoutInfo.queueSlot(y: Float): Int? {
    val last = visibleItemsInfo.lastOrNull() ?: return null
    return visibleItemsInfo.firstOrNull { y < it.offset + it.size / 2f }?.index ?: last.index + 1
}

internal suspend fun LazyListState.scrollQueueWhileDragging(edge: Float, pointer: () -> Float?) {
    var previous = withFrameNanos { it }
    while (true) {
        val now = withFrameNanos { it }
        val elapsed = ((now - previous) / 1_000_000_000f).coerceAtMost(.05f)
        previous = now
        val y = pointer() ?: return
        val start = layoutInfo.viewportStartOffset
        val end = layoutInfo.viewportEndOffset
        val zone = edge.coerceAtMost((end - start) / 2f)
        if (zone <= 0) continue
        val leading = ((start + zone - y) / zone).coerceIn(0f, 1f)
        val trailing = ((y - end + zone) / zone).coerceIn(0f, 1f)
        val direction = trailing * trailing - leading * leading
        if (direction != 0f) scrollBy(direction * edge * 18f * elapsed)
    }
}
