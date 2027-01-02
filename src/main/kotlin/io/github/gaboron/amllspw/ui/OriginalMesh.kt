// SPDX-License-Identifier: AGPL-3.0-only
// Bicubic Hermite mesh and cover prefilter ported from AMLL core/bg-render/mesh-renderer
// and img.ts (4d8e027), SteveXMH and AMLL contributors.
package io.github.gaboron.amllspw.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.*
import kotlin.math.*
import kotlin.random.Random

private data class Knot(val x: Float, val y: Float, val ux: Float, val uy: Float, val vx: Float, val vy: Float)

private fun knot(fields: List<Float>, step: Float): Knot {
    val u = (fields.getOrElse(2) { 0f } * PI / 180).toFloat()
    val v = (fields.getOrElse(3) { 0f } * PI / 180).toFloat()
    val du = step * fields.getOrElse(4) { 1f }
    val dv = step * fields.getOrElse(5) { 1f }
    return Knot(fields[0], fields[1], cos(u) * du, sin(u) * du, -sin(v) * dv, cos(v) * dv)
}

private val presets by lazy {
    val stream = checkNotNull(OriginalMesh::class.java.getResourceAsStream("/player/mesh-presets.txt"))
    stream.bufferedReader().use { it.readText() }.trim().split(Regex("\\r?\\n\\r?\\n")).map { grid ->
        val rows = grid.lines()
        val step = 2f / (sqrt(rows.size.toFloat()) - 1)
        rows.map { knot(it.split(' ').map(String::toFloat), step) }
    }
}

// All interior samples of the 6×6 grid lie in the first unit square.
private fun smoothNoise(u: Double, v: Double): Double {
    fun noise(i: Int, j: Int): Double {
        val n = sin(i * 12.9898 + j * 78.233) * 43758.5453
        return n - floor(n)
    }
    val x = u * u * (3 - 2 * u)
    val y = v * v * (3 - 2 * v)
    return (noise(0, 0) * (1 - x) + noise(1, 0) * x) * (1 - y) +
        (noise(0, 1) * (1 - x) + noise(1, 1) * x) * y
}

/** cp-generate.ts samples the noise normal and smooths every parameter before evaluating tangents. */
private fun generatedGrid(random: Random): List<Knot> {
    fun range(min: Float, max: Float) = min + (max - min) * random.nextFloat()
    val variation = range(.4f, .6f) * .4f
    val normal = range(.3f, .6f)
    val iterations = random.nextInt(3, 5)
    var factor = range(.2f, .3f)
    val modifier = range(-.1f, -.05f)
    fun border(i: Int) = i % 6 !in 1..4 || i / 6 !in 1..4
    var grid = List(36) { i ->
        val u = (i % 6) / 5.0
        val v = (i / 6) / 5.0
        val x = (2 * u - 1).toFloat()
        val y = (2 * v - 1).toFloat()
        if (border(i)) listOf(x, y, 0f, 0f, 1f, 1f) else {
            val nx = smoothNoise(u + .001, v) - smoothNoise(u - .001, v)
            val ny = smoothNoise(u, v + .001) - smoothNoise(u, v - .001)
            val distance = minOf(u, v, 1 - u, 1 - v)
            val shift = .8 * normal * distance * distance * (3 - 2 * distance) / hypot(nx, ny).coerceAtLeast(1e-12)
            listOf(x + range(-variation, variation) + (nx * shift).toFloat(),
                y + range(-variation, variation) + (ny * shift).toFloat(), range(-60f, 60f), range(-60f, 60f),
                range(.8f, 1.2f), range(.8f, 1.2f))
        }
    }
    repeat(iterations) {
        grid = grid.mapIndexed { i, point ->
            if (border(i)) point else List(6) { k ->
                var sum = 0f
                for (dy in -1..1) for (dx in -1..1)
                    sum += grid[i + dy * 6 + dx][k] * (2 - abs(dy)) * (2 - abs(dx))
                point[k] * (1 - factor) + sum * factor / 16
            }
        }
        factor = (factor + modifier).coerceIn(0f, 1f)
    }
    return grid.map { knot(it, .4f) }
}

private fun basis(t: Float) = floatArrayOf(
    (1 + 2 * t) * (1 - t) * (1 - t), t * t * (3 - 2 * t), t * (1 - t) * (1 - t), t * t * (t - 1))

/** Subdivide once per cover. Coordinates stay normalized across viewport resizes. */
internal class OriginalMesh(seed: Int) {
    private val positions: FloatArray
    private val coordinates: FloatArray
    private val indices: ShortArray

