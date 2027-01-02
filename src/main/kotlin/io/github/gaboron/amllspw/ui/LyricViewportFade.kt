package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.skiaCanvas
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.RTreeFactory
import org.jetbrains.skia.Rect as SkiaRect

internal fun lyricViewportInRow(size: Size, origin: Offset, scale: Float, pivot: Offset): SkiaRect {
    val inverse = 1f / scale.coerceAtLeast(.001f)
    return SkiaRect.makeLTRB(
        (-origin.x - pivot.x) * inverse + pivot.x,
        (-origin.y - pivot.y) * inverse + pivot.y,
        (size.width - origin.x - pivot.x) * inverse + pivot.x,
        (size.height - origin.y - pivot.y) * inverse + pivot.y,
    )
}

/** Reusable native recording objects and cached edge gradient for per-frame lyric fade. */
internal class LyricViewportFadeState : AutoCloseable {
    private val recorder = PictureRecorder()
    private val tree = RTreeFactory()
    private val drawScope = CanvasDrawScope()
    private var cachedHeight = Float.NaN
    private var cachedOriginal = false
    private var cachedPortrait = false
    private var cachedTop = 0f
    private var cachedBottom = 0f
    private var cachedFade: Brush? = null
    private var closed = false

    fun draw(scope: DrawScope, original: Boolean, portrait: Boolean, content: DrawScope.() -> Unit) {
        if (closed) return
        val size = scope.size
        if (size.width <= 0f || size.height <= 0f) return
        val native = scope.drawContext.canvas.skiaCanvas
        val viewport = SkiaRect.makeWH(size.width, size.height)
        val recording = recorder.beginRecording(viewport, tree)
        drawScope.draw(scope, scope.layoutDirection, recording.asComposeCanvas(), size) { content() }
        recorder.finishRecordingAsPicture().use { picture ->
            val fade = fadeBrush(size.height, original, portrait)
            val top = cachedTop
            val bottom = cachedBottom
            fun play(bounds: SkiaRect, faded: Boolean) {
                native.save()
                try {
                    native.clipRect(bounds)
                    if (faded) native.saveLayer(bounds, null)
                    try {
                        native.drawPicture(picture)
                        if (faded) scope.drawRect(fade, blendMode = BlendMode.DstIn)
                    } finally { if (faded) native.restore() }
                } finally { native.restore() }
            }
            play(SkiaRect.makeLTRB(0f, top * size.height, size.width, (1f - bottom) * size.height), false)
            play(SkiaRect.makeLTRB(0f, 0f, size.width, top * size.height), true)
            if (bottom > 0f) play(SkiaRect.makeLTRB(0f, (1f - bottom) * size.height, size.width, size.height), true)
        }
    }

    private fun fadeBrush(height: Float, original: Boolean, portrait: Boolean): Brush {
        cachedFade?.takeIf {
            cachedHeight == height && cachedOriginal == original && cachedPortrait == portrait
        }?.let { return it }
        val top = if (original) .1f else (48f / height).coerceIn(0f, .4f)
        val bottom = if (original) (if (portrait) 0f else .1f) else (80f / height).coerceIn(0f, .4f)
        val brush = if (original) Brush.verticalGradient(
            0f to Color.Transparent, top to Color.White, .9f to Color.White,
            1f to if (portrait) Color.White else Color.Transparent,
        ) else Brush.verticalGradient(
            0f to Color.Transparent,
            top * .25f to Color.White.copy(alpha = .15625f),
            top * .75f to Color.White.copy(alpha = .84375f),
            top to Color.White,
            (1f - bottom) to Color.White,
            (1f - bottom * .75f) to Color.White.copy(alpha = .84375f),
            (1f - bottom * .25f) to Color.White.copy(alpha = .15625f),
            1f to Color.Transparent,
        )
        cachedHeight = height
        cachedOriginal = original
        cachedPortrait = portrait
        cachedTop = top
        cachedBottom = bottom
        cachedFade = brush
        return brush
    }

    override fun close() {
        if (closed) return
        closed = true
        tree.close()
        recorder.close()
    }
}

/** Fade the completed, already-blurred pixels at the viewport edge, including wrapped rows. */
internal fun DrawScope.withLyricViewportFade(
    original: Boolean = false,
    portrait: Boolean = false,
    state: LyricViewportFadeState? = null,
    content: DrawScope.() -> Unit,
) {
    if (state != null) {
        state.draw(this, original, portrait, content)
        return
    }
    LyricViewportFadeState().use { it.draw(this, original, portrait, content) }
}
