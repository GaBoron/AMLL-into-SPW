// SPDX-License-Identifier: AGPL-3.0-only
// Grain and vignette adapted from AMLL mesh-renderer/mesh.frag.glsl,
// revision 832bad5f16ec2a7f96d06707ef927c9a4d3713d3 (SteveXMH and AMLL contributors).
package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader
import org.jetbrains.skia.Surface

/** Mix preblurred artwork at several scales; only texture sampling runs on each animation frame. */
internal class ArtworkFlowRenderer(effect: RuntimeEffect) : AutoCloseable {
    private class Texture(val image: Image) : AutoCloseable {
        val shader: Shader = image.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR)
        override fun close() {
            shader.close()
            image.close()
        }
    }

    private val builder = RuntimeShaderBuilder(effect)
    private val paint = Paint()
    private var incoming: Texture? = null
    private var outgoing: Texture? = null
    private var artwork: ImageBitmap? = null
    private var palette: List<Int> = emptyList()
    private var transitionStart = 0f

    fun draw(
        canvas: Canvas, width: Float, height: Float, time: Float, flowSeconds: Float,
        artwork: ImageBitmap?, palette: List<Int>, enhancement: Float, reducedMotion: Boolean,
        pointer: ArtworkFlowPointer?,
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
        val center = pointer?.center ?: Offset.Zero
        val displacement = pointer?.displacement ?: Offset.Zero
        builder.uniform("pointerMotion", center.x, center.y, displacement.x, displacement.y)
        builder.makeShader().use { shader ->
            paint.shader = shader
            try {
                canvas.drawRect(Rect.makeWH(width, height), paint)
            } finally {
                paint.shader = null
            }
        }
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
        incoming?.close()
        outgoing?.close()
    }

    companion object {
        val shader = PlayerRenderResource { RuntimeEffect.makeForShader(SOURCE) }

        private const val SOURCE = """
            uniform shader previousArt;
            uniform shader nextArt;
            uniform float2 previousSize;
            uniform float2 nextSize;
            uniform float2 resolution;
            uniform float phase;
            uniform float blend;
            uniform float enhancement;
            uniform float4 pointerMotion;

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
                float2 push = pointerMotion.zw;
                if (dot(push, push) > 0.0) {
                    float radius = clamp(min(resolution.x, resolution.y) / extent * 0.43, 0.12, 0.3);
                    float2 local = (p - pointerMotion.xy) / radius;
                    float weight = 1.0 - smoothstep(0.0, 1.0, length(local));
                    // Pull along the pointer path and curl the color on both sides of the wake.
                    float eddy = dot(local, float2(-push.y, push.x));
                    p -= weight * (push + 1.8 * eddy * float2(-local.y, local.x));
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
                color = layer(color, p, drift * 0.12, wide ? 1.0 : 0.75, phase * 0.5, 0.75);
                color = layer(color, p, -corner + drift * 0.29, 0.75, phase, 0.5 + 0.09 * enhancement);
                color = layer(color, p, corner - drift * 0.29, wide ? 0.65 : 0.5,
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
