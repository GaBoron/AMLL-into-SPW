package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntRect
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.sqrt

internal const val FLOW_FIELD_SIZE = 48
private const val SIZE = FLOW_FIELD_SIZE
private const val CELLS = SIZE * SIZE
private const val INPUT_CAPACITY = 12
private const val FIELD_INTERVAL = 1f / 90f
private const val SETTLE_TIME = 2.45f
private const val BRUSH_RADIUS = 3.1f
private const val MAX_SPEED = 45f

/** The mouse injects momentum. The wake travels with the velocity field and diffuses across it. */
internal class ArtworkFlowFluid {
    private class Field {
        val x = FloatArray(CELLS)
        val y = FloatArray(CELLS)
        var coverage = FloatArray(CELLS)

        fun clear() {
            x.fill(0f)
            y.fill(0f)
            coverage.fill(0f)
        }
    }

    private var field = Field()
    private var staging = Field()
    private val pressure = FloatArray(CELLS)
    private val divergence = FloatArray(CELLS)
    private val input = FloatArray(INPUT_CAPACITY * 4)
    private var activeRegion = IntRect.Zero
    private var inputCount = 0
    private var elapsed = 0f
    private var idle = 0f
    val pixels = ByteArray(CELLS * 4).apply {
        for (offset in indices step 4) {
            this[offset] = 128.toByte()
            this[offset + 1] = 128.toByte()
            this[offset + 3] = -1
        }
    }
    val bounds = FloatArray(4)
    var revision = 0L
        private set
    var visible = false
        private set

    fun move(from: Offset, to: Offset) {
        if (from == to) return
        val at = inputCount.coerceAtMost(INPUT_CAPACITY - 1) * 4
        if (inputCount < INPUT_CAPACITY) {
            input[at] = from.x
            input[at + 1] = from.y
            inputCount++
        }
        input[at + 2] = to.x
        input[at + 3] = to.y
    }

    fun advance(seconds: Float) {
        if (inputCount == 0 && !visible) return
        idle = if (inputCount > 0) 0f else idle + seconds
        if (idle >= SETTLE_TIME) {
            field.clear()
            staging.clear()
            visible = false
            activeRegion = IntRect.Zero
            elapsed = 0f
            return
        }
        elapsed += seconds
        if (elapsed < FIELD_INTERVAL) return
        val step = elapsed.coerceAtMost(.04f)
        elapsed = 0f
        val area = workingRegion()
        advect(step, area)
        for (index in 0 until inputCount) {
            val at = index * 4
            inject(input[at], input[at + 1], input[at + 2], input[at + 3])
        }
        inputCount = 0
        project(area)
        diffuseWake(step, area)
        publish(area)
    }

    private fun workingRegion(): IntRect {
        var left = if (visible) activeRegion.left else SIZE
        var top = if (visible) activeRegion.top else SIZE
        var right = if (visible) activeRegion.right else 0
        var bottom = if (visible) activeRegion.bottom else 0
        for (index in 0 until inputCount) {
            val at = index * 4
            val ax = ((input[at] + .5f) * SIZE).toInt()
            val ay = ((input[at + 1] + .5f) * SIZE).toInt()
            val bx = ((input[at + 2] + .5f) * SIZE).toInt()
            val by = ((input[at + 3] + .5f) * SIZE).toInt()
            left = minOf(left, ax, bx)
            top = minOf(top, ay, by)
            right = maxOf(right, ax + 1, bx + 1)
            bottom = maxOf(bottom, ay + 1, by + 1)
        }
        // Leave room for the input brush, backtrace, diffusion and pressure gradient.
        return IntRect((left - 5).coerceIn(1, SIZE - 1), (top - 5).coerceIn(1, SIZE - 1),
            (right + 5).coerceIn(1, SIZE - 1), (bottom + 5).coerceIn(1, SIZE - 1))
    }

    private fun inject(fromX: Float, fromY: Float, toX: Float, toY: Float) {
        val startX = (fromX + .5f) * SIZE - .5f
        val startY = (fromY + .5f) * SIZE - .5f
        val dx = (toX - fromX) * SIZE
        val dy = (toY - fromY) * SIZE
        val distance = sqrt(dx * dx + dy * dy)
        val stamps = ceil(distance / 1.25f).toInt().coerceIn(1, 24)
        val kickX = (dx * 17f / stamps).coerceIn(-24f, 24f)
        val kickY = (dy * 17f / stamps).coerceIn(-24f, 24f)
        val wake = (distance * .19f / stamps).coerceAtMost(.29f)
        for (piece in 0 until stamps) {
            val t = (piece + .5f) / stamps
            val cx = startX + dx * t
            val cy = startY + dy * t
            val firstX = (cx - BRUSH_RADIUS).toInt().coerceAtLeast(1)
            val lastX = ceil(cx + BRUSH_RADIUS).toInt().coerceAtMost(SIZE - 2)
            val firstY = (cy - BRUSH_RADIUS).toInt().coerceAtLeast(1)
            val lastY = ceil(cy + BRUSH_RADIUS).toInt().coerceAtMost(SIZE - 2)
            for (y in firstY..lastY) for (x in firstX..lastX) {
                val rx = (x - cx) / BRUSH_RADIUS
                val ry = (y - cy) / BRUSH_RADIUS
                val falloff = 1f - rx * rx - ry * ry
                if (falloff <= 0f) continue
                val weight = falloff * falloff
                val at = y * SIZE + x
                field.x[at] = (field.x[at] + kickX * weight).coerceIn(-MAX_SPEED, MAX_SPEED)
                field.y[at] = (field.y[at] + kickY * weight).coerceIn(-MAX_SPEED, MAX_SPEED)
                field.coverage[at] += (1f - field.coverage[at]) * wake * weight
            }
        }
    }

