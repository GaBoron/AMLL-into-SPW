package io.github.gaboron.amllspw.verify

import androidx.compose.ui.graphics.toComposeImageBitmap
import io.github.gaboron.amllspw.cover.COVER_SAMPLE_SIZE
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
private const val FRAME_HEIGHT = 384
private const val COVER_LEFT = 20
private const val COVER_TOP = 38
private const val COVER_RIGHT = COVER_LEFT + PAINTED_SIDE
private const val COVER_BOTTOM = COVER_TOP + PAINTED_SIDE

internal fun verifyAdaptiveCoverExtension() {
    verifyLocalEvidence()
    verifyNoStretchedContours()
    verifyNoDistantAxisBands()
    verifyCompactCoverDiffusion()

    val sky = 0x343953
    val colorStudy = renderExtension(coverTop = 164) { x, y ->
        when {
            y < 55 -> sky
            x > 166 -> 0xd49d47
            else -> 0x497d65
        }
    }
    val topDistances = listOf(8, 55, 110, 160)
    for (distance in topDistances) {
        val top = colorStudy[COVER_LEFT + 128, 164 - distance]
        check(colorDifference(top, sky) <= 12) {
            "A stable top edge lost its color to the other edges at $distance pixels: ${top.toUInt().toString(16)}"
        }
    }
    val right = colorStudy[FRAME_WIDTH - 10, 164 + 160]
    check(colorDifference(right, 0xd49d47) <= 16) {
        "A different stable right edge did not keep its own color: ${right.toUInt().toString(16)}"
    }

    val waves = renderExtension { _, y -> gray(wave(y)) }
    check(waves.grayAt(COVER_LEFT + 128, COVER_TOP + 128) == wave(128))
    for (y in COVER_TOP + 32..COVER_BOTTOM - 32) {
        check(abs(waves.grayAt(COVER_RIGHT - 1, y) - waves.grayAt(COVER_RIGHT, y)) <= 4) {
            "The ambient field introduced a crop seam"
        }
    }
    fun contrast(distance: Int): Int {
        val column = (56..195).map { y -> waves.grayAt(COVER_RIGHT + distance, COVER_TOP + y) }
        return column.max() - column.min()
    }
    val near = contrast(8)
    val middle = contrast(56)
    val outer = contrast(145)
    check(near > middle + 8 && middle >= outer + 5) {
        "Broad color should decay over distance rather than disappear at the seam: $near/$middle/$outer"
    }
    for (distance in 9..155) for (y in COVER_TOP + 56..COVER_TOP + 195) {
        val x = COVER_RIGHT + distance
        check(abs(waves.grayAt(x, y) - waves.grayAt(x - 1, y)) <= 4) {
            "Changing blur radius caused a luminance step at $distance pixels from the cover"
        }
    }

    println("Cover extension: radial color diffusion, edge and blur continuity, and localized contours passed")
}

