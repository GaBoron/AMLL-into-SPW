package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.text.*
import io.github.gaboron.amllspw.timeline.WordAnimation
import org.jetbrains.skia.Rect as SkiaRect

internal fun immersiveUnsungOpacity(highlight: Float) = .33f + .15f * highlight

internal class LyricLinePainter(private val measurer: TextMeasurer) : AutoCloseable {
    private var closed = false
    private val textBlur = LyricTextBlur()
    private val words = WordHighlightPainter()
    private val ruby = LyricRubyPainter()
    private var rainbow: RainbowLyrics? = null

    fun beginFrame(rainbowLyrics: Boolean, dt: Float) {
        textBlur.beginFrame()
        if (rainbowLyrics) {
            val effect = rainbow ?: RainbowLyrics().also { rainbow = it }
            effect.advance(dt)
        } else if (rainbow != null) {
            rainbow?.close()
            rainbow = null
        }
    }

    fun DrawScope.paintRow(row: LineLayout, height: Float, changing: Boolean, color: Color, glow: Color,
        darkInk: Boolean, content: DrawScope.(Color, Color) -> Unit) {
        withLyricRowTransitionClip(changing, height, row.emPx * 1.5f) {
            val effect = rainbow
            if (effect == null) content(color, glow)
            else effect.paintRow(this, row, height, darkInk) { content(Color.White, Color.White) }
        }
    }

    fun DrawScope.paintLine(layout: LineLayout, positionMs: Long, options: RenderOptions,
        highlight: Float, color: Color, blurRadius: Float, viewport: SkiaRect? = null, opacity: Float = 1f,
        glowColor: Color = color, adaptiveInk: Boolean = false, flight: OrbitLetters.Flight? = null) {
        if (opacity <= 0f) return
        with(textBlur) {
            val contrast = if (options.usesColoredInk && !adaptiveInk) layout.emPx else 0f
            if (highlight > 0f) {
                // Moving words use one native effect layer; their changing shapes
                // never trigger a CPU mask capture or convolution on the UI thread.
                // Preserve the ink/glow colors drawn below; a final SRC_IN tint would
                // erase their chroma difference. White leaves this layer untinted.
                paintLive(layout.layerBounds, blurRadius, Color.White, contrast, opacity) {
                    paintContent(layout, positionMs, options, highlight, color, glowColor, adaptiveInk, flight)
                }
                return
            }
            paint(layout, layout.layerBounds, blurRadius, color,
                contrast, opacity = opacity, viewport = viewport) {
                paintContent(layout, positionMs, options, highlight, Color.White, Color.White, adaptiveInk)
            }
        }
    }

    private fun DrawScope.paintContent(layout: LineLayout, positionMs: Long, options: RenderOptions, highlight: Float,
        color: Color, glowColor: Color, adaptiveInk: Boolean, flight: OrbitLetters.Flight? = null) {
        val baseline = if (options.orbitLyrics) .42f else if (adaptiveInk) .33f else .2f
        val lineOpacity = baseline + (1f - baseline) * highlight
        layout.upperRomanization?.let { with(ruby) { paintUpper(it, layout.emPx, highlight, color, adaptiveInk) } }
        translate(top = layout.rubyHeight) {
            if (options.badApple && highlight > 0f) paintSungUnderline(layout, positionMs, highlight)
            val mainInk = if (highlight > 0f && options.stage != PlayerStage.DEFAULT &&
                !options.badApple && !options.rainbowLyrics && !options.orbitLyrics)
                paintStageLyric(options.stage, layout, positionMs, highlight, color, options.reducedMotion)
            else color
            if ((!layout.line.hasWordTiming && flight == null) || highlight <= .001f) {
                with(words) { paintBloom(layout, highlight, options, glowColor) }
                drawText(layout.main, color = mainInk, alpha = lineOpacity)
            } else {
                // Atlas sampling and direct text have slightly different antialiasing.
                // Blend their last frames instead of changing rasterization at one threshold.
                val wordOpacity = (highlight / .15f).coerceIn(0f, 1f)
                if (wordOpacity < 1f)
                    drawText(layout.main, color = mainInk, alpha = lineOpacity * (1f - wordOpacity))
                val unsung = if (adaptiveInk) immersiveUnsungOpacity(highlight) else .2f + .2f * highlight
                for (region in layout.words) {
                    with(words) { paint(layout, region, positionMs, highlight, options, mainInk, wordOpacity, glowColor, unsung, flight) }
                }
            }
            if (options.romanization || options.original != null)
                with(ruby) { paintRuby(layout, positionMs, highlight, options, color, adaptiveInk) }
        }
    }

    /** A hard edge tracks the sung part of each wrapped word even when both halves have identical ink. */
    private fun DrawScope.paintSungUnderline(layout: LineLayout, positionMs: Long, highlight: Float) {
        val stroke = maxOf(1f, layout.emPx * .075f)
        for (region in layout.words) {
            val progress = WordAnimation.progress(region.word, positionMs)
            for ((part, rect) in region.rects.withIndex()) {
                val width = (progress * region.totalWidth - region.partOffsets[part]).coerceAtMost(rect.width)
                if (width <= 0f) break
                val left = if (region.rightToLeft) rect.right - width else rect.left
                drawRect(Color.White, Offset(left, rect.bottom - stroke), Size(width, stroke), alpha = highlight)
            }
        }
    }

    fun DrawScope.paintAuxiliary(text: TextLayoutResult, top: Float, height: Float, emPx: Float, highlight: Float,
        color: Color, blurRadius: Float, viewport: SkiaRect, opacity: Float, colored: Boolean, adaptiveInk: Boolean) {
        if (opacity <= 0f) return
        translate(top = top) {
            val padding = maxOf(emPx * 1.5f, MAX_LYRIC_BLUR_RADIUS * 3f)
            val bounds = SkiaRect.makeLTRB(-padding, -padding, text.size.width + padding, text.size.height + padding)
            val clip = SkiaRect.makeLTRB(viewport.left, viewport.top - top, viewport.right, viewport.bottom - top)
            val contrast = if (colored && !adaptiveInk) emPx else 0f
            val draw: DrawScope.() -> Unit = {
                val alpha = if (adaptiveInk) .48f + .52f * highlight else .3f + .35f * highlight
                drawText(text, color = Color.White, alpha = alpha, topLeft = Offset.Zero)
            }
            val paint: DrawScope.() -> Unit = {
                with(textBlur) {
                    if (highlight > 0f) paintLive(bounds, blurRadius, color, contrast, opacity, draw)
                    else paint(text, bounds, blurRadius, color, contrast, opacity, clip, draw)
                }
            }
            // Clip a collapsing slot so its remaining glyphs cannot overlap the next auxiliary line.
            if (height < text.size.height + 5f) clipRect(-padding, -padding, text.size.width + padding, height, block = paint)
            else paint()
        }
    }

    fun clearTextCache() { words.clearTextCache(); ruby.clear(); textBlur.clear() }
    override fun close() {
        if (closed) return
        closed = true
        rainbow?.close()
        words.close()
        ruby.close()
        textBlur.close()
    }
}
