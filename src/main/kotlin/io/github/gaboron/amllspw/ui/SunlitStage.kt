package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.skiaCanvas
import io.github.gaboron.amllspw.diagnostics.AmllLog
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.Surface

internal val sunlitGold = Color(0xffefbd27)
// A deeper shade of the vinyl stays legible on the pale background.
internal val sunlitLyric = Color(0xff995b00)

@Composable
internal fun SunlitBackdrop() {
    Canvas(Modifier.fillMaxSize()) {
        drawRect(Brush.linearGradient(listOf(Color(0xffe8e8ec), Color(0xffdedee4))))
    }
}

private class Pressing(val pigment: Image, val reflections: Image)
private val sampling = FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR)

private fun RuntimeShaderBuilder.bake(edge: Int, pigment: Boolean): Image {
    uniform("radius", edge / 2f)
    uniform("pigment", if (pigment) 1 else 0)
    return Surface.makeRasterN32Premul(edge, edge).use { surface ->
        makeShader().use { shader ->
            Paint().use { paint ->
                paint.shader = shader
                surface.canvas.drawPaint(paint)
            }
        }
        surface.makeImageSnapshot()
    }
}

// Bake once on the resource worker. The fine cuts need more resolution than the pigment.
// Playback and resizing then sample the same two mip-filtered images.
private val pressing = PlayerRenderResource {
    runCatching {
        val stream = checkNotNull(Pressing::class.java.getResourceAsStream("/player/sunlit.sksl"))
        val source = stream.bufferedReader().use { it.readText() }
        RuntimeEffect.makeForShader(source).use { effect ->
            RuntimeShaderBuilder(effect).use { builder ->
                Pressing(builder.bake(896, pigment = true), builder.bake(1536, pigment = false))
            }
        }
    }.onFailure { AmllLog.warn("彩胶纹理不可用", it) }.getOrThrow()
}

private fun angle(ms: Long) = (ms % 30_000L) * .012f

@Composable
internal fun Modifier.sunlitRecord(position: () -> Long): Modifier {
    val material = pressing.rememberValue()
    return drawBehind {
        val factor = size.minDimension / 1000f
        if (factor <= 0f) return@drawBehind
        scale(factor, factor, Offset.Zero) {
            // Warm light passes through the raised edge and lands inside the cast shadow.
            val shadow = Offset(492f, 516f)
            drawCircle(Brush.radialGradient(.84f to Color(0x49241b11), .90f to Color(0x202c2113),
                .95f to Color(0x092c2113), 1f to Color(0x002c2113), center = shadow, radius = 566f), 566f, shadow)
            val light = Offset(478f, 532f)
            drawCircle(Brush.radialGradient(.87f to Color(0x3affc126), .93f to Color(0x24ffc126),
                1f to Color(0x00ffc126), center = light, radius = 535f), 535f, light)
            drawCircle(Brush.radialGradient(.60f to Color(0xffd29428), .71f to Color(0xffedc65a),
                .97f to Color(0xfff3d373), 1f to Color(0xffb27c30), center = stageCenter, radius = 500f),
                500f, stageCenter)
        }
    }.clip(CircleShape).drawBehind {
        if (material == null || size.isEmpty()) return@drawBehind
        val target = SkiaRect.makeWH(size.minDimension, size.minDimension)
        fun layer(image: Image) {
            val source = SkiaRect.makeWH(image.width.toFloat(), image.height.toFloat())
            // The full image can use mipmaps, including on the compact player thumbnail.
            drawContext.canvas.skiaCanvas.drawImageRect(image, source, target, sampling, null, strict = false)
        }
        // The dye travels with the label, but the reflection is tied to the light source.
        rotate(angle(position())) { layer(material.pigment) }
        layer(material.reflections)
    }
}

private val sunlitLabel = Path().apply { addOval(Rect(stageCenter, 302f)) }

internal fun DrawScope.drawSunlitDisc(art: ImageBitmap?, ms: Long) {
    val c = stageCenter
    rotate(angle(ms), c) {
        clipPath(sunlitLabel) { drawJacket(art, 198, 198, 604) }
    }
    // Slightly recessed paper label, with the bevel lit from the top right.
    drawCircle(Brush.linearGradient(listOf(Color(0x13ffffff), Color.Transparent, Color(0x190e0700)),
        Offset(687f, 235f), Offset(315f, 765f)), 302f, c)
    drawCircle(Color(0x5c35220d), 302f, c, style = Stroke(1.8f))
    drawCircle(Color(0x18ffffff), 292f, c, style = Stroke(1.4f))
    drawCircle(Color(0x38000000), 72f, c, style = Stroke(2f))
    drawCircle(Color(0x22ffffff), 74f, c, style = Stroke(1.5f))
    drawCircle(Color(0xadfff3cd), 12f, c)
    drawCircle(Color(0xff47361f), 10f, c)
    drawCircle(Color(0xffdad9dd), 8.5f, c + Offset(-.5f, 1.5f))
}
