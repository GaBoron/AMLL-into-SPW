package io.github.gaboron.amllspw.cover

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt

internal const val COVER_SAMPLE_SIZE = 128
internal const val COVER_PLATE_SIZE = COVER_SAMPLE_SIZE * 3
internal const val COVER_SURROUND_SIZE = 96
private const val CELL = 8
private const val GRID = COVER_PLATE_SIZE / CELL
private const val FIRST = COVER_SAMPLE_SIZE / CELL
private const val LAST = FIRST * 2

internal data class CoverCorners(val topLeft: Int, val topRight: Int, val bottomLeft: Int, val bottomRight: Int)

/** Harmonic continuation carries broad color in two dimensions beyond local contour support. */
internal class CoverColorField(source: IntArray, edgeBackground: BooleanArray? = null) {
    private val red = FloatArray(GRID * GRID)
    private val green = FloatArray(GRID * GRID)
    private val blue = FloatArray(GRID * GRID)

    init {
        val r = IntArray(CELL * CELL)
        val g = IntArray(CELL * CELL)
        val b = IntArray(CELL * CELL)
        val backdropR = IntArray(CELL * CELL)
        val backdropG = IntArray(CELL * CELL)
        val backdropB = IntArray(CELL * CELL)
        for (y in FIRST until LAST) for (x in FIRST until LAST) {
            val index = y * GRID + x
            val outerCell = minOf(x - FIRST, y - FIRST, LAST - 1 - x, LAST - 1 - y) == 0
            var backdropCount = 0
            for (dy in 0 until CELL) for (dx in 0 until CELL) {
                val sourceIndex = ((y - FIRST) * CELL + dy) * COVER_SAMPLE_SIZE + (x - FIRST) * CELL + dx
                val pixel = source[sourceIndex]
                val sample = dy * CELL + dx
                r[sample] = component(pixel, 16)
                g[sample] = component(pixel, 8)
                b[sample] = component(pixel, 0)
                if (outerCell && edgeBackground?.get(sourceIndex) == true) {
                    backdropR[backdropCount] = r[sample]
                    backdropG[backdropCount] = g[sample]
                    backdropB[backdropCount] = b[sample]
                    backdropCount++
                }
            }
            // Where a tile contains enough connected backdrop, use it to keep nearby
            // lettering, highlights or a clipped subject from bleeding into the color field.
            val weight = ((backdropCount - 9) / 17f).coerceIn(0f, 1f)
            fun tone(all: IntArray, backdrop: IntArray): Float {
                val typical = representativeColor(all, all.size)
                if (weight <= 0f) return typical
                return typical + (representativeColor(backdrop, backdropCount) - typical) * weight
            }
            red[index] = tone(r, backdropR)
            green[index] = tone(g, backdropG)
            blue[index] = tone(b, backdropB)
        }
        for (channel in listOf(red, green, blue)) {
            if (edgeBackground != null) smoothPerimeter(channel)
            solve(channel)
        }
    }

    fun pixels(): IntArray = IntArray(GRID * GRID) { index ->
        pack(red[index].toInt(), green[index].toInt(), blue[index].toInt())
    }

    private val perimeter by lazy(LazyThreadSafetyMode.NONE) {
        buildList {
            for (y in FIRST until LAST) for (x in FIRST until LAST) {
                if (x != FIRST && x != LAST - 1 && y != FIRST && y != LAST - 1) continue
                val at = y * GRID + x
                val support = colorSupport(x, y, at)
                add(EdgeColor(coverCoordinate(x, GRID), coverCoordinate(y, GRID), red[at], green[at], blue[at], support))
            }
        }
    }

    /** Overlapping neighborhoods keep small edge markings from coloring an entire corner of the page. */
    fun compactCorners(profile: CoverBackdropProfile): CoverCorners {
        fun average(x: Float, y: Float): Int {
            var sum = 0f
            var r = 0f
            var g = 0f
            var b = 0f
            for (sample in perimeter) {
                val dx = sample.x - x
                val dy = sample.y - y
                val weight = exp(-5f * (dx * dx + dy * dy)) * (.15f + sample.support)
                sum += weight
                r += sample.red * weight
                g += sample.green * weight
                b += sample.blue * weight
            }
            val color = pack((r / sum).roundToInt(), (g / sum).roundToInt(), (b / sum).roundToInt())
            return profile.blendGround(color)
        }
        return CoverCorners(average(-.5f, -.4f), average(.5f, -.4f), average(-.5f, .4f), average(.5f, .4f))
    }

    /**
     * Spread the robust perimeter samples in two dimensions. The kernel widens
     * with distance so nearby colors join smoothly across the corners and fine
     * edge markings cannot keep the same width across the background.
     */
    fun surroundPixels(checkCancellation: () -> Unit): IntArray {
        val perimeter = this.perimeter
        val size = COVER_SURROUND_SIZE
        val result = IntArray(size * size)
        val cellWidth = COVER_PLATE_SIZE / size.toFloat()
        for (y in 0 until size) {
            checkCancellation()
            val py = coverCoordinate(y, size)
            for (x in 0 until size) {
                val px = coverCoordinate(x, size)
                val distance = hypot(maxOf(abs(px) - .5f, 0f), maxOf(abs(py) - .5f, 0f))
                val blend = edgeRamp(.06f, .34f, distance)
                val near = if (blend < 1f) color(((x + .5f) * cellWidth).toInt(), ((y + .5f) * cellWidth).toInt()) else 0
                result[y * size + x] = if (blend == 0f) near else diffuse(perimeter, px, py, distance, near, blend)
            }
        }
        return result
    }

