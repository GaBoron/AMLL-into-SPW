package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import io.github.gaboron.amllspw.timeline.WordAnimation
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import org.jetbrains.skia.Rect as SkiaRect
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Word masking, grapheme float and long-tone emphasis share the same shaped text layout. */
internal class WordHighlightPainter : AutoCloseable {
    private var closed = false
    private val glowPaints = mutableMapOf<Int, Paint>()
    private data class GlowKey(val text: androidx.compose.ui.text.TextLayoutResult, val source: SkiaRect, val target: SkiaRect, val radius: Int)
    private data class GlowTexture(val image: Image, val source: SkiaRect, val bounds: SkiaRect, val bytes: Int)
    private val glowTextures = LinkedHashMap<GlowKey, GlowTexture>(64, .75f, true)
    private var glowBytes = 0
    private val glowMaskPaint = Paint()
    private val atlas = GlyphAtlas()
    private val sung = TintedMask()
    private val unsung = TintedMask()
    private val glowMask = TintedMask()

    fun DrawScope.paintLine(layout: LineLayout, timeMs: Long, highlight: Float, options: RenderOptions,
        color: Color = Color.White, opacity: Float = 1f, glowColor: Color = color,
        unsungOpacity: Float = .2f + .2f * highlight, flight: OrbitLetters.Flight? = null,
        unsungColor: Color = color) {
        if (layout.words.isEmpty()) return
        val imagePaint = sung.tinted(color)
        val basePaint = if (unsungColor == color) imagePaint else unsung.tinted(unsungColor)
        val drawGlow = options.effectiveGlow && highlight > .001f
        if (drawGlow || options.advancedShading) glowMask.tinted(glowColor)
        val needsTransforms = options.effectiveScale || drawGlow
        val frame = layout.animation.frame(timeMs, includeTransforms = needsTransforms)
        val texture = atlas.get(layout, this)
        val fadeWidth = options.fadePixels(layout.emPx)
        for (region in layout.words) {
            paintRegion(layout, region, frame, texture, imagePaint, basePaint, drawGlow, needsTransforms,
                fadeWidth, highlight, options, color, opacity, unsungOpacity, flight)
        }
    }

    fun DrawScope.paint(layout: LineLayout, region: WordRegion, timeMs: Long, highlight: Float, options: RenderOptions,
        color: Color = Color.White, opacity: Float = 1f, glowColor: Color = color,
        unsungOpacity: Float = .2f + .2f * highlight, flight: OrbitLetters.Flight? = null,
        unsungColor: Color = color) {
        val imagePaint = sung.tinted(color)
        val basePaint = if (unsungColor == color) imagePaint else unsung.tinted(unsungColor)
        val drawGlow = options.effectiveGlow && highlight > .001f
        if (drawGlow || options.advancedShading) glowMask.tinted(glowColor)
        val needsTransforms = options.effectiveScale || drawGlow
        val frame = layout.animation.frame(timeMs, includeTransforms = needsTransforms)
        val texture = atlas.get(layout, this)
        paintRegion(layout, region, frame, texture, imagePaint, basePaint, drawGlow, needsTransforms,
            options.fadePixels(layout.emPx), highlight, options, color, opacity, unsungOpacity, flight)
    }

