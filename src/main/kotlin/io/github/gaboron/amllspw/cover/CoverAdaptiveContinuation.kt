package io.github.gaboron.amllspw.cover

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal const val COVER_ADAPTIVE_ROWS = 3

/** Each side stores the gradient, direction and color confidence, then material and source-margin confidence. */
internal fun adaptiveCoverEdges(
    source: IntArray,
    background: BooleanArray,
    margins: List<IntArray?>,
    checkCancellation: () -> Unit,
): IntArray {
    val size = COVER_SAMPLE_SIZE
    val atlas = IntArray(size * COVER_ADAPTIVE_ROWS * CoverSide.entries.size)
    for ((side, edge) in CoverSide.entries.withIndex()) {
        checkCancellation()
        val strip = EdgeStrip(source, background, edge)
        for (along in 0 until size) {
            val row = (side * COVER_ADAPTIVE_ROWS) * size + along
            val near = strip.band(along, 0)
            val middle = strip.band(along, 4)
            val inner = strip.band(along, 8)
            val gradient = FloatArray(3) { channel -> (near.rgb[channel] - inner.rgb[channel]) / 8f }
            val error = gradient.indices.maxOf { channel ->
                abs(near.rgb[channel] + inner.rgb[channel] - 2f * middle.rgb[channel])
            }
            val support = minOf(near.support, middle.support, inner.support)
            val colorConfidence = ramp(.13f, .62f, support) * (1f - ramp(4f, 15f, error)) *
                ramp(.13f, .8f, gradient.maxOf { abs(it) })
            val (slope, directionConfidence) = strip.direction(along)
            val (grain, grainConfidence) = strip.grain(along)
            val marginConfidence = margins[side]?.let { strip.marginConfidence(along, it) } ?: 0f
            fun encodeGradient(channel: Int) = 128f + 24f * gradient[channel].coerceIn(-4f, 4f)
            atlas[row] = pack(encodeGradient(0), encodeGradient(1), encodeGradient(2))
            atlas[row + size] = pack(128f + slope * 96f, directionConfidence * 255f, colorConfidence * 255f)
            atlas[row + 2 * size] = pack(grain * 255f, grainConfidence * 255f, marginConfidence * 255f)
        }
    }
    return atlas
}

/** Same order as the shader, with tangent coordinates increasing in screen space. */
internal enum class CoverSide {
    LEFT, RIGHT, TOP, BOTTOM;

    fun index(depth: Int, along: Int): Int {
        val size = COVER_SAMPLE_SIZE
        return when (this) {
            LEFT -> along * size + depth
            RIGHT -> along * size + size - 1 - depth
            TOP -> depth * size + along
            BOTTOM -> (size - 1 - depth) * size + along
        }
    }
}

private class EdgeStrip(source: IntArray, background: BooleanArray, edge: CoverSide) {
    private val width = COVER_SAMPLE_SIZE
    private val depthCount = 13
    private val pixels = IntArray(width * depthCount) { edge.index(it / width, it % width).let(source::get) }
    private val eligible = BooleanArray(pixels.size) { background[edge.index(it / width, it % width)] }
    private val luma = FloatArray(pixels.size) {
        component(pixels[it], 16) * .2126f + component(pixels[it], 8) * .7152f + component(pixels[it], 0) * .0722f
    }

    private fun index(depth: Int, along: Int) = depth * width + along.coerceIn(0, width - 1)

    data class Band(val rgb: FloatArray, val support: Float)

    fun band(along: Int, start: Int): Band {
        val mean = FloatArray(3)
        var weight = 0f
        var full = 0
        for (depth in start..start + 2) for (offset in -6..6) {
            val at = index(depth, along + offset)
            val gaussian = 7 - abs(offset)
            // Connected background has priority. A small prior lets textured backgrounds contribute.
            val sampleWeight = gaussian * if (eligible[at]) 1f else .18f
            for (channel in mean.indices) mean[channel] += sampleWeight * component(pixels[at], 16 - channel * 8)
            full += gaussian
            weight += sampleWeight
        }
        mean.indices.forEach { mean[it] /= weight }
        return Band(mean, weight / full)
    }