    init {
        val random = Random(seed)
        val grid = if (random.nextFloat() > .8f) generatedGrid(random) else presets.random(random)
        val cells = sqrt(grid.size.toFloat()).toInt() - 1
        val steps = 49 // 50 samples per cell, shared edge vertices.
        val n = cells * steps + 1
        require(n * n <= 65536) // Skia uses unsigned 16-bit indices.
        positions = FloatArray(n * n * 2)
        coordinates = FloatArray(n * n * 2)
        indices = ShortArray((n - 1) * (n - 1) * 6)
        val basis = Array(steps + 1) { basis(it.toFloat() / steps) }
        var offset = 0
        for (y in 0 until n) for (x in 0 until n) {
            val cellX = min(x / steps, cells - 1)
            val cellY = min(y / steps, cells - 1)
            val u = basis[x - cellX * steps]
            val v = basis[y - cellY * steps]
            val i = y * n + x
            var px = 0f
            var py = 0f
            for (b in 0..1) for (a in 0..1) {
                val p = grid[(cellY + b) * (cells + 1) + cellX + a]
                px += u[a] * v[b] * p.x + u[a + 2] * v[b] * p.ux + u[a] * v[b + 2] * p.vx
                py += u[a] * v[b] * p.y + u[a + 2] * v[b] * p.uy + u[a] * v[b + 2] * p.vy
            }
            positions[2 * i] = px
            positions[2 * i + 1] = -py
            coordinates[2 * i] = x.toFloat() / (n - 1)
            coordinates[2 * i + 1] = 1f - y.toFloat() / (n - 1)
            if (x < n - 1 && y < n - 1) {
                indices[offset++] = i.toShort()
                indices[offset++] = (i + 1).toShort()
                indices[offset++] = (i + n).toShort()
                indices[offset++] = (i + n).toShort()
                indices[offset++] = (i + 1).toShort()
                indices[offset++] = (i + n + 1).toShort()
            }
        }
    }

    fun draw(canvas: Canvas, width: Float, height: Float, paint: Paint) {
        canvas.save()
        try {
            val radius = max(width, height) * .5f
            canvas.translate(width / 2, height / 2)
            canvas.scale(radius, radius)
            canvas.drawVertices(VertexMode.TRIANGLES, positions, null, coordinates, indices, BlendMode.MODULATE, paint)
        } finally { canvas.restore() }
    }
}

/** 32px image, contrast → saturation → contrast → brightness, then four radius-two box passes. */
internal fun originalTexture(art: ImageBitmap): ImageBitmap {
    val edge = 32
    val bounds = Rect.makeWH(edge.toFloat(), edge.toFloat())
    return Surface.makeRasterN32Premul(edge, edge).use { surface ->
        Image.makeFromBitmap(art.asSkiaBitmap()).use {
            surface.canvas.drawImageRect(it, Rect.makeWH(it.width.toFloat(), it.height.toFloat()), bounds,
                SamplingMode.LINEAR, null, true)
        }
        val pixels = FloatArray(edge * edge * 3)
        val readInfo = ImageInfo(edge, edge, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL)
        val raw = Bitmap().use { bmp ->
            check(bmp.allocPixels(readInfo))
            check(surface.readPixels(bmp, 0, 0))
            checkNotNull(bmp.readPixels(readInfo, edge * 4, 0, 0))
        }
        for (i in 0 until edge * edge) {
            val off = i * 4
            val b0 = ((raw[off].toInt() and 255) - 128) * .4f + 128
            val g0 = ((raw[off + 1].toInt() and 255) - 128) * .4f + 128
            val r0 = ((raw[off + 2].toInt() and 255) - 128) * .4f + 128
            val gray = r0 * .3f + g0 * .59f + b0 * .11f
            pixels[i * 3] = (((r0 * 3 - gray * 2 - 128) * 1.7f + 128) * .75f).roundToInt().coerceIn(0, 255).toFloat()
            pixels[i * 3 + 1] = (((g0 * 3 - gray * 2 - 128) * 1.7f + 128) * .75f).roundToInt().coerceIn(0, 255).toFloat()
            pixels[i * 3 + 2] = (((b0 * 3 - gray * 2 - 128) * 1.7f + 128) * .75f).roundToInt().coerceIn(0, 255).toFloat()
        }
        val temp = FloatArray(pixels.size)
        repeat(4) {
            for (y in 0 until edge) {
                val rowBase = y * edge * 3
                for (x in 0 until edge) {
                    val dst = rowBase + x * 3
                    var sr = 0f; var sg = 0f; var sb = 0f
                    for (j in -2..2) {
                        val sx = (x + j).coerceIn(0, edge - 1)
                        val src = rowBase + sx * 3
                        sr += pixels[src]; sg += pixels[src + 1]; sb += pixels[src + 2]
                    }
                    temp[dst] = sr; temp[dst + 1] = sg; temp[dst + 2] = sb
                }
            }
            for (y in 0 until edge) {
                val rowBase = y * edge * 3
                for (x in 0 until edge) {
                    val dst = rowBase + x * 3
                    var sr = 0f; var sg = 0f; var sb = 0f
                    for (j in -2..2) {
                        val sy = (y + j).coerceIn(0, edge - 1)
                        val src = (sy * edge + x) * 3
                        sr += temp[src]; sg += temp[src + 1]; sb += temp[src + 2]
                    }
                    pixels[dst] = (sr / 25).roundToInt().toFloat()
                    pixels[dst + 1] = (sg / 25).roundToInt().toFloat()
                    pixels[dst + 2] = (sb / 25).roundToInt().toFloat()
                }
            }
        }
        val outBytes = ByteArray(edge * edge * 4)
        for (i in 0 until edge * edge) {
            val off = i * 4
            outBytes[off] = pixels[i * 3 + 2].toInt().toByte()
            outBytes[off + 1] = pixels[i * 3 + 1].toInt().toByte()
            outBytes[off + 2] = pixels[i * 3].toInt().toByte()
            outBytes[off + 3] = 0xff.toByte()
        }
        val outInfo = ImageInfo(edge, edge, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
        Image.makeRaster(outInfo, outBytes, edge * 4).use { it.toComposeImageBitmap() }
    }
}
