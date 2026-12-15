package io.github.gaboron.amllspw.ui

import kotlin.math.roundToInt

internal data class LyricScrollLead(val offset: Float, val step: Int = 0)

/** Move the spring's destination through a long phrase, leaving activation on the audio clock. */
internal fun lyricScrollLead(
    groups: List<GroupLayout>, geometry: LyricGeometry, focus: Int, timeMs: Long,
    height: Float, offset: Float, playbackRate: Float,
): LyricScrollLead {
    if (height <= 0f) return LyricScrollLead(offset)
    val group = groups[focus]
    val start = group.rows.minOf { it.line.startMs }
    if (timeMs < start) return LyricScrollLead(offset)
    val end = group.rows.maxOf { it.line.endMs }
    val top = geometry.tops[focus]
    val head = top - lyricViewportTopMargin(height)
    val tail = top + geometry.mainHeights[focus] - height + lyricViewportBottomMargin(height)
    val rate = playbackRate.coerceIn(.1f, 8f)
    // Each reading stop is a normal spring retarget. Leave a full beat for the
    // opening and closing lines, and merge stops when the phrase is too short.
    val overflow = (tail - head).coerceAtLeast(0f)
    if (overflow > 0f) {
        val duration = (end - start).coerceAtLeast(1L)
        val stride = group.rows.first().emPx * 2f
        val stops = minOf(
            (overflow / stride.coerceAtLeast(1f)).roundToInt().coerceAtLeast(1),
            (duration / (rate * 600f)).toInt().coerceAtLeast(1),
        )
        val step = ((timeMs - start).toDouble() * (stops + 1) / duration).toInt().coerceAtMost(stops)
        return LyricScrollLead(offset + overflow * step / stops, step)
    }
    val next = groups.getOrNull(focus + 1) ?: return LyricScrollLead(offset)
    val boundary = next.rows.minOf { it.line.startMs }
    if (boundary < end || boundary <= timeMs || boundary - end >= 7_000) return LyricScrollLead(offset)

    // Blend into the next step only as the cadence tightens or the next row
    // approaches the lower edge. Keep the current head inside the reading area.
    val interval = (boundary - start) / rate
    val distance = geometry.tops[focus + 1] - top
    val density = smoothStep((650f - interval) / 430f)
    val pressure = smoothStep(((geometry.tops[focus + 1] - offset) / height - .57f) / .33f)
    val window = minOf(interval, 360f + 200f * pressure)
    val phase = smoothStep(1f - (boundary - timeMs) / (rate * window))
    val room = (head - offset).coerceAtLeast(0f)
    val advance = minOf(room, distance * maxOf(.65f * density, .45f * pressure))
    return LyricScrollLead(offset + advance * phase)
}

private fun smoothStep(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
