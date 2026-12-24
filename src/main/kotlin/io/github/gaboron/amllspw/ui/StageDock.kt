package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp

/** Landscape stages with independent artwork, title and bottom transport. */
internal abstract class StageDock(style: AmllPlayerStyle) {
    protected val w = style.width
    protected val h = style.height
    abstract val titleSize: Float
    abstract val lyricSize: Float
    abstract val lyrics: Rect
    abstract val focus: Float
    abstract val cover: Rect
    abstract val lyricAlpha: Float
    val button = minOf(w * .06f, (h * .055f).coerceAtLeast(34f))

    private val bottom = h - maxOf(8f, h * .012f)
    private val timelineHeight = 24f + (style.timeTextHeight ?: style.timeSize * 1.25f) +
        if (h > 768f) 4f else 0f
    private val timeline = Rect(.31f * w, bottom - timelineHeight, .69f * w, bottom)
    private val keysWidth = maxOf(button * 5.2f, w * .205f)
    protected val keys = Rect((w - keysWidth) / 2, timeline.top - button, (w + keysWidth) / 2, timeline.top)
    protected val volume = Rect(.04f * w, bottom - PLAYER_SPECTRUM_HEIGHT_DP - style.volumeInset,
        minOf(timeline.left - 8f, keys.left - 8f, maxOf(w * .24f, w * .04f + 148f)), bottom)

    protected fun Rect.frame() = Modifier.offset(left.dp, top.dp).size(width.dp, height.dp)

    @Composable
    protected abstract fun Header(info: @Composable () -> Unit)

    @Composable
    fun Controls(info: @Composable () -> Unit, progress: @Composable () -> Unit,
        transport: @Composable () -> Unit, speakers: @Composable () -> Unit) {
        Header(info)
        Box(timeline.frame()) { progress() }
        Box(keys.frame()) { transport() }
        Box(volume.frame(), contentAlignment = Alignment.Center) { speakers() }
    }
}
