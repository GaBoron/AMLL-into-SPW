package io.github.gaboron.amllspw.cover

internal const val COVER_CONTINUATION_FINE = 1
internal const val COVER_CONTINUATION_SOFT = 4
internal const val COVER_CONTINUATION_DIFFUSE = 5
internal const val COVER_CONTINUATION_LEVELS = COVER_CONTINUATION_DIFFUSE + 1

/** Ordered blur scales, including the two used by the original transition. */
internal fun coverEdgeContinuation(source: IntArray): IntArray {
    val fine = blurCover(source, radius = 2)
    val soft = blurCover(blurCover(fine, radius = 7), radius = 7)
    val medium = blurCover(fine, radius = 3)
    val coarse = blurCover(medium, radius = 5)
    val diffuse = blurCover(blurCover(soft, radius = 14), radius = 14)
    return IntArray(source.size * COVER_CONTINUATION_LEVELS).also { atlas ->
        listOf(blurCover(source, radius = 1), fine, medium, coarse, soft, diffuse)
            .forEachIndexed { level, pixels -> pixels.copyInto(atlas, level * source.size) }
    }
}

private fun blurCover(source: IntArray, radius: Int): IntArray {
    val size = COVER_SAMPLE_SIZE
    val count = radius * 2 + 1
    fun pass(input: IntArray, stride: Int, lineStride: Int): IntArray {
        val output = IntArray(input.size)
        for (line in 0 until size) {
            val start = line * lineStride
            var red = 0
            var green = 0
            var blue = 0
            for (offset in -radius..radius) {
                val color = input[start + offset.coerceIn(0, size - 1) * stride]
                red += component(color, 16)
                green += component(color, 8)
                blue += component(color, 0)
            }
            for (offset in 0 until size) {
                output[start + offset * stride] =
                    (0xff shl 24) or ((red / count) shl 16) or ((green / count) shl 8) or (blue / count)
                val removed = input[start + (offset - radius).coerceAtLeast(0) * stride]
                val added = input[start + (offset + radius + 1).coerceAtMost(size - 1) * stride]
                red += component(added, 16) - component(removed, 16)
                green += component(added, 8) - component(removed, 8)
                blue += component(added, 0) - component(removed, 0)
            }
        }
        return output
    }
    return pass(pass(source, 1, size), size, 1)
}
