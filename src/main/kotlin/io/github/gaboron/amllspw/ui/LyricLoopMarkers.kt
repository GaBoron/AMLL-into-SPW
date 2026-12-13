package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import io.github.gaboron.amllspw.timeline.LyricLoop

/** Claim these clicks before the ordinary tap/double-tap recognizer can seek. */
internal fun Modifier.lyricLoopClicks(viewport: ViewportMotion, select: (Int?) -> Unit) =
    pointerInput(viewport) {
        awaitEachGesture {
            var event: PointerEvent
            do {
                event = awaitPointerEvent(PointerEventPass.Initial)
            } while (event.type != PointerEventType.Press)
            val down = event.changes.singleOrNull() ?: return@awaitEachGesture
            if (down.isConsumed || !down.changedToDownIgnoreConsumed()) return@awaitEachGesture
            val index = when {
                event.buttons.isTertiaryPressed -> viewport.hits.firstOrNull {
                    it.bounds.contains(down.position) || it.marker?.contains(down.position) == true
                }?.documentIndex ?: return@awaitEachGesture
                event.buttons.isPrimaryPressed &&
                    viewport.hits.any { it.marker?.contains(down.position) == true } -> null
                else -> return@awaitEachGesture
            }
            down.consume()
            while (true) {
                val next = awaitPointerEvent(PointerEventPass.Initial)
                val change = next.changes.singleOrNull() ?: break
                if (change.id != down.id || change.isConsumed || next.type == PointerEventType.Exit ||
                    next.type == PointerEventType.Press || next.type == PointerEventType.Scroll ||
                    (change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                change.consume()
                if (!change.pressed) {
                    if (next.type == PointerEventType.Release) select(index)
                    break
                }
            }
        }
    }

/** Draw in the existing gutter, independent of line wrapping, row scale and lyric blur. */
internal fun DrawScope.paintLoopMarker(
    loop: LyricLoop, row: LineLayout, bounds: Rect, margin: Float, color: Color,
    visibility: Float, labels: List<TextLayoutResult>, pointer: Offset?,
): Rect? {
    val a = loop.a == row.documentIndex
    val b = loop.b == row.documentIndex
    if (!a && !b) return null
    val count = if (a && b) 2 else 1
    val gap = if (count == 2) 2f * density else 0f
    val height = minOf(17f * density, (bounds.height - gap) / count)
    val width = minOf(21f * density, margin * .88f)
    if (height <= 0f || width <= 0f) return null
    val left = if (row.line.duet) size.width - margin else 0f
    val centerX = left + margin / 2
    val total = height * count + gap
    val top = bounds.top + (row.rubyHeight + row.emPx * .62f - total / 2)
        .coerceIn(0f, (bounds.height - total).coerceAtLeast(0f))
    val hit = Rect(left, maxOf(bounds.top, top - 4f * density),
        left + margin, minOf(bounds.bottom, top + total + 4f * density))
    val alpha = visibility.coerceIn(0f, 1f)
    val fill = color.copy(alpha = alpha * if (pointer != null && hit.contains(pointer)) 1f else .85f)
    val ink = if (color.luminance() > .35f) Color.Black else Color.White
    repeat(count) { slot ->
        val label = labels[if (a) slot else 1]
        val y = top + slot * (height + gap)
        val badge = Rect(centerX - width / 2, y, centerX + width / 2, y + height)
        drawRoundRect(fill, badge.topLeft, badge.size, CornerRadius(minOf(width, height) * .27f))
        val origin = badge.center
        val factor = minOf(width * .85f / label.size.width, height / label.size.height)
        scale(factor, origin) {
            drawText(label, ink.copy(alpha = alpha), origin - Offset(label.size.width / 2f, label.size.height / 2f))
        }
    }
    return hit
}
