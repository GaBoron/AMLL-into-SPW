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
    val incomingDetail: Boolean get() = progress.detail >= .5f

    fun ground(x: Float, y: Float): Float {
        val u = x / width.coerceAtLeast(1f)
        val v = y / height.coerceAtLeast(1f)
        val px = (x - anchor.center.x) / size
        val py = (y - anchor.center.y) / size
        val nearCover = 1f / (1f + px * px + py * py)
        val drift = .62f * (u - .5f) + .15f * sin(5f * u + 3f * v) +
            .13f * sin(4f * v - 2f * u) - .28f * nearCover
        val t = progress.ground.coerceIn(0f, 1f)
        return t + t * (1f - t) * drift
    }

    fun detail(x: Float, y: Float): Float {
        val px = (x - anchor.center.x) / size
        val py = (y - anchor.center.y) / size
        if (maxOf(abs(px), abs(py)) >= .5f) return 0f
        val drift = .26f * sin(4f * px + 2.4f * py) + .22f * sin(3.5f * py - 2f * px)
        val visibility = (if (incomingDetail) progress.detail * 2f - 1f else 1f - progress.detail * 2f)
            .coerceIn(0f, 1f)
        val t = visibility + visibility * (1f - visibility) * drift
        return t * t * (3f - 2f * t)
    }
}

/** Changes the surrounding material continuously and carries at most one cover's detail at a time. */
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

            half4 main(float2 pixel) {
                if (progress.x <= 0.0 && progress.y <= 0.0) return outgoing.eval(pixel);
                if (progress.x >= 1.0 && progress.y >= 1.0) return incoming.eval(pixel);
                float2 p = (pixel - anchor.xy) / anchor.z;
                float2 uv = pixel / viewport;
                float nearCover = 1.0 / (1.0 + dot(p, p));
                float drift = 0.62 * (uv.x - 0.5) + 0.15 * sin(5.0 * uv.x + 3.0 * uv.y)
                    + 0.13 * sin(4.0 * uv.y - 2.0 * uv.x) - 0.28 * nearCover;
                float g = clamp(progress.x, 0.0, 1.0);
                g += g * (1.0 - g) * drift;
                half4 oldGround = outgoingMaterial.eval(pixel);
                half4 newGround = incomingMaterial.eval(pixel);
                half4 material = mix(oldGround, newGround, g);
                if (max(abs(p.x), abs(p.y)) >= 0.5) return material;
                float detailDrift = 0.26 * sin(4.0 * p.x + 2.4 * p.y) + 0.22 * sin(3.5 * p.y - 2.0 * p.x);
                bool next = progress.y >= 0.5;
                float d = clamp(next ? progress.y * 2.0 - 1.0 : 1.0 - progress.y * 2.0, 0.0, 1.0);
                d += d * (1.0 - d) * detailDrift;
                d = d * d * (3.0 - 2.0 * d);
                if (d <= 0.0) return material;
                // Retain only the selected cover's contribution above its own material.
                half4 detail = next ? incoming.eval(pixel) - newGround : outgoing.eval(pixel) - oldGround;
                return half4(clamp(material.rgb + detail.rgb * d, 0.0, material.a), material.a);
            }
        """
    }
}