private fun verifyNoStretchedContours() {
    val ground = 0x456b76
    val branch = renderExtension { x, y ->
        val stem = 118 + (PAINTED_SIDE - x) / 4
        if (x >= 165 && (abs(y - stem) <= 2 || abs(y - stem + (PAINTED_SIDE - x) / 5) <= 1)) 0xd0f5ff
        else ground
    }
    val paper = 0xa5914d
    val lettering = renderExtension { x, y ->
        val row = y % 31
        if (y in 40..224 && x + row / 4 >= 235 && (row in 7..11 || row in 18..20 && x < 251)) 0x201b10
        else paper
    }
    val night = 0x234659
    val cornerLight = renderExtension { x, y ->
        val dx = PAINTED_SIDE - 4 - x
        val dy = PAINTED_SIDE - 7 - y
        if (dx * dx + dy * dy < 9 * 9) 0xb6eeff else night
    }
    val poster = renderExtension { x, y ->
        when {
            y > 190 + (x - 128) / 4 -> 0xeb7832
            y > 182 + (x - 128) / 4 && y <= 188 + (x - 128) / 4 -> 0xfff4a3
            else -> 0xe2b937
        }
    }
    fun maxError(frame: CoverFrame, color: Int, xs: IntRange, ys: IntRange): Int =
        xs.maxOf { x -> ys.maxOf { y -> colorDifference(frame[x, y], color) } }
    val branchTrail = maxError(branch, ground, COVER_RIGHT + 38..COVER_RIGHT + 150, COVER_TOP + 108..COVER_TOP + 138)
    val letterTrail = maxError(lettering, paper, COVER_RIGHT + 35..COVER_RIGHT + 120, COVER_TOP + 42..COVER_TOP + 223)
    val brightColumn = maxError(cornerLight, night, COVER_RIGHT - 25..COVER_RIGHT + 35, COVER_BOTTOM + 36..COVER_BOTTOM + 71)
    check(branchTrail <= 10 && letterTrail <= 10 && brightColumn <= 10) {
        "An edge detail extended into a trail: branch $branchTrail, lettering $letterTrail, corner $brightColumn"
    }
    val above = poster[COVER_RIGHT + 58, COVER_TOP + 185]
    val below = poster[COVER_RIGHT + 58, COVER_TOP + 243]
    check(component(above, 8) >= component(below, 8) + 16) {
        "The wide color regions of a high-contrast cover should still inform the extension"
    }
}

private fun verifyNoDistantAxisBands() {
    // Bright window dividers and dark figure silhouettes touching a cover can
    // produce long stripes if any single row or column is extended on its own.
    val cover = renderExtension { x, y ->
        val color = when {
            x + y < 195 -> 0x365c61
            y < 183 -> 0x203745
            else -> 0x30596b
        }
        when {
            x > 208 && (y in 48..58 || y in 103..115 || y in 165..176) -> 0x9de0d2
            y > 208 && (x in 86..99 || x in 136..152 || x in 181..197) -> 0x121920
            else -> color
        }
    }
    fun ridge(sample: (Int) -> Int, offset: Int): Int {
        val color = sample(offset)
        val before = sample(offset - 5)
        val after = sample(offset + 5)
        return (0..16 step 8).maxOf { shift ->
            abs(2 * component(color, shift) - component(before, shift) - component(after, shift))
        }
    }

    val x = COVER_RIGHT + 155
    val y = COVER_BOTTOM + 80
    val horizontal = (COVER_TOP + 25..COVER_BOTTOM - 25).maxOf { row -> ridge({ cover[x, it] }, row) }
    val vertical = (COVER_LEFT + 45..COVER_RIGHT - 20).maxOf { column -> ridge({ cover[it, y] }, column) }
    check(horizontal <= 5 && vertical <= 5) {
        "A narrow color change survived far from the cover: horizontal=$horizontal, vertical=$vertical"
    }
}

