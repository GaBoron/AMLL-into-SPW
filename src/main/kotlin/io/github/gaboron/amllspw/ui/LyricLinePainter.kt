package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.text.*
import org.jetbrains.skia.Rect as SkiaRect

internal fun immersiveUnsungOpacity(highlight: Float) = .33f + .15f * highlight

internal class LyricLinePainter(private val measurer: TextMeasurer) : AutoCloseable {
    private var closed = false
    private val textBlur = LyricTextBlur()
    private val glass = FrostedFill()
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

    fun DrawScope.paintBackdrop(layout: LineLayout, positionMs: Long, options: RenderOptions,
        highlight: Float, opacity: Float, flight: OrbitLetters.Flight?, color: Color, adaptiveInk: Boolean) {
        if (highlight <= .001f || opacity <= 0f) return
        val bounds = if (flight == null) layout.backdropBounds else layout.layerBounds
        val sigma = (layout.emPx * .21f).coerceIn(3f, 32f)
        glass.draw(this, bounds, sigma, opacity * highlight, color) {
            translate(top = layout.rubyHeight) {
                if (!layout.line.hasWordTiming && flight == null) {
                    drawText(layout.main, color = Color.White)
                } else {
                    val mask = options.copy(glow = false, advancedShading = false, frostedFill = false)
                    // Match the waiting ink after the translucent glass tint is applied.
                    val waiting = when {
                        options.stage == PlayerStage.SUNLIT -> .86f
                        adaptiveInk -> .80f
                        else -> .70f
                    }
                    for (region in layout.words) with(words) {
                        paint(layout, region, positionMs, highlight, mask, unsungOpacity = waiting, flight = flight)
                    }
                }
            }
        }
    }

    fun DrawScope.paintLine(layout: LineLayout, positionMs: Long, options: RenderOptions,
        highlight: Float, color: Color, blurRadius: Float, viewport: SkiaRect? = null, opacity: Float = 1f,
        glowColor: Color = color, adaptiveInk: Boolean = false, flight: OrbitLetters.Flight? = null) {
        if (opacity <= 0f) return
        with(textBlur) {
            val contrast = if (options.usesColoredInk && !adaptiveInk) layout.emPx else 0f
            if (highlight > 0f) {
                if (rainbow == null && options.frostedFill)
                    paintBackdrop(layout, positionMs, options, highlight, opacity, flight, color, adaptiveInk)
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
        val stageInk = options.stage != PlayerStage.DEFAULT && !options.badApple &&
            !options.rainbowLyrics && !options.orbitLyrics
        val sunlit = stageInk && options.stage == PlayerStage.SUNLIT
        val baseline = when {
            sunlit -> .57f
            options.orbitLyrics -> .42f
            adaptiveInk -> .33f
            else -> .2f
        }
        val lineOpacity = baseline + (1f - baseline) * highlight
        layout.upperRomanization?.let { with(ruby) { paintUpper(it, layout.emPx, highlight, color, adaptiveInk) } }
        translate(top = layout.rubyHeight) {
            if (options.badApple && highlight > 0f)
                paintSungSweep(layout, positionMs, Color.White.copy(alpha = highlight.coerceAtMost(1f)), underline = true)
            val mainInk = if (highlight > 0f && stageInk)
                paintStageLyric(options.stage, layout, positionMs, highlight, color, still = false)
            else color
            if ((!layout.line.hasWordTiming && flight == null) || highlight <= .001f) {
                with(words) { paintBloom(layout, highlight, options, glowColor) }
                val glassMix = if (options.frostedFill) highlight.coerceIn(0f, 1f) else 0f
                if (glassMix < 1f) drawText(layout.main, color = mainInk, alpha = lineOpacity * (1f - glassMix))
            } else {
                // Atlas sampling and direct text have slightly different antialiasing.
                // Blend their last frames instead of changing rasterization at one threshold.
                val wordOpacity = if (options.frostedFill) highlight.coerceIn(0f, 1f)
                    else (highlight / .15f).coerceIn(0f, 1f)
                if (wordOpacity < 1f)
                    drawText(layout.main, color = mainInk, alpha = lineOpacity * (1f - wordOpacity))
                val unsung = when {
                    sunlit -> baseline + .10f * highlight
                    adaptiveInk -> immersiveUnsungOpacity(highlight)
                    else -> .2f + .2f * highlight
                }
                for (region in layout.words) {
                    with(words) {
                        paint(layout, region, positionMs, highlight, options, mainInk, wordOpacity, glowColor, unsung,
                            flight, unsungColor = if (sunlit) color else mainInk)
                    }
                }
            }
            if (layout.rubyRuns.isNotEmpty())
                with(ruby) { paintRuby(layout, positionMs, highlight, options, color, adaptiveInk) }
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
        glass.close()
        words.close()
        ruby.close()
        textBlur.close()
    }
}
