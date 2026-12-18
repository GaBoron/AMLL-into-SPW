package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.Image
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.platform.LocalDensity
import org.jetbrains.skia.Data
import org.jetbrains.skia.Picture
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.Rect
import org.jetbrains.skia.svg.SVGDOM
import org.jetbrains.skia.svg.SVGLengthUnit

internal val LocalPlayerColor = staticCompositionLocalOf { Color.White }

private val playerIcons = listOf(
    "icon_play", "icon_pause", "icon_rewind", "icon_forward", "icon_more", "queue",
    "icon_speaker", "icon_speaker_3", "sequence", "repeat", "repeat-active", "repeat-one-active",
    "shuffle", "shuffle-active", "lyrics_on", "lyrics_off", "airplay", "lossless",
).associateWith { name -> PlayerRenderResource { recordPlayerIcon(name) } }

internal fun preloadPlayerIcons(checkActive: () -> Unit) {
    for (icon in playerIcons.values) {
        checkActive()
        icon.preload()
    }
}

/** Original react-full SVG assets; currentColor is supplied by Compose instead of the CSS cascade. */
@Composable
internal fun PlayerIcon(name: String, description: String?, modifier: Modifier = Modifier, alpha: Float = 1f) {
    val density = LocalDensity.current.density
    val icon = playerIcons.getValue(name).rememberValue()
    val painter = remember(icon, density) {
        object : Painter() {
            override val intrinsicSize = icon?.size?.times(density) ?: Size.Unspecified

            override fun DrawScope.onDraw() {
                if (icon == null) return
                drawPlayerIcon(icon, 0f, 0f, size)
            }
        }
    }
    Image(painter, description, modifier, colorFilter = ColorFilter.tint(LocalPlayerColor.current), alpha = alpha)
}

internal data class PlayerIconDrawing(val size: Size, val picture: Picture)

internal fun DrawScope.drawPlayerIcon(icon: PlayerIconDrawing, left: Float, top: Float, size: Size) {
    drawIntoCanvas {
        val canvas = it.skiaCanvas
        canvas.save()
        try {
            canvas.translate(left, top)
            canvas.scale(size.width / icon.size.width, size.height / icon.size.height)
            canvas.drawPicture(icon.picture)
        } finally {
            canvas.restore()
        }
    }
}

internal fun recordPlayerIcon(name: String): PlayerIconDrawing {
    val svg = checkNotNull(AmllPlayerStyle::class.java.getResourceAsStream("/player/$name.svg"))
        .bufferedReader().use { it.readText() }.replace("currentColor", "#ffffff")
    return Data.makeFromBytes(svg.encodeToByteArray()).use { data ->
        SVGDOM(data).use { dom ->
            val root = checkNotNull(dom.root)
            val size = Size(root.width.withUnit(SVGLengthUnit.PX).value, root.height.withUnit(SVGLengthUnit.PX).value)
            require(size.width > 0f && size.height > 0f)
            // Record once at its intrinsic aspect ratio. The immutable picture scales at
            // draw time and is shared with the duplicate source glyph inside menu morphs.
            PictureRecorder().use { recorder ->
                dom.render(recorder.beginRecording(Rect.makeWH(size.width, size.height)))
                PlayerIconDrawing(size, recorder.finishRecordingAsPicture())
            }
        }
    }
}
