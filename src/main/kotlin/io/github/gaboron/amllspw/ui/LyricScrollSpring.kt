package io.github.gaboron.amllspw.ui

import io.github.gaboron.amllspw.timeline.SpringMotion
import kotlin.math.sqrt

/** Keep each row's spring and delayed target. Only neighbours closing an unsafe gap
 * share an impulse, so a contact above the lead cannot flatten the wave below it. */
internal fun constrainLyricSprings(
    springs: List<SpringMotion>, extents: List<LyricRowExtent?>, focus: Int,
    minimumY: FloatArray, stiffness: Float,
) {
    val frequency = 2f * sqrt(stiffness)
    // The projections are identity operations when both the gaps and their
    // damped velocity bounds are already ordered. Avoid allocating their buffers.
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
    val positions = FloatArray(springs.size) { springs[it].value }
    val velocities = FloatArray(springs.size) { springs[it].velocity }
    val constraints = LyricRowConstraints(extents, focus)
    constraints.constrainPositions(positions, minimumY)
    constraints.constrainVelocities(positions, velocities, frequency, minimumY)
    springs.forEachIndexed { index, spring ->
        spring.transfer(positions[index], velocities[index])
    }
}
