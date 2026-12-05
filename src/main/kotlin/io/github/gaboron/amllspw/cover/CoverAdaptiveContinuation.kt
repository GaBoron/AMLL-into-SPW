package io.github.gaboron.amllspw.cover

import kotlin.math.abs
import kotlin.math.roundToInt

/** Each row describes the grain and available original pixels along one side. */
internal fun adaptiveCoverEdges(
    source: IntArray,
    background: BooleanArray,
    margins: List<IntArray?>,
    checkCancellation: () -> Unit,
): IntArray {
    val size = COVER_SAMPLE_SIZE
    val atlas = IntArray(size * CoverSide.entries.size)
    for ((side, edge) in CoverSide.entries.withIndex()) {
        checkCancellation()
        val strip = EdgeStrip(source, background, edge)
        for (along in 0 until size) {
            val (grain, grainConfidence) = strip.grain(along)
            val marginConfidence = margins[side]?.let { strip.marginConfidence(along, it) } ?: 0f
            atlas[side * size + along] = pack(grain * 255f, grainConfidence * 255f, marginConfidence * 255f)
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
    private val depthCount = 11
    private val pixels = IntArray(width * depthCount) { edge.index(it / width, it % width).let(source::get) }
    private val eligible = BooleanArray(pixels.size) { background[edge.index(it / width, it % width)] }
    private val luma = FloatArray(pixels.size) {
        component(pixels[it], 16) * .2126f + component(pixels[it], 8) * .7152f + component(pixels[it], 0) * .0722f
    }

    private fun index(depth: Int, along: Int) = depth * width + along.coerceIn(0, width - 1)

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
