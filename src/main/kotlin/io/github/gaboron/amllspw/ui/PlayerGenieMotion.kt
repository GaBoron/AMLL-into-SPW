package io.github.gaboron.amllspw.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder

private const val GENIE_SHADER = """
    uniform shader page;
    uniform float2 viewport;
    uniform float4 dock;
    uniform float progress;

    float fold(float column, float2 bounds, float peak) {
        float u = (column - bounds.x) / (bounds.y - bounds.x);
        return smoothstep(0.0, peak, u) * (1.0 - smoothstep(peak, 1.0, u));
    }

    half4 main(float2 pixel) {
        float topSpread = pow(progress, 0.44);
        float bottomSpread = pow(progress, 1.9);
        float2 topWidth = mix(dock.xz, float2(0.0, viewport.x), topSpread);
        float2 bottomWidth = mix(dock.xz, float2(0.0, viewport.x), bottomSpread);
        float flatTop = dock.y * pow(1.0 - progress, 1.5);
        float flatBottom = mix(dock.w, viewport.y, progress);

        // Pull the middle of the upper edge down and lift the lower corners
        // around the part still held at the cover. Both folds relax at the endpoints.
        float peak = mix(0.24, 0.76, (dock.x + dock.z) / (2.0 * viewport.x));
        float bend = (flatBottom - flatTop) * sin(3.14159265 * progress);
        float top = flatTop + bend * 0.30 * fold(pixel.x, topWidth, peak);
        float bottom = flatBottom - bend * 0.31 * (1.0 - fold(pixel.x, bottomWidth, peak));
        float row = clamp((pixel.y - top) / (bottom - top), 0.0, 1.0);

        // The far edge opens first while the rows near the dock stay pinched.
        // Interpolating the exponent along the page gives both sides a continuous curve.
        float spread = pow(progress, mix(0.44, 1.9, smoothstep(0.0, 1.0, row)));
        float left = mix(dock.x, 0.0, spread);
        float right = mix(dock.z, viewport.x, spread);
        float edge = min(min(pixel.x - left, right - pixel.x), min(pixel.y - top, bottom - pixel.y));
        if (edge < -0.5) return half4(0.0);

        float column = (pixel.x - left) / (right - left);
        float2 source = clamp(float2(column, row) * viewport, float2(0.5), viewport - 0.5);
        float coverage = clamp(edge + 0.5, 0.0, 1.0);
        return page.eval(source) * half(coverage * smoothstep(0.0, 0.18, progress));
    }
"""

internal val playerGenieShader = PlayerRenderResource { RuntimeEffect.makeForShader(GENIE_SHADER) }

internal fun Modifier.playerGenieMotion(
    progress: () -> Float,
    effect: RuntimeEffect?,
    dock: () -> Rect?,
): Modifier = drawWithContent {
    val fraction = progress()
    if (fraction <= 0f || size.width < 1f || size.height < 1f) return@drawWithContent
    if (fraction >= 1f) {
        drawContent()
        return@drawWithContent
    }

    val viewport = Rect(0f, 0f, size.width, size.height)
    val fallbackWidth = minOf(160.dp.toPx(), size.width * .36f)
    val fallbackHeight = minOf(44.dp.toPx(), size.height * .2f)
    val bottom = size.height - minOf(12.dp.toPx(), size.height * .04f)
    val target = dock()?.intersect(viewport)?.takeUnless { it.isEmpty } ?: Rect(
        (size.width - fallbackWidth) / 2f, bottom - fallbackHeight,
        (size.width + fallbackWidth) / 2f, bottom,
    )
    // The page stays at its settled layout size. Skia samples that layer through
    // the inverse deformation, with no per-row clips or separate control layouts.
    val filter = effect?.let {
        RuntimeShaderBuilder(it).use { shader ->
            shader.uniform("viewport", size.width, size.height)
            shader.uniform("dock", target.left, target.top, target.right, target.bottom)
            shader.uniform("progress", fraction)
            ImageFilter.makeRuntimeShader(shader, "page", null)
        }
    }
    filter.use {
        Paint().use { paint ->
            if (filter == null) paint.setAlphaf(fraction) else paint.imageFilter = filter
            drawIntoCanvas { canvas ->
                val skia = canvas.skiaCanvas
                val save = skia.saveLayer(0f, 0f, size.width, size.height, paint)
                try {
                    drawContent()
                } finally {
                    skia.restoreToCount(save)
                }
            }
        }
    }
}