private fun verifyCompactCoverDiffusion() {
    val sky = 0xbde6e9
    val sea = 0x10243a
    val image = BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB).apply {
        for (y in 0 until height) for (x in 0 until width) {
            setRGB(x, y, when {
                y < 48 -> sky
                x in 18..38 && y > 92 -> 0xfbe5bb
                else -> sea
            })
        }
    }
    val cover = prepareImmersiveCover(image.toComposeImageBitmap()) {}
    ImmersiveCoverRenderer.makeEffect().use { effect ->
        ImmersiveCoverRenderer(effect, cover).use { renderer ->
            Surface.makeRasterN32Premul(320, 560).use { surface ->
                fun render(left: Float, side: Float): List<Int> {
                    renderer.draw(surface.canvas, 320f, 560f, Rect.makeXYWH(left, 40f, side, side))
                    return surface.makeImageSnapshot().use { image ->
                        Bitmap.makeFromImage(image).use { bitmap ->
                            if (side == 48f) {
                                val x = left.toInt() + 24
                                check(colorDifference(bitmap.getColor(x, 40), sky) < 18)
                                check(colorDifference(bitmap.getColor(x, 88), sea) < 18)
                                check(colorDifference(bitmap.getColor(160, 10), bitmap.getColor(160, 500)) > 55) {
                                    "The small cover lost the contrast between sky and water"
                                }
                            }
                            (16..304 step 32).map { x -> bitmap.getColor(x, 270) }
                        }
                    }
                }
                // A projected ray would move across the lyrics with the thumbnail.
                val left = render(24f, 48f)
                val right = render(248f, 48f)
                check(left.zip(right).all { (a, b) -> colorDifference(a, b) <= 3 }) {
                    "Moving the header cover dragged a band of color through the lyrics"
                }
                var previous = left
                for (side in 50..122 step 2) {
                    val next = render(24f, side.toFloat())
                    check(previous.zip(next).all { (a, b) -> colorDifference(a, b) < 18 }) {
                        "The background jumped while expanding the cover to $side pixels"
                    }
                    previous = next
                }
            }
        }
    }
}

private fun colorDifference(a: Int, b: Int): Int = (0..16 step 8).maxOf { abs(component(a, it) - component(b, it)) }

private fun verifyLocalEvidence() {
    val size = COVER_SAMPLE_SIZE
    val quiet = 42
    val textured = 78
    val source = IntArray(size * size) { index ->
        val x = index % size
        val y = index / size
        val grain = if (y in 62..100) ((x xor y) and 1) * 12 - 6 else 0
        gray(62 + x + grain)
    }
    val atlas = adaptiveCoverEdges(source, BooleanArray(source.size) { true }) {}
    fun read(side: CoverSide, along: Int, channel: Int): Int =
        component(atlas[side.ordinal * size + along], channel)
    check(read(CoverSide.RIGHT, textured, 16) > 150 && read(CoverSide.RIGHT, quiet, 16) == 0)
    check(read(CoverSide.RIGHT, quiet, 8) >= 245) { "Flat regions should actively suppress borrowed grain" }
}

private fun wave(y: Int) = (128 + 53 * sin(y * 2 * PI / 116)).roundToInt()
private fun gray(value: Int) = value.coerceIn(0, 255) * 0x010101

private class CoverFrame(private val values: IntArray) {
    operator fun get(x: Int, y: Int) = values[y * FRAME_WIDTH + x]
    fun grayAt(x: Int, y: Int) = get(x, y) and 255
}

private fun renderExtension(coverTop: Int = COVER_TOP, source: (Int, Int) -> Int): CoverFrame {
    val artwork = BufferedImage(PAINTED_SIDE, PAINTED_SIDE, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until PAINTED_SIDE) for (x in 0 until PAINTED_SIDE) artwork.setRGB(x, y, source(x, y))
    val cover = prepareImmersiveCover(artwork.toComposeImageBitmap()) {}
    val anchor = Rect.makeXYWH(COVER_LEFT.toFloat(), coverTop.toFloat(), PAINTED_SIDE.toFloat(), PAINTED_SIDE.toFloat())
    return ImmersiveCoverRenderer.makeEffect().use { effect ->
        ImmersiveCoverRenderer(effect, cover).use { renderer ->
            Surface.makeRasterN32Premul(FRAME_WIDTH, FRAME_HEIGHT).use { surface ->
                renderer.draw(surface.canvas, FRAME_WIDTH.toFloat(), FRAME_HEIGHT.toFloat(), anchor)
                Bitmap().use { bitmap ->
                    check(bitmap.allocPixels(surface.imageInfo))
                    check(surface.readPixels(bitmap, 0, 0))
                    CoverFrame(IntArray(FRAME_WIDTH * FRAME_HEIGHT) { index ->
                        bitmap.getColor(index % FRAME_WIDTH, index / FRAME_WIDTH)
                    })
                }
            }
        }
    }
}