    private fun DrawScope.paintRegion(
        layout: LineLayout, region: WordRegion, frame: WordAnimation, texture: GlyphAtlas.Entry,
        imagePaint: Paint, basePaint: Paint, drawGlow: Boolean, needsTransforms: Boolean, fadeWidth: Float,
        highlight: Float, options: RenderOptions, color: Color, opacity: Float, unsungOpacity: Float,
        flight: OrbitLetters.Flight?,
    ) {
        val progress = frame.progress(region.wordIndex)
        // Even short emphasized notes must retain a stronger peak than their resting halo.
        val bloomOpacity = if (options.advancedShading || !drawGlow || !options.usesColoredInk) 0f else {
            val peakGlow = frame.peakGlow(region.wordIndex)
            if (peakGlow > 0f) minOf(BLOOM_OPACITY, peakGlow * .2f) else BLOOM_OPACITY
        }
        val halfFade = fadeWidth * .5f
        for (glyph in region.glyphs) {
            val rect = glyph.bounds
            val animOff = if (needsTransforms) frame.transformOffset(region.wordIndex, glyph.character) else -1
            val animLift = if (animOff >= 0) frame.liftEm(animOff) else 0f
            val animScale = if (animOff >= 0) frame.scale(animOff) else 1f
            val animShiftX = if (animOff >= 0) frame.shiftXEm(animOff) else 0f
            val animGlow = if (animOff >= 0) frame.glow(animOff) else 0f
            val animBlur = if (animOff >= 0) frame.blurEm(animOff) else 0f
            val lift = if (options.effectiveScale) animLift * layout.emPx * highlight else 0f
            val scale = if (options.effectiveScale) 1f + (animScale - 1f) * highlight else 1f
            val part = region.rects.getOrNull(glyph.part) ?: continue
            val edge = progress * region.totalWidth - region.partOffsets[glyph.part]
            val edgeX = if (region.rightToLeft) part.right - edge else part.left + edge
            // The measured line box includes descenders. Extending into the next line would
            // sample its neighbour's ink from the shared paragraph atlas and paint it twice.
            val target = SkiaRect.makeLTRB(rect.left, rect.top, rect.right, rect.bottom)
            val source = SkiaRect.makeLTRB((target.left + texture.padding) * GlyphAtlas.RESOLUTION,
                (target.top + texture.padding) * GlyphAtlas.RESOLUTION, (target.right + texture.padding) * GlyphAtlas.RESOLUTION,
                (target.bottom + texture.padding) * GlyphAtlas.RESOLUTION)
            withTransform({
                val projected = flight?.get(glyph)
                if (projected != null) transform(projected)
                else {
                    translate(if (options.effectiveScale) animShiftX * layout.emPx * highlight else 0f, -lift)
                    scale(scale, scale, Offset(rect.center.x, rect.bottom))
                }
            }) {
                val native = drawContext.canvas.skiaCanvas
                if (drawGlow || options.advancedShading) {
                    val lit = when {
                        progress <= 0f -> 0f
                        progress >= .999f -> 1f
                        else -> {
                            val litWidth = if (region.rightToLeft) rect.right - edgeX else edgeX - rect.left
                            (litWidth / rect.width).coerceIn(0f, 1f)
                        }
                    }
                    // Share the mask with long notes. Leave headroom for even weak
                    // pulses to brighten the resting halo without adding a second pass.
                    val pulse = if (drawGlow) animGlow else 0f
                    val bloom = bloomOpacity * lit
                    val strength = if (options.advancedShading)
                        pulse + (1f - pulse) * SHADING_OPACITY * lit
                    else maxOf(pulse, bloom)
                    if (strength > .001f) {
                        val radiusEm = if (options.advancedShading) {
                            maxOf(SHADING_RADIUS_EM, animBlur * pulse)
                        } else {
                            val emphasis = if (bloom > 0f) (pulse / bloom).coerceIn(0f, 1f) else 1f
                            BLOOM_RADIUS_EM + (animBlur - BLOOM_RADIUS_EM) * emphasis
                        }
                        val radius = (radiusEm * layout.emPx).roundToInt().coerceIn(1, 24)
                        paintGlowLayers(texture, source, target, strength * highlight * opacity, radius,
                            options.usesColoredInk, options.advancedShading)
                    }
                }
                basePaint.alpha = (unsungOpacity * opacity * 255).roundToInt()
                native.drawImageRect(texture.image, source, target, SamplingMode.LINEAR, basePaint, true)
                if (progress > 0 && highlight > 0) {
                    imagePaint.alpha = (highlight * opacity * 255).roundToInt()
                    val fullyLit = if (region.rightToLeft) edgeX + halfFade <= rect.left else edgeX - halfFade >= rect.right
                    val unlit = if (region.rightToLeft) edgeX - halfFade >= rect.right else edgeX + halfFade <= rect.left
                    if (!unlit) {
                        if (fullyLit || progress >= .999f) native.drawImageRect(texture.image, source, target, SamplingMode.LINEAR, imagePaint, true)
                        else {
                            native.saveLayer(target, null)
                            try {
                                native.drawImageRect(texture.image, source, target, SamplingMode.LINEAR, imagePaint, true)
                                // Only the glyph crossing the highlight edge needs a gradient.
                                val brush = Brush.horizontalGradient(
                                    if (region.rightToLeft) listOf(color.copy(alpha = 0f), color) else listOf(color, color.copy(alpha = 0f)),
                                    edgeX - halfFade, edgeX + halfFade)
                                drawRect(brush, Offset(target.left, target.top), androidx.compose.ui.geometry.Size(target.width, target.height), blendMode = BlendMode.SrcIn)
                            } finally { native.restore() }
                        }
                    }
                }
            }
        }
    }

    fun DrawScope.paintBloom(layout: LineLayout, highlight: Float, options: RenderOptions, color: Color) {
        val shading = options.advancedShading
        val bloom = options.usesColoredInk && options.effectiveGlow
        if ((!shading && !bloom) || highlight <= .001f) return
        glowMask.tinted(color)
        val texture = atlas.get(layout, this)
        val padding = texture.padding
        val target = SkiaRect.makeLTRB(-padding, -padding,
            layout.main.size.width + padding, layout.main.size.height + padding)
        val radiusEm = if (shading) SHADING_RADIUS_EM else BLOOM_RADIUS_EM
        val strength = if (shading) SHADING_OPACITY else BLOOM_OPACITY
        val radius = (radiusEm * layout.emPx).roundToInt().coerceIn(1, 24)
        paintGlowLayers(texture, texture.source, target, strength * highlight, radius, colored = true, shading = shading)
    }

