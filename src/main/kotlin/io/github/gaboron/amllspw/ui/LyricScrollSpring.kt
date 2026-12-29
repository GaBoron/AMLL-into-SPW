package io.github.gaboron.amllspw.ui

import io.github.gaboron.amllspw.timeline.SpringMotion
import kotlin.math.sqrt

/** Keep each row's spring and delayed target. Only neighbours closing an unsafe gap
 * share an impulse, so a contact above the lead cannot flatten the wave below it. */
internal fun LyricRowConstraints.constrainLyricSprings(
    springs: List<SpringMotion>, extents: List<LyricRowExtent?>, focus: Int,
    minimumY: FloatArray, stiffness: Float,
) {
    val frequency = 2f * sqrt(stiffness)
    // The projections are identity operations when both the gaps and their
    // damped velocity bounds are already ordered. Skip both passes in that case.
    var previousBottom = Float.NEGATIVE_INFINITY
    var previousSpeed = 0f
    val contact = springs.indices.any { index ->
        val extent = extents[index] ?: return@any false
        val row = springs[index]
        val gap = row.value + extent.top - previousBottom
        val margin = row.value - minimumY[index]
        val unsafe = gap < 0f || row.velocity - previousSpeed < -frequency * gap ||
            margin < 0f || row.velocity < -frequency * margin
        previousBottom = row.value + extent.bottom + LYRIC_INK_GAP
        previousSpeed = row.velocity
        unsafe
    }
    if (!contact) return
    resolve(springs, extents, focus, minimumY, frequency)
}
