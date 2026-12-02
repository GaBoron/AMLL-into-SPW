package io.github.gaboron.amllspw.verify

import androidx.compose.ui.graphics.toComposeImageBitmap
import io.github.gaboron.amllspw.cover.COVER_ADAPTIVE_ROWS
import io.github.gaboron.amllspw.cover.COVER_SAMPLE_SIZE
import io.github.gaboron.amllspw.cover.CoverExtension
import io.github.gaboron.amllspw.cover.CoverSide
import io.github.gaboron.amllspw.cover.ImmersiveCoverRenderer
import io.github.gaboron.amllspw.cover.adaptiveCoverEdges
import io.github.gaboron.amllspw.cover.component
import io.github.gaboron.amllspw.cover.prepareImmersiveCover
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import java.awt.image.BufferedImage
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

private const val PAINTED_SIDE = 256
private const val FRAME_WIDTH = 512
private const val FRAME_HEIGHT = 332
private const val COVER_LEFT = 20
private const val COVER_TOP = 38
private const val COVER_RIGHT = COVER_LEFT + PAINTED_SIDE

internal fun verifyAdaptiveCoverExtension() {
    verifyLocalEvidence()

    val stripes = renderExtensions { _, y -> stripe(y.toDouble()) }
    for (frame in stripes.values) {
        check(frame[COVER_LEFT + 128, COVER_TOP + 128] == stripe(128.0))
        for (y in COVER_TOP + 32..COVER_TOP + 220) {
            check(abs(frame[COVER_RIGHT - 1, y] - frame[COVER_RIGHT, y]) <= 4) {
                "The same-size artwork developed a seam at the crop boundary"
            }
        }
    }
    fun contrast(frame: CoverFrame, distance: Int): Int {
        val strip = (60..195).map { y -> frame[COVER_RIGHT + distance, COVER_TOP + y] }
        return strip.max() - strip.min()
    }
    val original = stripes.getValue(CoverExtension.ORIGINAL)
    val gradual = stripes.getValue(CoverExtension.GRADUAL)
    val near = contrast(gradual, 12)
    val middle = contrast(gradual, 72)
    val outer = contrast(gradual, 162)
    check(middle >= contrast(original, 72) + 12 && near > middle && middle > outer + 10) {
        "The added blur scales failed to spread detail loss across the transition: original " +
            "${contrast(original, 72)}, gradual $near/$middle/$outer"
    }
    check((13..182).maxOf { abs(contrast(gradual, it) - contrast(gradual, it - 1)) } <= 4) {
        "Switching blur scales introduced a visible step"
    }

    // A thin shape set back from the edge used to be reflected into a much wider exterior stripe.
    val insetShape = renderExtensions { x, y -> if (x in 222..235 && y in 60..195) 231 else 66 }
    val ghostPeaks = insetShape.mapValues { (_, frame) ->
        (52..126).maxOf { distance -> frame[COVER_RIGHT + distance, COVER_TOP + 128] - 66 }
    }
    check(ghostPeaks.getValue(CoverExtension.ORIGINAL) >= 24 &&
        ghostPeaks.getValue(CoverExtension.GRADUAL) <= 10 && ghostPeaks.getValue(CoverExtension.ADAPTIVE) <= 10) {
        "A shape within the artwork was stretched into the backdrop: $ghostPeaks"
    }
    val adaptiveShape = insetShape.getValue(CoverExtension.ADAPTIVE)
    check(adaptiveShape[COVER_RIGHT + 28, COVER_TOP + 128] <= 82) {
        "Reflection copied a high-contrast inset shape into the seam"
    }

    val square = renderExtensions { x, _ -> (66 + x * .49).roundToInt() }
    val wide = renderExtensions(width = 384) { x, _ ->
        val centeredX = x - 64
        (66 + centeredX * .49 + maxOf(centeredX - 256, 0) * .24).roundToInt().coerceIn(0, 255)
    }
    val probeX = COVER_RIGHT + 24
    val probeY = COVER_TOP + 133
    check(square.getValue(CoverExtension.ADAPTIVE)[probeX, probeY] >=
        square.getValue(CoverExtension.GRADUAL)[probeX, probeY] + 5) {
        "The reliable edge color gradient was not continued outside the square"
    }
    check(wide.getValue(CoverExtension.GRADUAL)[probeX, probeY] ==
        square.getValue(CoverExtension.GRADUAL)[probeX, probeY])
    check(wide.getValue(CoverExtension.ADAPTIVE)[probeX, probeY] >=
        square.getValue(CoverExtension.ADAPTIVE)[probeX, probeY] + 4) {
        "The adaptive renderer failed to recover the continuous pixels outside the square crop"
    }
    println("Cover extension: continuous blur, bounded geometry, gradient, and source margins passed")
}

