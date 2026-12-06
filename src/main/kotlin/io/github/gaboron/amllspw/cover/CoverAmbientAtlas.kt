package io.github.gaboron.amllspw.cover

import kotlin.math.pow
import kotlin.math.roundToInt

internal const val COVER_AMBIENT_SOURCE = COVER_SAMPLE_SIZE / 2
internal const val COVER_AMBIENT_PLATE = 160
internal const val COVER_AMBIENT_LEVELS = 4
private const val BORDER = (COVER_AMBIENT_PLATE - COVER_AMBIENT_SOURCE) / 2
private const val CHANNELS = 4
private const val LINEAR_STEPS = 8192

private val srgbToLinear = FloatArray(256) { index ->
    val color = index / 255f
    if (color <= .04045f) color / 12.92f else ((color + .055f) / 1.055f).pow(2.4f)
}
private val linearToSrgb = IntArray(LINEAR_STEPS + 1) { index ->
    val color = index / LINEAR_STEPS.toFloat()
    val encoded = if (color <= .0031308f) color * 12.92f else 1.055f * color.pow(1f / 2.4f) - .055f
    (encoded * 255f).roundToInt()
}

/** Blurs weighted cover colors into a padded plane. The padding starts with zero sample weight. */
internal fun coverAmbientAtlas(
    source: IntArray,
    background: BooleanArray,
    field: CoverColorField,
    checkCancellation: () -> Unit,
): IntArray {
    val side = COVER_AMBIENT_PLATE
    val pixels = side * side
    val signal = FloatArray(pixels * CHANNELS)
    val scratch = FloatArray(signal.size)
    val atlas = IntArray(pixels * COVER_AMBIENT_LEVELS)
    for (y in 0 until COVER_AMBIENT_SOURCE) for (x in 0 until COVER_AMBIENT_SOURCE) {
        val output = ((y + BORDER) * side + x + BORDER) * CHANNELS
        for (dy in 0..1) for (dx in 0..1) {
            val sample = (y * 2 + dy) * COVER_SAMPLE_SIZE + x * 2 + dx
            val color = source[sample]
            // Prefer connected background. Other pixels still provide color where a region has no backdrop samples.
            val weight = if (background[sample]) .25f else .065f
            signal[output] += srgbToLinear[component(color, 16)] * weight
            signal[output + 1] += srgbToLinear[component(color, 8)] * weight
            signal[output + 2] += srgbToLinear[component(color, 0)] * weight
            signal[output + 3] += weight
        }
    }

    // Three box passes on each axis approximate a Gaussian. The passes are cumulative.
    val radii = intArrayOf(4, 7, 13, 20)
    for ((level, radius) in radii.withIndex()) {
        checkCancellation()
        repeat(3) {
            blurAmbientPass(signal, scratch, radius, stride = 1, lineStride = side)
            blurAmbientPass(scratch, signal, radius, stride = side, lineStride = 1)
        }
        for (index in 0 until pixels) {
            val start = index * CHANNELS
            val density = signal[start + 3]
            val support = (density / (.030f + level * .012f)).coerceIn(0f, 1f)
            val trust = support * support * (3f - 2f * support)
            val fallback = if (trust < 1f) {
                val x = COVER_PLATE_SIZE / 2 + 2 * (index % side - side / 2)
                val y = COVER_PLATE_SIZE / 2 + 2 * (index / side - side / 2)
                field.color(x, y)
            } else 0
            val scale = if (density > 0.00001f) trust / density else 0f
            fun encode(offset: Int, shift: Int): Int {
                val linear = signal[start + offset] * scale + srgbToLinear[component(fallback, shift)] * (1f - trust)
                return linearToSrgb[(linear * LINEAR_STEPS).roundToInt().coerceIn(0, LINEAR_STEPS)] shl shift
            }
            atlas[level * pixels + index] = (0xff shl 24) or encode(0, 16) or encode(1, 8) or encode(2, 0)
        }
    }
    return atlas
}

private fun blurAmbientPass(
    input: FloatArray,
    output: FloatArray,
    radius: Int,
    stride: Int,
    lineStride: Int,
) {
    val side = COVER_AMBIENT_PLATE
    val pitch = stride * CHANNELS
    val normalizer = 1f / (radius * 2 + 1)
    for (line in 0 until side) {
        val origin = line * lineStride * CHANNELS
        var red = 0f
        var green = 0f
        var blue = 0f
        var weight = 0f
        for (offset in 0..radius) {
            val at = origin + offset * pitch
            red += input[at]
            green += input[at + 1]
            blue += input[at + 2]
            weight += input[at + 3]
        }
        for (offset in 0 until side) {
            val at = origin + offset * pitch
            output[at] = red * normalizer
            output[at + 1] = green * normalizer
            output[at + 2] = blue * normalizer
            output[at + 3] = weight * normalizer
            val leaving = offset - radius
            val arriving = offset + radius + 1
            if (leaving >= 0) {
                val before = origin + leaving * pitch
                red -= input[before]
                green -= input[before + 1]
                blue -= input[before + 2]
                weight -= input[before + 3]
            }
            if (arriving < side) {
                val after = origin + arriving * pitch
                red += input[after]
                green += input[after + 1]
                blue += input[after + 2]
                weight += input[after + 3]
            }
        }
    }
}