    /** Backtrace each cell along its velocity and bilinearly transport all three channels. */
    private fun advect(seconds: Float, area: IntRect) {
        val keepVelocity = exp(-seconds / .64f)
        val keepWake = exp(-seconds / .80f)
        val source = field
        val target = staging
        target.clear()
        for (y in area.top until area.bottom) for (x in area.left until area.right) {
            val at = y * SIZE + x
            val sx = (x - source.x[at] * seconds).coerceIn(.5f, SIZE - 1.5f)
            val sy = (y - source.y[at] * seconds).coerceIn(.5f, SIZE - 1.5f)
            val left = sx.toInt()
            val top = sy.toInt()
            val fx = sx - left
            val fy = sy - top
            val start = top * SIZE + left
            target.x[at] = sample(source.x, start, fx, fy) * keepVelocity
            target.y[at] = sample(source.y, start, fx, fy) * keepVelocity
            target.coverage[at] = sample(source.coverage, start, fx, fy) * keepWake
        }
        field = target
        staging = source
    }

    /** Diffuse the wake across its edges even after the mouse stops injecting momentum. */
    private fun diffuseWake(seconds: Float, area: IntRect) {
        val source = field.coverage
        val target = staging.coverage
        target.fill(0f)
        // An explicit four-neighbor diffusion step stays stable below one quarter.
        val diffusion = (seconds * 9f).coerceAtMost(.24f)
        for (y in area.top until area.bottom) for (x in area.left until area.right) {
            val at = y * SIZE + x
            val center = source[at]
            val neighbors = source[at - 1] + source[at + 1] + source[at - SIZE] + source[at + SIZE]
            target[at] = center * (1f - 4f * diffusion) + neighbors * diffusion
        }
        field.coverage = target
        staging.coverage = source
    }

    private fun sample(values: FloatArray, at: Int, x: Float, y: Float): Float {
        val upper = values[at] + (values[at + 1] - values[at]) * x
        val lower = values[at + SIZE] + (values[at + SIZE + 1] - values[at + SIZE]) * x
        return upper + (lower - upper) * y
    }

    /** A few Gauss–Seidel pressure sweeps make the displaced fluid go around the cursor. */
    private fun project(area: IntRect) {
        val vx = field.x
        val vy = field.y
        for (y in area.top until area.bottom) for (x in area.left until area.right) {
            val at = y * SIZE + x
            divergence[at] = .5f * (vx[at + 1] - vx[at - 1] + vy[at + SIZE] - vy[at - SIZE])
        }
        pressure.fill(0f)
        repeat(5) {
            for (y in area.top until area.bottom) for (x in area.left until area.right) {
                val at = y * SIZE + x
                val value = .25f * (pressure[at - 1] + pressure[at + 1] + pressure[at - SIZE] +
                    pressure[at + SIZE] - divergence[at])
                pressure[at] += 1.45f * (value - pressure[at])
            }
        }
        for (y in area.top until area.bottom) for (x in area.left until area.right) {
            val at = y * SIZE + x
            vx[at] -= .5f * (pressure[at + 1] - pressure[at - 1])
            vy[at] -= .5f * (pressure[at + SIZE] - pressure[at - SIZE])
        }
    }

    private fun publish(area: IntRect) {
        val remaining = ((SETTLE_TIME - idle) / .8f).coerceIn(0f, 1f)
        val fade = remaining * remaining * (3f - 2f * remaining)
        var minX = SIZE
        var minY = SIZE
        var maxX = -1
        var maxY = -1
        // Clear pixels that were included last time before packing the current area.
        val firstRow = (if (visible) minOf(area.top, activeRegion.top) else area.top) - 1
        val lastRow = if (visible) maxOf(area.bottom, activeRegion.bottom) else area.bottom
        val firstColumn = (if (visible) minOf(area.left, activeRegion.left) else area.left) - 1
        val lastColumn = if (visible) maxOf(area.right, activeRegion.right) else area.right
        for (y in firstRow..lastRow) for (x in firstColumn..lastColumn) {
            val at = y * SIZE + x
            val coverage = field.coverage[at]
            // The decreasing wake density deflects nearby color outward as it spreads.
            val outwardX = if (coverage > 0f) (field.coverage[at - 1] - field.coverage[at + 1]) * 27f else 0f
            val outwardY = if (coverage > 0f) (field.coverage[at - SIZE] - field.coverage[at + SIZE]) * 27f else 0f
            val dx = (field.x[at] + outwardX) * fade
            val dy = (field.y[at] + outwardY) * fade
            val wake = coverage * fade
            if (abs(dx) > .30f || abs(dy) > .30f || wake > .004f) {
                minX = minOf(minX, x)
                minY = minOf(minY, y)
                maxX = maxOf(maxX, x)
                maxY = maxOf(maxY, y)
            }
            val offset = at * 4
            pixels[offset] = (128 + (dx * 2.5f).toInt().coerceIn(-126, 126)).toByte()
            pixels[offset + 1] = (128 + (dy * 2.5f).toInt().coerceIn(-126, 126)).toByte()
            pixels[offset + 2] = (wake * 255f).toInt().toByte()
            pixels[offset + 3] = -1
        }
        if (maxX < 0) {
            field.clear()
            staging.clear()
            visible = false
            activeRegion = IntRect.Zero
            return
        }
        // Include the bilinear sampling footprint around the affected cells.
        bounds[0] = (minX - 1f) / SIZE - .5f
        bounds[1] = (minY - 1f) / SIZE - .5f
        bounds[2] = (maxX + 2f) / SIZE - .5f
        bounds[3] = (maxY + 2f) / SIZE - .5f
        activeRegion = IntRect(minX, minY, maxX + 1, maxY + 1)
        visible = true
        revision++
    }
}
