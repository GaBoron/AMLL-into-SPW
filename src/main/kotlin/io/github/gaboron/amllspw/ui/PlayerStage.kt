package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import io.github.gaboron.amllspw.cover.ImmersiveInk

internal enum class PlayerStage(val key: String, foreground: Color = Color.White, val centered: Boolean = false) {
    DEFAULT("default"),
    VINYL("vinyl", Color(0xffffedce), centered = true),
    TAPE("tape", Color(0xff25231f)),
    PRISM("prism", Color(0xffe3faff)),
    NEON("neon", Color(0xffdbfaff)),
    POSTER("poster", centered = true),
    ORRERY("orrery", Color(0xffe5fff8)),
    COMIC("comic", Color(0xff181429)),
    HARBOR("harbor", Color(0xffdcf6ff), centered = true),
    SUNLIT("sunlit", Color(0xff212128)),
    VECTOR("vector", Color(0xffeffbff)),
    COLLECTION("collection", Color(0xff52223f)),
    PEACH("peach", Color(0xff743638));

    val spectrumArtwork get() = this == NEON || this == PRISM || this == VECTOR || this == COLLECTION || this == PEACH

    val controls = ImmersiveInk(
        foreground.toArgb(), foreground.copy(alpha = .76f).toArgb(),
        foreground.copy(alpha = .26f).toArgb(), foreground.copy(alpha = .34f).toArgb(),
        foreground.toArgb(), if (foreground.luminance() < .5f) Color.White.toArgb() else Color.Black.toArgb(),
    )

    companion object {
        const val ORIGINAL_KEY = "original"

        fun fromPreference(value: String) = entries.firstOrNull { it.key == value } ?: DEFAULT
    }
}

internal fun AmllPlayerStyle.immersivePlayerCover(hidden: Boolean): Rect {
    val centered = hidden || vertical
    val side = when {
        hidden -> minOf(width, height) * .72f
        vertical -> minOf(width * .64f, height * .32f)
        else -> minOf(width * .36f, height * .72f)
    }
    val left = width * (if (centered) .5f else .225f) - side / 2
    val top = if (vertical && !hidden) height * .07f else (height - side) / 2
    return Rect(left, top, left + side, top + side)
}

internal class StageLayout(style: AmllPlayerStyle, stage: PlayerStage, visible: Float, immersivePlayer: Boolean = false) {
    val dock = if (style.vertical || immersivePlayer) null else when (stage) {
        PlayerStage.PEACH -> PeachLayout(style, visible)
        PlayerStage.SUNLIT -> SunlitLayout(style, visible)
        PlayerStage.VECTOR -> VectorLayout(style, visible)
        PlayerStage.COLLECTION -> CollectionLayout(style, visible)
        else -> null
    }
    val cover: Rect
    val controls: Rect
    val lyrics: Rect
    val focus: Float
    val fontSize: Float

    init {
        val full = style.cover(true)
        val normal = style.cover(false)
        val column = Rect(style.lyricCanvasLeft, style.lyricTop,
            style.lyricCanvasLeft + style.lyricCanvasWidth, style.lyricBottom)
        val width = style.width
        val height = style.height
        val standardSize = maxOf(height * .05f, width * .025f, 14f)
        fun Rect.mirror() = Rect(width - right, top, width - left, bottom)
        if (immersivePlayer) {
            cover = lerp(style.immersivePlayerCover(true), style.immersivePlayerCover(false), visible)
            controls = Rect.Zero
            lyrics = Rect(column.left, height * .06f, column.right, height * .94f)
            focus = .5f
            fontSize = standardSize
        } else if (dock != null) {
            cover = dock.cover
            controls = Rect(0f, 0f, width, height)
            lyrics = dock.lyrics
            focus = dock.focus
            fontSize = dock.lyricSize
        } else if ((stage == PlayerStage.POSTER || stage == PlayerStage.HARBOR) && !style.vertical) {
            val dockHeight = style.controlsHeight.coerceAtMost(style.minimumControlsHeight + 12f)
            val bottom = height - 26f
            val top = bottom - dockHeight
            val side = minOf(dockHeight, width * .17f)
            val gap = side * .18f
            val dockWidth = minOf(width * .62f, height * 1.1f).coerceAtLeast(style.coverSize + side + gap)
            val left = (width - dockWidth) * .5f
            val y = top + (dockHeight - side) * .5f
            cover = lerp(full, Rect(left, y, left + side, y + side), visible)
            controls = lerp(style.controls(full), Rect(left + side + gap, top, width - left, bottom), visible)
            lyrics = Rect(width * .09f, maxOf(36f, height * .065f), width * .91f, top - 10f)
            focus = if (stage == PlayerStage.HARBOR) .47f else .53f
            fontSize = standardSize * if (stage == PlayerStage.HARBOR) 1.12f else 1.36f
        } else {
            val flip = stage == PlayerStage.TAPE || stage == PlayerStage.COMIC
            cover = lerp(full, if (flip) normal.mirror() else normal, visible)
            controls = style.controls(cover)
            lyrics = if (flip) column.mirror() else column
            focus = if (stage == PlayerStage.DEFAULT)
                ((style.coverCenter - column.top) / column.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
            else .46f
            fontSize = standardSize
        }
    }
}
