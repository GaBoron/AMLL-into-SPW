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
        builder.setImmersiveTone(ink?.tone, ink?.textRegions, height)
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

        private val SOURCE = """
            uniform shader outgoing;
            uniform shader incoming;
            uniform float2 viewport;
            uniform float progress;
            $immersiveToneShader

            half4 supportMixedInk(float2 pixel, half4 color) {
                if (color.a < 0.999) return color;
                return half4(supportInk(pixel, color.rgb), color.a);
            }

            half4 main(float2 pixel) {
                float2 uv = pixel / viewport;
                float bend = uv.y * (1.0 - uv.y);
                float wave = 0.88 * uv.x + 0.12 * uv.y + 0.24 * bend;
                float feather = 0.20 + 0.16 * bend;
                float front = 1.24 - 1.50 * progress;
                float weight = progress <= 0.0 || progress >= 1.0 ? clamp(progress, 0.0, 1.0)
                    : smoothstep(front - feather, front + feather, wave);
                if (weight <= 0.0) return supportMixedInk(pixel, outgoing.eval(pixel));
                if (weight >= 1.0) return supportMixedInk(pixel, incoming.eval(pixel));
                return supportMixedInk(pixel, mix(outgoing.eval(pixel), incoming.eval(pixel), weight));
            }
        """
    }
}
