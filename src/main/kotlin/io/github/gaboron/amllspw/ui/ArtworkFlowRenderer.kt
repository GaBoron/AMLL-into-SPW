// SPDX-License-Identifier: AGPL-3.0-only
// Grain and vignette adapted from AMLL mesh-renderer/mesh.frag.glsl,
// revision 832bad5f16ec2a7f96d06707ef927c9a4d3713d3 (SteveXMH and AMLL contributors).
package io.github.gaboron.amllspw.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import io.github.gaboron.amllspw.cover.component
import io.github.gaboron.amllspw.cover.OklabColor
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader
import org.jetbrains.skia.Surface

/** Mix preblurred artwork at several scales; only texture sampling runs on each animation frame. */
internal class ArtworkFlowRenderer(effect: RuntimeEffect) : AutoCloseable {
    private data class CurrentColors(val low: Int, val high: Int)

    private class Texture(val image: Image) : AutoCloseable {
        val shader: Shader = image.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR)
        val currentColors by lazy(LazyThreadSafetyMode.NONE) {
            Bitmap.makeFromImage(image).use { bitmap ->
                val colors = ArrayList<OklabColor>(144)
                for (row in 0 until 12) for (column in 0 until 12) {
                    val x = ((column + .5f) * bitmap.width / 12).toInt()
                    val y = ((row + .5f) * bitmap.height / 12).toInt()
                    val color = bitmap.getColor(x, y)
                    if (component(color, 24) >= 216) colors.add(OklabColor.fromRgb(color))
                }
                val primary = colors.maxByOrNull { it.chroma } ?: OklabColor(.53, 0.0, 0.0)
                val accent = colors.maxByOrNull {
                    val da = it.a - primary.a
                    val db = it.b - primary.b
                    (da * da + db * db) * it.chroma
                } ?: primary
                CurrentColors(primary.toRgb(.55, primary.chroma * .85), accent.toRgb(.64, accent.chroma * .85))
            }
        }
        override fun close() {
            shader.close()
            image.close()
        }
    }

    private val builder = RuntimeShaderBuilder(effect)
    private val paint = Paint()
    private val flatFluid = Shader.makeColor(0xff808000.toInt())
    private var fluidTexture: Texture? = null
    private var fluidSource: ArtworkFlowFluid? = null
    private var fluidRevision = -1L
    private var incoming: Texture? = null
    private var outgoing: Texture? = null
    private var artwork: ImageBitmap? = null
    private var palette: List<Int> = emptyList()
    private var transitionStart = 0f

    init {
        builder.uniform("fluidBounds", 1f, 1f, -1f, -1f)
        builder.child("fluidField", flatFluid)
    }

    fun draw(
        canvas: Canvas, width: Float, height: Float, time: Float, flowSeconds: Float,
        artwork: ImageBitmap?, palette: List<Int>, enhancement: Float, reducedMotion: Boolean,
        pointer: ArtworkFlowFluid?, expansion: Float,
    ) {
        val progress = if (reducedMotion) 1f else transition(time)
        if (incoming == null || this.artwork !== artwork || (artwork == null && this.palette != palette)) {
            retarget(artwork, palette, time, progress)
        }
        val blend = if (reducedMotion) 1f else transition(time)
        if (blend >= 1f) {
            outgoing?.close()
            outgoing = null
        }
        val next = checkNotNull(incoming)
        val previous = outgoing ?: next
        builder.child("previousArt", previous.shader)
        builder.child("nextArt", next.shader)
        builder.uniform("previousSize", previous.image.width.toFloat(), previous.image.height.toFloat())
        builder.uniform("nextSize", next.image.width.toFloat(), next.image.height.toFloat())
        builder.uniform("resolution", width.coerceAtLeast(1f), height.coerceAtLeast(1f))
        // All rates repeat after 28π flow seconds. Track fades use the unscaled clock.
        builder.uniform("phase", ((flowSeconds.toDouble() / 3.5) % (Math.PI * 8)).toFloat())
        builder.uniform("blend", blend)
        builder.uniform("enhancement", enhancement)
        builder.uniform("expansion", expansion)
        updateFluid(pointer, previous, next, blend)
        builder.makeShader().use { shader ->
            paint.shader = shader
            try {
                canvas.drawRect(Rect.makeWH(width, height), paint)
            } finally {
                paint.shader = null
            }
        }
    }

    private fun updateFluid(pointer: ArtworkFlowFluid?, previous: Texture, next: Texture, blend: Float) {
        val previousColors = if (pointer != null) previous.currentColors else null
        val nextColors = if (pointer != null) next.currentColors else null
        if (pointer?.visible != true) {
            if (fluidTexture != null) {
                builder.uniform("fluidBounds", 1f, 1f, -1f, -1f)
                builder.child("fluidField", flatFluid)
                fluidTexture?.close()
                fluidTexture = null
                fluidSource = null
            }
            return
        }
        if (pointer !== fluidSource || pointer.revision != fluidRevision) {
            val texture = Texture(Image.makeRaster(FIELD_INFO, pointer.pixels, FLOW_FIELD_SIZE * 4))
            builder.child("fluidField", texture.shader)
            builder.uniform("fluidBounds", pointer.bounds)
            fluidTexture?.close()
            fluidTexture = texture
            fluidSource = pointer
            fluidRevision = pointer.revision
        }
        fun setColor(name: String, previous: Int, next: Int) {
            fun channel(shift: Int): Float {
                val from = component(previous, shift)
                return (from + (component(next, shift) - from) * blend) / 255f
            }
            builder.uniform(name, channel(16), channel(8), channel(0))
        }
        setColor("slowCurrent", checkNotNull(previousColors).low, checkNotNull(nextColors).low)
        setColor("fastCurrent", previousColors.high, nextColors.high)
    }

    private fun transition(time: Float): Float {
        val progress = ((time - transitionStart) / 1.8f).coerceIn(0f, 1f)
        return progress * progress * (3f - 2f * progress)
    }

    private fun retarget(artwork: ImageBitmap?, palette: List<Int>, time: Float, progress: Float) {
        val next = Texture(if (artwork != null) Image.makeFromBitmap(artwork.asSkiaBitmap()) else paletteImage(palette))
        // Flatten an interrupted texture transition so rapid skips start at the displayed colors.
        val current = incoming
        val previous = outgoing
        val visible = if (previous != null && current != null && progress < 1f) {
            Texture(blendImages(previous.image, current.image, progress))
        } else current
        if (previous !== visible) previous?.close()
        if (current !== visible) current?.close()
        outgoing = visible
        incoming = next
        this.artwork = artwork
        this.palette = palette
        transitionStart = if (visible == null) time - 1.8f else time
    }

    private fun blendImages(previous: Image, next: Image, progress: Float): Image {
        val edge = maxOf(previous.width, previous.height, next.width, next.height)
        return Surface.makeRasterN32Premul(edge, edge).use { surface ->
            surface.canvas.clear(0)
            val bounds = Rect.makeWH(edge.toFloat(), edge.toFloat())
            Paint().use { alpha ->
                // Weighted addition interpolates premultiplied color and transparency together.
                alpha.blendMode = BlendMode.PLUS
                alpha.setAlphaf(1f - progress)
                surface.canvas.drawImageRect(previous,
                    Rect.makeWH(previous.width.toFloat(), previous.height.toFloat()), bounds,
                    SamplingMode.LINEAR, alpha, true)
                alpha.setAlphaf(progress)
                surface.canvas.drawImageRect(next,
                    Rect.makeWH(next.width.toFloat(), next.height.toFloat()), bounds,
                    SamplingMode.LINEAR, alpha, true)
            }
            surface.makeImageSnapshot()
        }
    }

    private fun paletteImage(palette: List<Int>): Image = Surface.makeRasterN32Premul(2, 2).use { surface ->
        Paint().use { fill ->
            repeat(4) { index ->
                fill.color = palette.getOrElse(index) { 0xff233149.toInt() }
                surface.canvas.drawRect(Rect.makeXYWH((index % 2).toFloat(), (index / 2).toFloat(), 1f, 1f), fill)
            }
        }
        surface.makeImageSnapshot()
    }

    override fun close() {
        paint.close()
        builder.close()
        flatFluid.close()
        fluidTexture?.close()
        incoming?.close()
        outgoing?.close()
    }

    companion object {
        private val FIELD_INFO = ImageInfo(FLOW_FIELD_SIZE, FLOW_FIELD_SIZE, ColorType.RGBA_8888, ColorAlphaType.OPAQUE)
        val shader = PlayerRenderResource {
            runCatching { RuntimeEffect.makeForShader(SOURCE) }.onFailure {
                System.err.println("AMLL: 流动背景着色器不可用：${it.message}")
            }.getOrThrow()
        }

        private const val SOURCE = """
            uniform shader previousArt;
            uniform shader nextArt;
            uniform float2 previousSize;
            uniform float2 nextSize;
            uniform float2 resolution;
            uniform float phase;
            uniform float blend;
            uniform float enhancement;
            uniform float expansion;
            uniform shader fluidField;
            uniform float4 fluidBounds;
            uniform half3 slowCurrent;
            uniform half3 fastCurrent;

            float2 rotate(float2 p, float angle) {
                float s = sin(angle);
                float c = cos(angle);
                return float2(c * p.x - s * p.y, s * p.x + c * p.y);
            }

            half4 artwork(float2 uv) {
                uv = clamp(uv, 0.0, 1.0);
                if (blend >= 1.0) return nextArt.eval(uv * nextSize);
                if (blend <= 0.0) return previousArt.eval(uv * previousSize);
                return mix(previousArt.eval(uv * previousSize), nextArt.eval(uv * nextSize), blend);
            }

            half3 layer(half3 base, float2 p, float2 center, float radius, float angle, float opacity) {
                float2 q = (p - center) / radius;
                half4 sample = artwork(rotate(q * 0.5, angle) + 0.5);
                // The preblurred alpha supplies the feather; another radial fade would flatten it.
                return base * (1.0 - sample.a * opacity) + sample.rgb * opacity;
            }

            half4 main(float2 pixel) {
                float2 uv = pixel / resolution;
                float extent = max(resolution.x, resolution.y);
                float2 p = (pixel - resolution * 0.5) / extent;
                float2 corner = resolution / (2.0 * extent);
                bool wide = resolution.x > resolution.y;
                float dye = 0.0;
                float speed = 0.0;
                if (p.x >= fluidBounds.x && p.x <= fluidBounds.z && p.y >= fluidBounds.y && p.y <= fluidBounds.w) {
                    half3 field = fluidField.eval((p + 0.5) * float($FLOW_FIELD_SIZE)).rgb;
                    float2 displacement = (float2(field.rg) - 128.0 / 255.0) * 0.34;
                    p -= displacement;
                    speed = smoothstep(0.0, 0.017, dot(displacement, displacement));
                    dye = field.b;
                }
                // Bitmap coordinates run downward: the corner pair is upper-left and lower-right.
                float2 drift = float2(0.0);
                if (enhancement > 0.0) {
                    drift = float2(cos(phase * 0.5), sin(phase * 0.75)) * enhancement;
                    // Offset across each axis in turn to bend the boundaries between color regions.
                    p.x += sin(5.0 * p.y + phase) * 0.085 * enhancement;
                    p.y += sin(4.0 * p.x - phase * 0.75) * 0.070 * enhancement;
                }
                half4 base = artwork(rotate(p / 3.0, -phase * 0.25) + 0.5);
                half3 color = base.rgb + half3(0.025, 0.025, 0.03) * (1.0 - base.a);
                float spread = 1.0 + expansion;
                color = layer(color, p, drift * 0.12, (wide ? 1.0 : 0.75) * spread, phase * 0.5, 0.75);
                color = layer(color, p, -corner + drift * 0.29, 0.75 * spread, phase, 0.5 + 0.09 * enhancement);
                color = layer(color, p, corner - drift * 0.29, (wide ? 0.65 : 0.5) * spread,
                    -phase * 0.75, 0.5 + 0.09 * enhancement);
                // Preserve colorful midtones and compress bright areas to keep white lyrics readable.
                float luminance = dot(color, half3(0.2126, 0.7152, 0.0722));
                half3 standard = max(half3(luminance) + (color - luminance) * 1.18, half3(0.0));
                float standardLuma = dot(standard, half3(0.2126, 0.7152, 0.0722));
                standard *= 0.90 / (1.0 + max(0.0, standardLuma - 0.22) * 1.4);
                if (enhancement > 0.0) {
                    half3 vivid = max(half3(luminance) + (color - luminance) * 1.55, half3(0.0));
                    float peak = max(vivid.r, max(vivid.g, vivid.b));
                    vivid /= max(peak, 1.0);
                    standard = mix(standard, vivid, enhancement);
                }
                color = standard;
                float vignette = 1.0 - smoothstep(0.3, 0.8, distance(uv, float2(0.5)));
                color *= 0.85 + vignette * 0.15;
                if (dye > 0.0 || speed > 0.0) {
                    half3 current = mix(slowCurrent, fastCurrent, speed);
                    color = mix(color, current, min(0.73, dye * 0.78 + speed * 0.37));
                }
                float noise = fract(52.9829189 * fract(dot(pixel, float2(0.06711056, 0.00583715))));
                color += (noise - 0.5) / 255.0;
                // Bound both flow styles for the shared foreground palette. Scale channels together to retain hue.
                float light = dot(color * color, half3(0.2126, 0.7152, 0.0722));
                color *= sqrt($FLOW_LUMINANCE_LIMIT / max(light, $FLOW_LUMINANCE_LIMIT));
                return half4(color, 1.0);
            }
        """
    }
}