    private fun DrawScope.paintGlowLayers(texture: GlyphAtlas.Entry, source: SkiaRect, target: SkiaRect,
        opacity: Float, radius: Int, colored: Boolean, shading: Boolean) {
        if (shading || !colored) {
            paintGlow(texture, source, target, opacity, radius, shading)
            return
        }
        // A broad colored halo carries the lyric hue; the tighter halo adds brightness
        // around the ink. Both reuse white cached masks and are tinted only at draw time.
        paintGlow(texture, source, target, opacity * .65f, (radius * 1.4f).roundToInt().coerceIn(1, 32))
        paintGlow(texture, source, target, opacity * .8f, (radius * .65f).roundToInt().coerceAtLeast(1))
    }

    private fun DrawScope.paintGlow(texture: GlyphAtlas.Entry, source: SkiaRect, target: SkiaRect,
        opacity: Float, radius: Int, shading: Boolean = false) {
        val key = GlowKey(texture.text, source, target, radius)
        val glow = glowTextures[key] ?: createGlow(texture, source, target, radius).also {
            glowTextures[key] = it
            glowBytes += it.bytes
            val entries = glowTextures.entries.iterator()
            while ((glowTextures.size > 128 || glowBytes > 8 * 1024 * 1024) && glowTextures.size > 1) {
                val old = entries.next().value
                entries.remove()
                glowBytes -= old.bytes
                old.image.close()
            }
        }
        val glowImagePaint = glowMask.paint
        glowImagePaint.alpha = (opacity * 255).roundToInt().coerceIn(0, 255)
        // Large soft masks are already blurred and exactly match the destination size.
        // Draw them directly, keeping linear filtering for the sharper, small kernels.
        if (shading && radius >= 4) {
            drawContext.canvas.skiaCanvas.drawImage(glow.image, glow.bounds.left, glow.bounds.top, glowImagePaint)
            return
        }
        drawContext.canvas.skiaCanvas.drawImageRect(glow.image, glow.source, glow.bounds,
            SamplingMode.LINEAR, glowImagePaint, true)
    }

    private fun createGlow(texture: GlyphAtlas.Entry, source: SkiaRect, target: SkiaRect, radius: Int): GlowTexture {
        val padding = radius * 3f
        val bounds = SkiaRect.makeLTRB(floor(target.left - padding), floor(target.top - padding),
            ceil(target.right + padding), ceil(target.bottom + padding))
        val width = bounds.width.toInt().coerceAtLeast(1)
        val height = bounds.height.toInt().coerceAtLeast(1)
        val paint = glowPaints.getOrPut(radius) { Paint().apply {
            ImageFilter.makeBlur(radius.toFloat(), radius.toFloat(), FilterTileMode.DECAL).use { imageFilter = it }
        } }
        // Word timing changes glow strength, not the shaped mask or its blur kernel.
        // Cache that convolution before applying each frame's motion, tint and opacity.
        val image = Surface.makeRasterN32Premul(width, height).use { surface ->
            val canvas = surface.canvas
            canvas.translate(-bounds.left, -bounds.top)
            canvas.saveLayer(bounds, paint)
            try { canvas.drawImageRect(texture.image, source, target, SamplingMode.LINEAR, glowMaskPaint, true) }
            finally { canvas.restore() }
            surface.makeImageSnapshot()
        }
        return GlowTexture(image, SkiaRect.makeWH(image.width.toFloat(), image.height.toFloat()), bounds, width * height * 4)
    }

    fun clearTextCache() {
        atlas.clear()
        glowTextures.values.forEach { it.image.close() }
        glowTextures.clear()
        glowBytes = 0
    }

    override fun close() {
        if (closed) return
        closed = true
        clearTextCache()
        glowMaskPaint.close()
        sung.close()
        unsung.close()
        glowMask.close()
        glowPaints.values.forEach { it.close() }
        glowPaints.clear()
    }

    private companion object {
        const val SHADING_OPACITY = .32f
        const val SHADING_RADIUS_EM = .105f
        const val BLOOM_OPACITY = .1f
        const val BLOOM_RADIUS_EM = .07f
    }
}

/** Keep each tint across frames instead of changing a native filter at every glyph boundary. */
internal class TintedMask : AutoCloseable {
    val paint = Paint()
    private var tint = Color.White.toArgb()
    private var filter: org.jetbrains.skia.ColorFilter? = null

    fun tinted(color: Color): Paint {
        val argb = color.toArgb()
        if (tint == argb) return paint
        tint = argb
        paint.colorFilter = null
        filter?.close()
        filter = if (argb == Color.White.toArgb()) null else
            org.jetbrains.skia.ColorFilter.makeBlend(argb, org.jetbrains.skia.BlendMode.SRC_IN)
        paint.colorFilter = filter
        return paint
    }

    override fun close() {
        paint.close()
        filter?.close()
        filter = null
    }
}
