package io.github.gaboron.amllspw.cover

import androidx.compose.ui.geometry.Rect as PageRect
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.Shader
import kotlin.math.abs
import kotlin.math.sin

internal data class ImmersiveRevealProgress(val ground: Float, val detail: Float)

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
        val wave = .78f * u + .22f * v + .092f * sin(4.7f * v + .35f + 1.45f * t) +
            .047f * sin(8.5f * v - 2.1f * u - .9f * t)
        return passingBand(t, wave, 1.18f, 1.40f, .105f)
    }

    fun detail(x: Float, y: Float): Float? {
        val px = (x - anchor.center.x) / size
        val py = (y - anchor.center.y) / size
        if (maxOf(abs(px), abs(py)) >= .5f) return null
        val u = px + .5f
        val v = py + .5f
        val t = progress.detail.coerceIn(0f, 1f)
        val wave = .88f * u + .12f * v + .080f * sin(5.1f * v + .64f * t) +
            .035f * sin(9.3f * v - 2f * u)
        return passingBand(t, wave, 1.24f, 1.48f, .12f)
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
        outgoing: Shader, outgoingMaterial: Shader, incoming: Shader, incomingMaterial: Shader) {
        val centerX = (anchor.left + anchor.right) * .5f
        val centerY = (anchor.top + anchor.bottom) * .5f
        builder.uniform("anchor", centerX, centerY, anchor.width.coerceAtLeast(1f))
        builder.uniform("viewport", width.coerceAtLeast(1f), height.coerceAtLeast(1f))
        builder.uniform("progress", progress.ground, progress.detail)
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

            float passingBand(float t, float wave, float start, float travel, float feather) {
                if (t <= 0.0 || t >= 1.0) return clamp(t, 0.0, 1.0);
                float front = start - travel * t;
                return smoothstep(front - feather, front + feather, wave);
            }

            half4 main(float2 pixel) {
                if (progress.x <= 0.0 && progress.y <= 0.0) return outgoing.eval(pixel);
                if (progress.x >= 1.0 && progress.y >= 1.0) return incoming.eval(pixel);
                float2 p = (pixel - anchor.xy) / anchor.z;
                float2 uv = pixel / viewport;
                float groundWave = 0.78 * uv.x + 0.22 * uv.y
                    + 0.092 * sin(4.7 * uv.y + 0.35 + 1.45 * progress.x)
                    + 0.047 * sin(8.5 * uv.y - 2.1 * uv.x - 0.9 * progress.x);
                float g = passingBand(progress.x, groundWave, 1.18, 1.40, 0.105);
                half4 oldGround = outgoingMaterial.eval(pixel);
                half4 newGround = incomingMaterial.eval(pixel);
                half4 material = mix(oldGround, newGround, g);
                if (max(abs(p.x), abs(p.y)) >= 0.5) return material;
                float2 cover = p + 0.5;
                float detailWave = 0.88 * cover.x + 0.12 * cover.y
                    + 0.080 * sin(5.1 * cover.y + 0.64 * progress.y)
                    + 0.035 * sin(9.3 * cover.y - 2.0 * cover.x);
                float d = passingBand(progress.y, detailWave, 1.24, 1.48, 0.12);
                half3 detail;
                if (d <= 0.0) detail = outgoing.eval(pixel).rgb - oldGround.rgb;
                else if (d >= 1.0) detail = incoming.eval(pixel).rgb - newGround.rgb;
                else detail = mix(outgoing.eval(pixel).rgb - oldGround.rgb,
                    incoming.eval(pixel).rgb - newGround.rgb, d);
                return half4(clamp(material.rgb + detail, 0.0, material.a), material.a);
            }
        """
    }
}
