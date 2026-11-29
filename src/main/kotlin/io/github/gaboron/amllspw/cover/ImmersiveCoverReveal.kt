package io.github.gaboron.amllspw.cover

import androidx.compose.ui.geometry.Rect as PageRect
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.Shader
import kotlin.math.abs
import kotlin.math.sqrt

internal data class ImmersiveRevealProgress(val ground: Float, val detail: Float)

/** The CPU sampler and the displayed shader use the same boundaries for foreground contrast. */
internal class ImmersiveRevealMask(
    private val width: Float,
    private val height: Float,
    private val anchor: PageRect,
    private val progress: ImmersiveRevealProgress,
) {
    private val size = anchor.width.coerceAtLeast(1f)
    private val farX = maxOf(anchor.center.x, width - anchor.center.x, 1f)
    private val farY = maxOf(anchor.center.y, height - anchor.center.y, 1f)

    fun at(x: Float, y: Float): Float {
        val dx = x - anchor.center.x
        val dy = y - anchor.center.y
        val px = dx / size
        val py = dy / size
        val exterior = smooth(.50f, .59f, maxOf(abs(px), abs(py)))
        val nx = dx / farX
        val ny = dy / farY
        val radius = sqrt(nx * nx + ny * ny) * .70710677f
        val ground = if (progress.ground >= 1f) 1f else {
            val edge = 1.05f - 1.15f * progress.ground
            smooth(edge - .025f, edge + .025f, radius)
        }
        val detail = if (progress.detail <= 0f) 0f else if (progress.detail >= 1f) 1f else {
            val edge = .90f - 1.78f * progress.detail
            val curve = px + .13f * py * py - .07f * py
            smooth(edge - .028f, edge + .028f, curve)
        }
        return detail + (ground - detail) * exterior
    }

    private fun smooth(min: Float, max: Float, value: Float): Float {
        val t = ((value - min) / (max - min)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

/** Selects an opaque source on either side of the moving boundary, with feathering only at the seam. */
internal class ImmersiveRevealRenderer : AutoCloseable {
    private val effect = RuntimeEffect.makeForShader(SOURCE)
    private val builder = RuntimeShaderBuilder(effect)
    private val paint = Paint()

    fun draw(canvas: Canvas, width: Float, height: Float, anchor: Rect, progress: ImmersiveRevealProgress,
        outgoing: Shader, incoming: Shader) {
        val centerX = (anchor.left + anchor.right) * .5f
        val centerY = (anchor.top + anchor.bottom) * .5f
        builder.uniform("anchor", centerX, centerY, anchor.width.coerceAtLeast(1f))
        builder.uniform("extent", maxOf(centerX, width - centerX, 1f), maxOf(centerY, height - centerY, 1f))
        builder.uniform("progress", progress.ground, progress.detail)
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
        effect.close()
    }

    private companion object {
        const val SOURCE = """
            uniform shader outgoing;
            uniform shader incoming;
            uniform float3 anchor;
            uniform float2 extent;
            uniform float2 progress;

            half4 main(float2 pixel) {
                float2 delta = pixel - anchor.xy;
                float2 p = delta / anchor.z;
                float exterior = smoothstep(0.50, 0.59, max(abs(p.x), abs(p.y)));
                float radius = length(delta / extent) * 0.70710677;
                float groundEdge = 1.05 - 1.15 * progress.x;
                float ground = progress.x >= 1.0 ? 1.0 :
                    smoothstep(groundEdge - 0.025, groundEdge + 0.025, radius);
                float detailEdge = 0.90 - 1.78 * progress.y;
                float curve = p.x + 0.13 * p.y * p.y - 0.07 * p.y;
                float detail = progress.y <= 0.0 ? 0.0 : progress.y >= 1.0 ? 1.0 :
                    smoothstep(detailEdge - 0.028, detailEdge + 0.028, curve);
                float reveal = mix(detail, ground, exterior);
                if (reveal <= 0.0) return outgoing.eval(pixel);
                if (reveal >= 1.0) return incoming.eval(pixel);
                return mix(outgoing.eval(pixel), incoming.eval(pixel), reveal);
            }
        """
    }
}