    private fun colorSupport(x: Int, y: Int, at: Int): Float {
        var support = 0f
        var count = 0
        for (row in maxOf(FIRST, y - 2)..minOf(LAST - 1, y + 2)) {
            for (column in maxOf(FIRST, x - 2)..minOf(LAST - 1, x + 2)) {
                val neighbor = row * GRID + column
                val difference = maxOf(abs(red[at] - red[neighbor]), abs(green[at] - green[neighbor]),
                    abs(blue[at] - blue[neighbor]))
                support += 1f - edgeRamp(12f, 50f, difference)
                count++
            }
        }
        return support / count
    }

    private fun diffuse(perimeter: List<EdgeColor>, x: Float, y: Float, distance: Float, near: Int, blend: Float): Int {
        val spread = edgeRamp(.12f, 1.02f, distance)
        val radius = .108f + .21f * spread
        val preference = edgeRamp(.10f, .65f, distance)
        val scale = -.5f / (radius * radius)
        var sum = 0f
        var r = 0f
        var g = 0f
        var b = 0f
        for (sample in perimeter) {
            val dx = x - sample.x
            val dy = y - sample.y
            // Subtract the common distance to the cover before exponentiating.
            // An edge tone backed by a wider area carries farther than a
            // thin high-contrast detail that just happens to reach the crop.
            val evidence = .42f + 1.26f * sample.support
            val weight = exp((dx * dx + dy * dy - distance * distance) * scale) *
                (1f + (evidence - 1f) * preference)
            r += sample.red * weight
            g += sample.green * weight
            b += sample.blue * weight
            sum += weight
        }
        fun channel(total: Float, shift: Int): Int {
            val local = component(near, shift)
            return (local + (total / sum - local) * blend).roundToInt().coerceIn(0, 255)
        }
        return pack(channel(r, 16), channel(g, 8), channel(b, 0))
    }

    private data class EdgeColor(val x: Float, val y: Float, val red: Float, val green: Float, val blue: Float,
        val support: Float)

    private fun coverCoordinate(pixel: Int, size: Int): Float = 3f * ((pixel + .5f) / size - .5f)

    private fun edgeRamp(start: Float, end: Float, distance: Float): Float {
        val t = ((distance - start) / (end - start)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun representativeColor(samples: IntArray, count: Int): Float {
        samples.sort(0, count)
        val trim = count / 4
        var total = 0
        for (i in trim until count - trim) total += samples[i]
        return total.toFloat() / (count - trim * 2)
    }

    private fun smoothPerimeter(colors: FloatArray) {
        val source = colors.copyOf()
        for (y in FIRST until LAST) for (x in FIRST until LAST) {
            if (x != FIRST && x != LAST - 1 && y != FIRST && y != LAST - 1) continue
            var sum = 0f
            var weight = 0f
            for (dy in -1..1) for (dx in -1..1) {
                val column = (x + dx).coerceIn(FIRST, LAST - 1)
                val row = (y + dy).coerceIn(FIRST, LAST - 1)
                if (column != FIRST && column != LAST - 1 && row != FIRST && row != LAST - 1) continue
                val tap = if (dx == 0 && dy == 0) 4f else 1f
                sum += source[row * GRID + column] * tap
                weight += tap
            }
            // Filter along the perimeter without pulling a different interior color over the edge.
            colors[y * GRID + x] = sum / weight
        }
    }

    private fun solve(colors: FloatArray) {
        for (y in 0 until GRID) for (x in 0 until GRID) {
            if (x in FIRST until LAST && y in FIRST until LAST) continue
            colors[y * GRID + x] = colors[y.coerceIn(FIRST, LAST - 1) * GRID + x.coerceIn(FIRST, LAST - 1)]
        }
        // Gauss–Seidel relaxation on a small grid with no color flux across the viewport edges.
        repeat(160) {
            for (y in 0 until GRID) for (x in 0 until GRID) {
                if (x in FIRST until LAST && y in FIRST until LAST) continue
                val index = y * GRID + x
                val left = if (x > 0) index - 1 else index
                val right = if (x < GRID - 1) index + 1 else index
                val up = if (y > 0) index - GRID else index
                val down = if (y < GRID - 1) index + GRID else index
                colors[index] += ((colors[left] + colors[right] + colors[up] + colors[down]) * .25f - colors[index]) * 1.65f
            }
        }
    }

    fun color(x: Int, y: Int): Int {
        val fx = ((x + .5f) / CELL - .5f).coerceIn(0f, (GRID - 1).toFloat())
        val fy = ((y + .5f) / CELL - .5f).coerceIn(0f, (GRID - 1).toFloat())
        val ix = fx.toInt()
        val iy = fy.toInt()
        val topLeft = iy * GRID + ix
        val bottomLeft = minOf(iy + 1, GRID - 1) * GRID + ix
        val right = if (ix < GRID - 1) 1 else 0
        fun sample(channel: FloatArray): Int {
            val top = channel[topLeft] + (channel[topLeft + right] - channel[topLeft]) * (fx - ix)
            val bottom = channel[bottomLeft] + (channel[bottomLeft + right] - channel[bottomLeft]) * (fx - ix)
            return (top + (bottom - top) * (fy - iy) + .5f).toInt().coerceIn(0, 255)
        }
        return pack(sample(red), sample(green), sample(blue))
    }

    private fun pack(r: Int, g: Int, b: Int): Int = (0xff shl 24) or (r shl 16) or (g shl 8) or b
}

internal fun component(color: Int, shift: Int): Int = (color ushr shift) and 255