    fun direction(along: Int): Pair<Float, Float> {
        var nn = 0f
        var nt = 0f
        var tt = 0f
        for (depth in 2..10) for (offset in -6..6) {
            val at = along + offset
            val normal = luma[index(depth + 1, at)] - luma[index(depth - 1, at)]
            val tangent = luma[index(depth, at + 1)] - luma[index(depth, at - 1)]
            nn += normal * normal
            nt += normal * tangent
            tt += tangent * tangent
        }
        val energy = nn + tt
        val coherence = sqrt((nn - tt) * (nn - tt) + 4f * nt * nt) / (energy + .01f)
        val slope = -nt / (tt + .01f)
        val safeSlope = slope.coerceIn(-1.25f, 1.25f)
        val support = ramp(.5f, .87f, coherence) * ramp(1000f, 9000f, energy) *
            ramp(.1f, .38f, abs(slope)) * (1f - ramp(1.15f, 1.65f, abs(slope)))
        if (support == 0f) return 0f to 0f
        // Check that the estimated direction reconstructs the edge from deeper known rows.
        var reflectedError = 0f
        var directedError = 0f
        for (depth in 0..3) for (offset in -5..5) {
            val at = along + offset
            val reference = depth + 5
            val sample = luma[index(depth, at)]
            val shifted = at + safeSlope * 5f
            val left = floor(shifted).toInt()
            val fraction = shifted - left
            val a = luma[index(reference, left)]
            val b = luma[index(reference, left + 1)]
            reflectedError += abs(sample - luma[index(reference, at)])
            directedError += abs(sample - (a + (b - a) * fraction))
        }
        val improvement = (reflectedError - directedError) / (reflectedError + .01f)
        val confidence = support * ramp(.15f, .62f, improvement) * (1f - ramp(7f, 22f, directedError / 44f))
        return safeSlope to confidence
    }

    fun grain(along: Int): Pair<Float, Float> {
        var energy = 0f
        var samples = 0
        for (depth in 2..9) for (offset in -7..7) {
            val at = along + offset
            val here = index(depth, at)
            if (!eligible[here]) continue
            val across = luma[index(depth + 1, at)] + luma[index(depth - 1, at)] - 2f * luma[here]
            val beside = luma[index(depth, at + 1)] + luma[index(depth, at - 1)] - 2f * luma[here]
            val variation = minOf(abs(across), abs(beside))
            // Isolated hard boundaries should not be copied as grain.
            if (variation < 34f) {
                energy += variation
                samples++
            }
        }
        return ramp(1f, 10f, energy / samples.coerceAtLeast(1)) to ramp(18f, 88f, samples.toFloat())
    }

    fun marginConfidence(along: Int, margin: IntArray): Float {
        var error = 0f
        for (offset in -4..4) {
            val at = (along + offset).coerceIn(0, width - 1)
            val edge = pixels[index(0, at)]
            val inner = pixels[index(2, at)]
            val outside = margin[at]
            error += (0..16 step 8).maxOf { shift ->
                val value = component(edge, shift)
                val gradient = (value - component(inner, shift)).coerceIn(-5, 5)
                abs(component(outside, shift) - (value + gradient).coerceIn(0, 255))
            }
        }
        return 1f - ramp(7f, 24f, error / 9f)
    }
}

private fun ramp(start: Float, end: Float, value: Float): Float {
    val t = ((value - start) / (end - start)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun pack(red: Float, green: Float, blue: Float): Int {
    fun encode(value: Float) = value.roundToInt().coerceIn(0, 255)
    return (0xff shl 24) or (encode(red) shl 16) or (encode(green) shl 8) or encode(blue)
}
