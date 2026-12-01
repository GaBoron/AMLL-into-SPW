package io.github.gaboron.amllspw.cover

/** Two prefiltered levels for a short, distance-dependent reflection across the crop edge. */
internal fun coverEdgeContinuation(source: IntArray): IntArray {
    val fine = blurCover(source, radius = 2)
    val soft = blurCover(blurCover(fine, radius = 7), radius = 7)
    return fine + soft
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