private fun verifyLocalEvidence() {
    val size = COVER_SAMPLE_SIZE
    val quiet = 42
    val textured = 78
    val source = IntArray(size * size) { index ->
        val x = index % size
        val y = index / size
        val grain = if (y in 62..100) ((x xor y) and 1) * 12 - 6 else 0
        val value = (62 + x + grain).coerceIn(0, 255)
        0xff000000.toInt() or (value * 0x010101)
    }
    val sameMargin = IntArray(size) { 0xffbfbfbf.toInt() }
    val unrelatedMargin = IntArray(size) { 0xffff0000.toInt() }
    val atlas = adaptiveCoverEdges(source, BooleanArray(source.size) { true },
        listOf(unrelatedMargin, sameMargin, null, null)) {}
    fun read(side: CoverSide, row: Int, along: Int, channel: Int): Int =
        component(atlas[(side.ordinal * COVER_ADAPTIVE_ROWS + row) * size + along], channel)
    check(read(CoverSide.RIGHT, 0, quiet, 16) == 152)
    check(read(CoverSide.RIGHT, 1, quiet, 0) >= 245)
    check(read(CoverSide.RIGHT, 2, textured, 16) > 150 && read(CoverSide.RIGHT, 2, quiet, 16) == 0)
    check(read(CoverSide.RIGHT, 2, quiet, 8) >= 245) { "Flat regions should actively suppress borrowed grain" }
    check(read(CoverSide.RIGHT, 2, quiet, 0) >= 245 && read(CoverSide.LEFT, 2, quiet, 0) == 0)
    check(read(CoverSide.RIGHT, 1, quiet, 16) >= 245) { "A smooth edge should retain its short reflection" }
}

private fun stripe(phase: Double) = (128 + 53 * sin(phase * 2 * PI / 56)).roundToInt()

private class CoverFrame(private val values: IntArray) {
    operator fun get(x: Int, y: Int) = values[y * FRAME_WIDTH + x]
}

private fun renderExtensions(width: Int = PAINTED_SIDE, source: (Int, Int) -> Int): Map<CoverExtension, CoverFrame> {
    val artwork = BufferedImage(width, PAINTED_SIDE, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until PAINTED_SIDE) for (x in 0 until width) {
        artwork.setRGB(x, y, source(x, y) * 0x010101)
    }
    val cover = prepareImmersiveCover(artwork.toComposeImageBitmap()) {}
    checkNotNull(cover.adaptiveEdges)
    val anchor = Rect.makeXYWH(COVER_LEFT.toFloat(), COVER_TOP.toFloat(), PAINTED_SIDE.toFloat(), PAINTED_SIDE.toFloat())
    return ImmersiveCoverRenderer.makeEffect().use { effect ->
        Surface.makeRasterN32Premul(FRAME_WIDTH, FRAME_HEIGHT).use { surface ->
            Bitmap().use { bitmap ->
                check(bitmap.allocPixels(surface.imageInfo))
                CoverExtension.entries.associateWith { extension ->
                    ImmersiveCoverRenderer(effect, cover, extension).use { renderer ->
                        renderer.draw(surface.canvas, FRAME_WIDTH.toFloat(), FRAME_HEIGHT.toFloat(), anchor)
                    }
                    check(surface.readPixels(bitmap, 0, 0))
                    CoverFrame(IntArray(FRAME_WIDTH * FRAME_HEIGHT) { index ->
                        bitmap.getColor(index % FRAME_WIDTH, index / FRAME_WIDTH) and 255
                    })
                }
            }
        }
    }
}
