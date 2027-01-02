package io.github.gaboron.amllspw.ui

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawTransform
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.unit.IntOffset
import io.github.gaboron.amllspw.diagnostics.AmllLog
import io.github.gaboron.amllspw.hdr.HdrDisplay
import io.github.gaboron.amllspw.hdr.HdrLyricRaster
import io.github.gaboron.amllspw.hdr.HdrOutput
import org.jetbrains.skia.Picture
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.Rect as SkiaRect
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

// A native visual does not inherit Compose's alpha, clipping or popup order.
internal val LocalHdrVisible = compositionLocalOf { true }

/** Keep timing, layout, text masks and transforms shared between the two outputs. */
internal fun DrawScope.drawLyricRow(layer: HdrLyricLayer?, bounds: Rect, em: Float,
    transform: DrawTransform.() -> Unit, content: DrawScope.() -> Unit) {
    if (layer == null || !layer.available) {
        withTransform(transform, content)
        return
    }
    val picture = layer.record(this, size, transform, content)
    layer.add(picture, bounds.top - em, bounds.bottom + em)
    drawContext.canvas.skiaCanvas.drawPicture(picture)
}

internal class HdrLyricLayer(
    private val display: HdrDisplay,
    private val output: HdrOutput,
) : AutoCloseable {
    private val recorder = PictureRecorder()
    private val drawScope = CanvasDrawScope()
    private val rows = ArrayList<Picture>()
    private var top = Float.POSITIVE_INFINITY
    private var bottom = Float.NEGATIVE_INFINITY
    private var raster: HdrLyricRaster? = null
    var available = true
        private set

    fun record(scope: DrawScope, size: Size, transform: DrawTransform.() -> Unit, content: DrawScope.() -> Unit): Picture {
        val canvas = recorder.beginRecording(SkiaRect.makeWH(size.width, size.height))
        drawScope.draw(scope, scope.layoutDirection, canvas.asComposeCanvas(), size) {
            withTransform(transform, content)
        }
        return recorder.finishRecordingAsPicture()
    }

    fun add(picture: Picture, start: Float, end: Float) {
        rows.add(picture)
        top = minOf(top, start)
        bottom = maxOf(bottom, end)
    }

    fun present(origin: IntOffset?, size: Size, options: RenderOptions) = guarded {
        val w = size.width.roundToInt()
        val h = size.height.roundToInt()
        val first = floor(top).toInt().coerceAtLeast(0)
        val last = ceil(bottom).toInt().coerceAtMost(h)
        if (origin == null || w <= 0 || last <= first) {
            output.hide()
            return@guarded
        }
        // Bucket strip heights so a spring or a wrapped duet doesn't resize the swap chain every frame.
        val height = minOf(h, (last - first + 127) / 128 * 128)
        val offset = first.coerceAtMost(h - height)
        if (w.toLong() * height > 4_194_304L) {
            output.hide()
            return@guarded
        }
        var strip = raster
        if (strip == null || strip.width != w || strip.height != height) {
            strip?.close()
            raster = null
            strip = HdrLyricRaster(w, height)
            raster = strip
        }
        // Apply peak white only in the HDR pass. Unsung words and an SDR fallback
        // keep the original color even when a driver fails during presentation.
        strip.draw(offset, size.height, display.lyricLevel(options.brightHdrLyrics), { canvas ->
            rows.forEach { canvas.drawPicture(it) }
        }, whiteInk = options.brightHdrLyrics && !options.rainbowLyrics) { pixels ->
            output.present(origin.x, origin.y + offset, pixels)
        }
    }

    fun hide() = guarded { output.hide() }

    private inline fun guarded(block: () -> Unit) {
        if (!available) return
        try {
            block()
        } catch (failure: Throwable) {
            AmllLog.warn("HDR 歌词输出中断，已恢复普通显示", failure)
            close()
        } finally {
            clearRows()
        }
    }

    private fun clearRows() {
        rows.forEach { it.close() }
        rows.clear()
        top = Float.POSITIVE_INFINITY
        bottom = Float.NEGATIVE_INFINITY
    }

    override fun close() {
        if (!available) return
        available = false
        clearRows()
        recorder.close()
        raster?.close()
        runCatching { output.close() }.onFailure { AmllLog.warn("HDR 输出释放失败", it) }
    }
}
