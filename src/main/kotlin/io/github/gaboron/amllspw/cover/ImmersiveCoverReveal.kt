package io.github.gaboron.amllspw.cover

import androidx.compose.ui.geometry.Rect as PageRect
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.Shader

internal data class ImmersiveRevealInkTone(val tone: ImmersiveBackdropTone, val textRegions: List<PageRect>)

/** The same feathered reveal crosses the album, its extension and the rest of the page. */
internal class ImmersiveRevealMask(private val width: Float, private val height: Float, private val progress: Float) {
    fun incomingWeight(x: Float, y: Float): Float {
        if (progress <= 0f || progress >= 1f) return progress.coerceIn(0f, 1f)
        val u = x / width.coerceAtLeast(1f)
        val v = y / height.coerceAtLeast(1f)
        val bend = v * (1f - v)
        val wave = .88f * u + .12f * v + .24f * bend
        val feather = .20f + .16f * bend
        val front = 1.24f - 1.50f * progress
        val t = ((wave - front + feather) / (2f * feather)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

/** Composites two prepared page textures with a continuous reveal. */
internal class ImmersiveRevealRenderer(effect: RuntimeEffect) : AutoCloseable {
    private val builder = RuntimeShaderBuilder(effect)
    private val paint = Paint()

    fun draw(canvas: Canvas, width: Float, height: Float, progress: Float,
        outgoing: Shader, incoming: Shader, ink: ImmersiveRevealInkTone? = null) {
        builder.uniform("viewport", width.coerceAtLeast(1f), height.coerceAtLeast(1f))
        builder.uniform("progress", progress)
        val tone = ink?.tone
        builder.uniform("inkTone", if (tone?.darken == true) 1f else 0f, tone?.knee?.toFloat() ?: 0f,
            tone?.compression?.toFloat() ?: 0f)
        builder.uniform("inkFeather", maxOf(16f, height * .22f))
        for (index in 0..2) {
            val region = ink?.textRegions?.getOrNull(index)
            builder.uniform("inkRegion$index", region?.left ?: 0f, region?.top ?: 0f,
                region?.right ?: -1f, region?.bottom ?: -1f)
        }
        builder.child("outgoing", outgoing)
        builder.child("incoming", incoming)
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
    }

    companion object {
        fun makeEffect(): RuntimeEffect = RuntimeEffect.makeForShader(SOURCE)

        private const val SOURCE = """
            uniform shader outgoing;
            uniform shader incoming;
            uniform float2 viewport;
            uniform float progress;
            uniform float3 inkTone;
            uniform float inkFeather;
            uniform float4 inkRegion0;
            uniform float4 inkRegion1;
            uniform float4 inkRegion2;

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
                float2 uv = pixel / viewport;
                float bend = uv.y * (1.0 - uv.y);
                float wave = 0.88 * uv.x + 0.12 * uv.y + 0.24 * bend;
                float feather = 0.20 + 0.16 * bend;
                float front = 1.24 - 1.50 * progress;
                float weight = progress <= 0.0 || progress >= 1.0 ? clamp(progress, 0.0, 1.0)
                    : smoothstep(front - feather, front + feather, wave);
                if (weight <= 0.0) return supportInk(pixel, outgoing.eval(pixel));
                if (weight >= 1.0) return supportInk(pixel, incoming.eval(pixel));
                return supportInk(pixel, mix(outgoing.eval(pixel), incoming.eval(pixel), weight));
            }
        """
    }
}
