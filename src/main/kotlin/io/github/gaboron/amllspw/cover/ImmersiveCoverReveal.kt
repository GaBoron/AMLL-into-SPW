package io.github.gaboron.amllspw.cover

import androidx.compose.ui.geometry.Rect as PageRect
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.Shader
import kotlin.math.abs

internal data class ImmersiveRevealProgress(val ground: Float, val detail: Float)
internal data class ImmersiveRevealInkTone(val tone: ImmersiveBackdropTone, val textRegions: List<PageRect>)

/** Samples the same material and detail progression as the displayed shader. */
internal class ImmersiveRevealMask(
    private val width: Float,
    private val height: Float,
    private val anchor: PageRect,
    private val progress: ImmersiveRevealProgress,
) {
    private val size = anchor.width.coerceAtLeast(1f)

    fun ground(x: Float, y: Float): Float {
        val u = x / width.coerceAtLeast(1f)
        val v = y / height.coerceAtLeast(1f)
        val t = progress.ground.coerceIn(0f, 1f)
        val bend = v * (1f - v)
        val wave = .74f * u + .26f * v + bend * (.46f - .30f * v + .20f * t)
        return passingBand(t, wave, 1.18f, 1.40f, .118f + .18f * bend)
    }

    fun detail(x: Float, y: Float): Float? {
        val px = (x - anchor.center.x) / size
        val py = (y - anchor.center.y) / size
        if (maxOf(abs(px), abs(py)) >= .5f) return null
        val u = px + .5f
        val v = py + .5f
        val t = progress.detail.coerceIn(0f, 1f)
        val bend = v * (1f - v)
        val wave = .86f * u + .14f * v + bend * (.30f - .45f * v + .12f * t)
        return passingBand(t, wave, 1.24f, 1.48f, .13f + .12f * bend)
    }

    private fun passingBand(progress: Float, wave: Float, start: Float, travel: Float, feather: Float): Float {
        if (progress <= 0f || progress >= 1f) return progress
        val t = ((wave - (start - travel * progress) + feather) / (2f * feather)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

/** Sweeps separate soft bands across the material and the anchored cover using cached textures. */
internal class ImmersiveRevealRenderer : AutoCloseable {
    private val effect = RuntimeEffect.makeForShader(SOURCE)
    private val builder = RuntimeShaderBuilder(effect)
    private val paint = Paint()

    fun draw(canvas: Canvas, width: Float, height: Float, anchor: Rect, progress: ImmersiveRevealProgress,
        outgoing: Shader, outgoingMaterial: Shader, incoming: Shader, incomingMaterial: Shader,
        ink: ImmersiveRevealInkTone? = null) {
        val centerX = (anchor.left + anchor.right) * .5f
        val centerY = (anchor.top + anchor.bottom) * .5f
        builder.uniform("anchor", centerX, centerY, anchor.width.coerceAtLeast(1f))
        builder.uniform("viewport", width.coerceAtLeast(1f), height.coerceAtLeast(1f))
        builder.uniform("progress", progress.ground, progress.detail)
        val tone = ink?.tone
        builder.uniform("inkTone", if (tone?.darken == true) 1f else 0f, tone?.knee?.toFloat() ?: 0f,
            tone?.compression?.toFloat() ?: 0f)
        builder.uniform("inkFeather", maxOf(16f, height * .16f))
        for (index in 0..2) {
            val region = ink?.textRegions?.getOrNull(index)
            builder.uniform("inkRegion$index", region?.left ?: 0f, region?.top ?: 0f,
                region?.right ?: -1f, region?.bottom ?: -1f)
        }
        builder.child("outgoing", outgoing)
        builder.child("outgoingMaterial", outgoingMaterial)
        builder.child("incoming", incoming)
        builder.child("incomingMaterial", incomingMaterial)
        builder.makeShader().use { shader ->
            paint.shader = shader
            try {
                canvas.drawRect(Rect.makeWH(width, height), paint)
            } finally {
                paint.shader = null
            }
        }
    }

    override fun close() {
        paint.close()
        builder.close()
        effect.close()
    }

    private companion object {
        const val SOURCE = """
            uniform shader outgoing;
            uniform shader outgoingMaterial;
            uniform shader incoming;
            uniform shader incomingMaterial;
            uniform float3 anchor;
            uniform float2 viewport;
            uniform float2 progress;
            uniform float3 inkTone;
            uniform float inkFeather;
            uniform float4 inkRegion0;
            uniform float4 inkRegion1;
            uniform float4 inkRegion2;

            float passingBand(float t, float wave, float start, float travel, float feather) {
                if (t <= 0.0 || t >= 1.0) return clamp(t, 0.0, 1.0);
                float front = start - travel * t;
                return smoothstep(front - feather, front + feather, wave);
            }

            float regionCoverage(float2 pixel, float4 region) {
                if (region.z < region.x || region.w < region.y) return 0.0;
                float2 outside = max(max(region.xy - pixel, pixel - region.zw), 0.0);
                return 1.0 - smoothstep(0.0, inkFeather, length(outside));
            }

            half4 supportInk(float2 pixel, half4 color) {
                if (inkTone.z <= 0.0 || color.a < 0.999) return color;
                float coverage = max(regionCoverage(pixel, inkRegion0),
                    max(regionCoverage(pixel, inkRegion1), regionCoverage(pixel, inkRegion2)));
                if (coverage <= 0.0) return color;
                float3 rgb = color.rgb;
                float3 linear = mix(rgb / 12.92, pow((rgb + 0.055) / 1.055, float3(2.4)), step(0.04045, rgb));
                float luminance = dot(linear, float3(0.2126, 0.7152, 0.0722));
                bool darken = inkTone.x > 0.5;
                float level = darken ? luminance : 1.0 - luminance;
                float above = level - inkTone.y;
                if (above <= 0.0) return color;
                float mapped = inkTone.y + above / (1.0 + inkTone.z * above);
                float ratio = mapped / max(level, 0.00001);
                float3 adjusted = darken ? linear * ratio : 1.0 - (1.0 - linear) * ratio;
                adjusted = mix(linear, adjusted, coverage);
                float3 encoded = mix(adjusted * 12.92, 1.055 * pow(adjusted, float3(1.0 / 2.4)) - 0.055,
                    step(0.0031308, adjusted));
                return half4(encoded, color.a);
            }

            half4 main(float2 pixel) {
                if (progress.x <= 0.0 && progress.y <= 0.0) return supportInk(pixel, outgoing.eval(pixel));
                if (progress.x >= 1.0 && progress.y >= 1.0) return supportInk(pixel, incoming.eval(pixel));
                float2 p = (pixel - anchor.xy) / anchor.z;
                float2 uv = pixel / viewport;
                float groundBend = uv.y * (1.0 - uv.y);
                float groundWave = 0.74 * uv.x + 0.26 * uv.y
                    + groundBend * (0.46 - 0.30 * uv.y + 0.20 * progress.x);
                float g = passingBand(progress.x, groundWave, 1.18, 1.40, 0.118 + 0.18 * groundBend);
                half4 oldGround = outgoingMaterial.eval(pixel);
                half4 newGround = incomingMaterial.eval(pixel);
                half4 material = mix(oldGround, newGround, g);
                if (max(abs(p.x), abs(p.y)) >= 0.5) return supportInk(pixel, material);
                float2 cover = p + 0.5;
                float detailBend = cover.y * (1.0 - cover.y);
                float detailWave = 0.86 * cover.x + 0.14 * cover.y
                    + detailBend * (0.30 - 0.45 * cover.y + 0.12 * progress.y);
                float d = passingBand(progress.y, detailWave, 1.24, 1.48, 0.13 + 0.12 * detailBend);
                half3 detail;
                if (d <= 0.0) detail = outgoing.eval(pixel).rgb - oldGround.rgb;
                else if (d >= 1.0) detail = incoming.eval(pixel).rgb - newGround.rgb;
                else detail = mix(outgoing.eval(pixel).rgb - oldGround.rgb,
                    incoming.eval(pixel).rgb - newGround.rgb, d);
                return supportInk(pixel, half4(clamp(material.rgb + detail, 0.0, material.a), material.a));
            }
        """
    }
}
