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

internal data class PlayerQueueDrag(
    val entry: PlayerQueueEntry, val from: Int, val centerOffset: Float, val y: Float,
    val pickupTravel: Float = 0f,
) {
    val centerY: Float get() = y + centerOffset

    fun visibleCenter(elevation: Float): Float = centerY - pickupTravel * (1f - elevation)

    fun preview(layout: LazyListLayoutInfo): QueueReorderPreview {
        val slot = layout.queueSlot(centerY) ?: from
        return QueueReorderPreview(from, if (slot > from) slot - 1 else slot)
    }
}

internal data class QueueDragLanding(val entry: PlayerQueueEntry, val centerY: Float, val elevation: Float)

internal data class QueueReorderPreview(val from: Int, val to: Int) {
    fun sourceIndex(index: Int): Int = when {
        index == to -> from
        from < to && index in from until to -> index + 1
        to < from && index in (to + 1)..from -> index - 1
        else -> index
    }

    fun move(entries: List<PlayerQueueEntry>): PlayerQueueMove? =
        queueMoveAt(entries, entries[from].id, if (to > from) to + 1 else to)
}

internal val queueHandleWidth = 48.dp

internal fun Modifier.queueDrag(
    entries: List<PlayerQueueEntry>,
    list: LazyListState,
    rowShift: (Int) -> Float,
    onDrag: (PlayerQueueDrag?) -> Unit,
    onDrop: (PlayerQueueDrag, QueueReorderPreview, PlayerQueueMove?) -> Unit,
): Modifier = pointerInput(entries, list) {
    val handle = queueHandleWidth.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (down.position.x < size.width - handle) return@awaitEachGesture
        val row = list.layoutInfo.visibleItemsInfo.lastOrNull {
            val top = it.offset + rowShift(it.index)
            down.position.y >= top && down.position.y < top + it.size
        }
            ?: return@awaitEachGesture
        val entry = entries.getOrNull(row.index) ?: return@awaitEachGesture

        val mouse = down.type == PointerType.Mouse
        if (mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
        // Touch and pen can start an ordinary scroll even over the handle. Hold it to claim
        // the gesture. A mouse can pick up the handle as soon as it moves vertically.
        val center = row.offset + row.size / 2f + rowShift(row.index)
        val pickup = PlayerQueueDrag(entry, row.index, center - down.position.y, down.position.y)
        var heldRow: PlayerQueueDrag? = null
        if (mouse) down.consume()
        else {
            val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            if (held.id != down.id || currentEvent.changes.any { it.id != down.id && it.pressed }) return@awaitEachGesture
            heldRow = pickup.copy(y = held.position.y, pickupTravel = held.position.y - down.position.y)
            onDrag(heldRow)
        }
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.singleOrNull { it.id == down.id } ?: break
                if (event.changes.any { it.id != down.id && it.pressed }) break
                if (change.isConsumed) break
                if (change.changedToUpIgnoreConsumed()) {
                    heldRow?.let { drawn ->
                        change.consume()
                        val preview = pickup.copy(y = change.position.y).preview(list.layoutInfo)
                        onDrop(drawn, preview, preview.move(entries))
                    }
                    break
                }
                if (!change.pressed) break
                if (heldRow == null) {
                    val distance = change.position - down.position
                    if (abs(distance.x) > viewConfiguration.touchSlop && abs(distance.x) > abs(distance.y)) break
                    if (abs(distance.y) < viewConfiguration.touchSlop) continue
                }
                change.consume()
                heldRow = pickup.copy(y = change.position.y,
                    pickupTravel = heldRow?.pickupTravel ?: (change.position.y - down.position.y))
                onDrag(heldRow)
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

internal fun queueDragScrollSpeed(y: Float, start: Int, end: Int, rowHeight: Float): Float {
    val zone = (rowHeight * 1.55f).coerceAtMost((end - start) / 2f)
    if (zone <= 0f) return 0f
    val leading = ((start + zone - y) / zone).coerceIn(0f, 1.75f)
    val trailing = ((y - end + zone) / zone).coerceIn(0f, 1.75f)
    return (trailing * trailing - leading * leading) * rowHeight * 22f
}

internal suspend fun LazyListState.scrollQueueWhileDragging(rowHeight: Float, pointer: () -> Float?) {
    var previous = withFrameNanos { it }
    while (true) {
        val now = withFrameNanos { it }
        val elapsed = ((now - previous) / 1_000_000_000f).coerceAtMost(.05f)
        previous = now
        val y = pointer() ?: return
        val layout = layoutInfo
        val speed = queueDragScrollSpeed(y, layout.viewportStartOffset, layout.viewportEndOffset, rowHeight)
        if (speed != 0f) scrollBy(speed * elapsed)
    }
}
