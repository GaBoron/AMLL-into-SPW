package io.github.gaboron.amllspw.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.graphics.skiaCanvas
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Rect as SkiaRect
import kotlin.math.roundToInt

/** Stable text masks move continuously with the source word instead of re-hinting each frame. */
internal class LyricRubyPainter : AutoCloseable {
    private val atlas = GlyphAtlas(256)
    private val tintedMask = TintedMask()
    private var closed = false

    fun DrawScope.paintRuby(layout: LineLayout, timeMs: Long, highlight: Float, options: RenderOptions, tint: Color,
        adaptiveInk: Boolean) {
        val paint = tintedMask.tinted(tint)
        val hasWordTiming = layout.line.hasWordTiming
        val fadeWidth = options.fadePixels(layout.emPx)
        val halfFade = fadeWidth * .5f
        val native = drawContext.canvas.skiaCanvas
        for (run in layout.rubyRuns) {
            val progress = if (hasWordTiming) run.motion.progress(timeMs) else 1f
            val lift = if (options.effectiveScale)
                run.motion.floatLift(timeMs) * layout.emPx * highlight else 0f
            translate(top = -lift) {
                val texture = atlas.get(run.text, layout.emPx * .5f, this)
                val pad = texture.padding
                val target = SkiaRect.makeLTRB(run.offset.x - pad, run.offset.y - pad,
                    run.offset.x + run.text.size.width + pad, run.offset.y + run.text.size.height + pad)
                val source = texture.source
                fun draw(alpha: Float) {
                    paint.alpha = (alpha.coerceIn(0f, 1f) * 255).roundToInt()
                    native.drawImageRect(texture.image, source, target, SamplingMode.LINEAR, paint, true)
                }
                if (!hasWordTiming || highlight <= .001f) {
                    draw(if (adaptiveInk) .33f + .67f * highlight else .2f + .8f * highlight)
                } else {
                    draw(if (adaptiveInk) immersiveUnsungOpacity(highlight) else .2f + .2f * highlight)
                    if (progress > 0 && highlight > 0) {
                        if (progress >= .999f) draw(highlight)
                        else {
                            val edge = run.maskLeft + (run.maskRight - run.maskLeft) * progress
                            native.saveLayer(target, null)
                            try {
                                draw(highlight)
                                drawRect(Brush.horizontalGradient(listOf(tint, tint.copy(alpha = 0f)),
                                    edge - halfFade, edge + halfFade), Offset(target.left, target.top),
                                    Size(target.width, target.height), blendMode = androidx.compose.ui.graphics.BlendMode.SrcIn)
                            } finally { native.restore() }
                        }
                    }
                }
            }
        }
    }

    fun DrawScope.paintUpper(text: TextLayoutResult, emPx: Float, highlight: Float, tint: Color, adaptiveInk: Boolean) {
        val paint = tintedMask.tinted(tint)
        val texture = atlas.get(text, emPx * .5f, this)
        val pad = texture.padding
        val target = SkiaRect.makeLTRB(-pad, -pad, text.size.width + pad, text.size.height + pad)
        val alpha = if (adaptiveInk) .48f + .52f * highlight else .3f + .35f * highlight
        paint.alpha = (alpha.coerceIn(0f, 1f) * 255).roundToInt()
        drawContext.canvas.skiaCanvas.drawImageRect(texture.image, texture.source, target, SamplingMode.LINEAR, paint, true)
    }

    fun clear() = atlas.clear()
    override fun close() {
        if (closed) return
        closed = true; atlas.close(); tintedMask.close()
    }
}
