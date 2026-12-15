package io.github.gaboron.amllspw.ui

/** A delayed row should join the wave before the next beat or a long travel closes its gap. */
internal fun lyricStaggerSeconds(groups: List<GroupLayout>, focus: Int, height: Float, rate: Float): Float {
    val next = groups.getOrNull(focus + 1) ?: return .045f
    val current = groups[focus]
    val interval = (next.rows.minOf { it.line.startMs } - current.rows.minOf { it.line.startMs }) /
        rate.coerceIn(.1f, 8f)
    val cadence = smoothStep((650f - interval) / 500f)
    val travel = maxOf(current.height, groups.getOrNull(focus - 1)?.height ?: 0f)
    val size = smoothStep((travel / height.coerceAtLeast(1f) - .28f) / .55f)
    return .045f - .035f * maxOf(cadence, size)
}

/** Move the spring's destination through a long phrase, leaving activation on the audio clock. */
internal fun lyricScrollLead(
    groups: List<GroupLayout>, geometry: LyricGeometry, focus: Int, timeMs: Long,
    height: Float, offset: Float, playbackRate: Float,
): Float {
    if (height <= 0f) return offset
    val group = groups[focus]
    val start = group.rows.minOf { it.line.startMs }
    if (timeMs < start) return offset
    val end = group.rows.maxOf { it.line.endMs }
    val top = geometry.tops[focus]
    val head = top - lyricViewportTopMargin(height)
    val tail = top + geometry.mainHeights[focus] - height + lyricViewportBottomMargin(height)
    val rate = playbackRate.coerceIn(.1f, 8f)
    // A paragraph taller than the reading area starts at its first line. Give the
    // spring time to reach the last line before the phrase ends, including at EOF.
    val duration = (end - start).coerceAtLeast(1L)
    val settle = minOf(duration * .25f, 240f * rate)
    val progress = ((timeMs - start) / (duration - settle)).coerceIn(0f, 1f)
    val pan = (tail - head).coerceAtLeast(0f) * progress
    val base = offset + pan
    val next = groups.getOrNull(focus + 1) ?: return base
    val boundary = next.rows.minOf { it.line.startMs }
    if (boundary < end || boundary <= timeMs || boundary - end >= 7_000) return base

    // Blend into the next step only as the cadence tightens or the next row
    // approaches the lower edge. Keep the current head inside the reading area.
    val interval = (boundary - start) / rate
    val distance = geometry.tops[focus + 1] - top
    val density = smoothStep((650f - interval) / 430f)
    val pressure = smoothStep(((geometry.tops[focus + 1] - base) / height - .57f) / .33f)
    val window = minOf(interval, 360f + 200f * pressure)
    val phase = smoothStep(1f - (boundary - timeMs) / (rate * window))
    val room = (head - offset).coerceAtLeast(0f)
    val advance = minOf(room, distance * maxOf(.65f * density, .45f * pressure))
    return base + advance * phase
}

private fun smoothStep(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
