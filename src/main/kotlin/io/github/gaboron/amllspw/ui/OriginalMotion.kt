// SPDX-License-Identifier: AGPL-3.0-only
// AMLL core/lyric-player/base/{index,spring}.ts (4d8e027), SteveXMH and AMLL contributors.
package io.github.gaboron.amllspw.ui

import io.github.gaboron.amllspw.timeline.CubicBezier
import kotlin.math.pow
import kotlin.math.sqrt

internal data class OriginalSpring(val stiffness: Float, val damping: Float)

internal fun originalSpring(intervalMs: Long?, seeking: Boolean, atEnd: Boolean): OriginalSpring {
    if (seeking) return OriginalSpring(90f, 15f)
    if (atEnd) return OriginalSpring(140f, 22f)
    if (intervalMs == null) return OriginalSpring(90f, 15f)
    val ratio = (800 - intervalMs.coerceIn(100, 800)) / 700f
    val stiffness = 170f + 50f * ratio.pow(.2f)
    return OriginalSpring(stiffness, sqrt(stiffness) * 2.2f)
}

/** Restart the per-line delay on a focus change. Freeze only the target, never the spring velocity. */
internal class OriginalStagger(count: Int) {
    private val pending = FloatArray(count)
    private val deadlines = FloatArray(count)
    private val starts = FloatArray(count)
    private val progress = FloatArray(count)
    private val ease = CubicBezier(.25f, .1f, .25f, 1f)
    private var animated = true
    private var focus = -1

    fun update(rows: List<ViewportMotion.RowMotion>, groups: List<GroupLayout>, targets: FloatArray,
        next: Int, elapsed: Float, dt: Float, snap: Boolean, disableDelay: Boolean, spring: Boolean) {
        if (focus != next) {
            focus = next
            var delay = 0f
            var step = .05f
            for (i in rows.indices) {
                deadlines[i] = delay
                if (targets[i] + groups[i].height >= 0f) {
                    delay += step
                    if (i >= next) step /= 1.05f
                }
            }
        }
        rows.forEachIndexed { i, row ->
            if (snap || disableDelay || animated != spring || elapsed >= deadlines[i]) {
                if (!spring && (animated || targets[i] != pending[i] && progress[i] >= 1f)) {
                    starts[i] = row.y.value
                    progress[i] = 0f
                }
                pending[i] = targets[i]
            }
            when {
                snap -> { progress[i] = 1f; row.y.snap(pending[i]) }
                spring -> row.y.update(pending[i], dt)
                else -> {
                    // The upstream disableSpring style uses a 500 ms CSS ease transition.
                    progress[i] = (progress[i] + dt * 2f).coerceAtMost(1f)
                    row.y.snap(starts[i] + (pending[i] - starts[i]) * ease.transform(progress[i]))
                }
            }
        }
        animated = spring
    }
}
