package io.github.gaboron.amllspw.ui

import io.github.gaboron.amllspw.timeline.SpringMotion

internal const val LYRIC_INK_GAP = 4f

internal data class LyricRowExtent(val top: Float, val bottom: Float)

/** Measure the text being painted, rather than treating all reserved spacing as occupied. */
internal inline fun lyricRowExtent(group: GroupLayout, backgroundSlide: Float, previous: LyricRowExtent? = null,
    visible: (Int) -> Boolean): LyricRowExtent? {
    val background = group.backgroundHeight
    var rowTop = 0f
    var top = Float.POSITIVE_INFINITY
    var bottom = Float.NEGATIVE_INFINITY
    group.rows.forEachIndexed { index, row ->
        if (visible(index)) {
            val y = rowTop + if (row.line.background) backgroundSlide.coerceIn(-80f, 0f) / 100f * background else 0f
            top = minOf(top, y)
            bottom = maxOf(bottom, y + group.rowHeights[index] - 10f)
        }
        rowTop += group.rowHeights[index]
    }
    if (previous != null && previous.top == top && previous.bottom == bottom) return previous
    return if (top.isFinite()) LyricRowExtent(top, bottom) else null
}

/** Scratch storage belongs to one viewport layout. Rebuild the visible prefix on every contact. */
internal class LyricRowConstraints(size: Int) {
    private val indices = IntArray(size)
    private val separation = DoubleArray(size)
    private val coordinates = DoubleArray(size)
    private val sums = DoubleArray(size)
    private val mass = DoubleArray(size)
    private val bounds = DoubleArray(size)
    private val starts = IntArray(size)

    fun resolve(springs: List<SpringMotion>, extents: List<LyricRowExtent?>, focus: Int,
        minimumY: FloatArray, frequency: Float) {
        var count = 0
        var previous: LyricRowExtent? = null
        for (index in extents.indices) {
            val extent = extents[index] ?: continue
            indices[count] = index
            if (previous != null) {
                separation[count] = separation[count - 1] + maxOf(0f, previous.bottom - extent.top + LYRIC_INK_GAP)
            }
            previous = extent
            count++
        }

        // Correct positions before computing the velocity bounds from the new gaps.
        project(count, focus, minimumY, 1.0,
            coordinate = { index, offset -> springs[index].value.toDouble() - offset },
            adjust = { index, delta -> springs[index].value += delta })

        // Relative velocity >= -frequency * gap preserves separation under critical damping.
        // Uniform scroll velocity cancels out, preserving the rebound.
        project(count, focus, minimumY, frequency.toDouble(),
            coordinate = { index, offset ->
                val row = springs[index]
                row.velocity + frequency * (row.value.toDouble() - offset)
            },
            adjust = { index, delta ->
                val row = springs[index]
                row.transfer(row.value, row.velocity + delta)
            })
    }

    private fun mean(block: Int) = maxOf(sums[block] / mass[block], bounds[block])

    /** Weighted isotonic regression resolves all neighbouring contacts in linear time. */
    private inline fun project(count: Int, focus: Int, minimumY: FloatArray, scale: Double,
        coordinate: (Int, Double) -> Double, adjust: (Int, Float) -> Unit) {
        var blocks = 0
        for (i in 0 until count) {
            val index = indices[i]
            val value = coordinate(index, separation[i])
            coordinates[i] = value
            // The current lead has more inertia when a crowded pair shares an impulse.
            val weight = if (index == focus) 8.0 else 1.0
            sums[blocks] = value * weight
            mass[blocks] = weight
            bounds[blocks] = scale * (minimumY[index].toDouble() - separation[i])
            starts[blocks] = i
            blocks++
            while (blocks > 1 && mean(blocks - 2) > mean(blocks - 1)) {
                val lower = blocks - 1
                val upper = lower - 1
                sums[upper] += sums[lower]
                mass[upper] += mass[lower]
                bounds[upper] = maxOf(bounds[upper], bounds[lower])
                blocks--
            }
        }
        for (block in 0 until blocks) {
            val value = mean(block)
            val end = if (block + 1 < blocks) starts[block + 1] else count
            for (i in starts[block] until end) {
                adjust(indices[i], (value - coordinates[i]).toFloat())
            }
        }
    }
}
