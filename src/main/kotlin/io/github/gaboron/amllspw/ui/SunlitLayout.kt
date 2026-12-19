package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/** Landscape coordinates in dp. The bottom controls stay put when the record moves. */
internal class SunlitLayout(style: AmllPlayerStyle, visible: Float) {
    private val w = style.width
    private val h = style.height
    private val left = w * .10f
    private val right = w * .54f
    val titleSize = maxOf(17f, h * .032f)
    val lyricSize = minOf(h * .034f, w * .031f).coerceAtLeast(17f)
    val button = minOf(w * .06f, (h * .055f).coerceAtLeast(34f))

    private val bottom = h - maxOf(8f, h * .012f)
    private val timelineHeight = 24f + (style.timeTextHeight ?: style.timeSize * 1.25f) +
        if (h > 768f) 4f else 0f
    private val timeline = Rect(.31f * w, bottom - timelineHeight, .69f * w, bottom)
    private val keysWidth = maxOf(button * 5.2f, w * .205f)
    private val keys = Rect((w - keysWidth) / 2, timeline.top - button, (w + keysWidth) / 2, timeline.top)
    private val volume = Rect(.04f * w, bottom - PLAYER_SPECTRUM_HEIGHT_DP - style.volumeInset,
        minOf(timeline.left - 8f, keys.left - 8f, maxOf(w * .24f, w * .04f + 148f)), bottom)

    private val headerTop = maxOf(40f, minOf(h * .16f, h * .24f - titleSize * 2.6f))
    private val header = Rect(left, headerTop, right, headerTop + titleSize * 2.6f)
    private val padding = style.lyricDrawingPadding
    val lyrics = Rect(left - padding, header.bottom + h * .012f, right + padding,
        minOf(h * .84f, minOf(keys.top, volume.top) - 8f))
    // Keep a bilingual row clear of the upper fade even in a short window.
    val focus = (100f / lyrics.height.coerceAtLeast(1f)).coerceIn(.26f, .40f)

    private val diameter = minOf(h, w * .60f)
    private val discLeft = w - minOf(w * .10f + diameter / 2, diameter * .8f)
    private val discBottom = minOf(.72f * h, .85f * diameter)
    private val cropped = Rect(discLeft, discBottom - diameter, discLeft + diameter, discBottom)
    private val gap = maxOf(8f, h * .026f)
    private val labelWidth = minOf(w * .64f, maxOf(240f, h * .52f))
    private val label = Rect((w - labelWidth) / 2, keys.top - gap - header.height,
        (w + labelWidth) / 2, keys.top - gap)
    private val side = minOf(h * .60f, label.top - gap - 40f).coerceAtLeast(0f)
    private val top = (label.top - gap - side).coerceAtLeast(0f)
    val disc = lerp(Rect((w - side) / 2, top, (w + side) / 2, top + side), cropped, visible)

    // Fade each title in place, so it never travels over the lyrics or the moving jacket.
    val lyricAlpha = ((visible - .72f) / .28f).coerceIn(0f, 1f)
    private val labelAlpha = (1f - visible / .32f).coerceIn(0f, 1f)

    @Composable
    fun Controls(info: @Composable () -> Unit, progress: @Composable () -> Unit,
        transport: @Composable () -> Unit, speakers: @Composable () -> Unit) {
        fun Rect.frame() = Modifier.offset(left.dp, top.dp).size(width.dp, height.dp)
        if (lyricAlpha > 0f || labelAlpha > 0f) {
            val bounds = if (lyricAlpha > 0f) header else label
            Box(bounds.frame().graphicsLayer { alpha = maxOf(lyricAlpha, labelAlpha) },
                contentAlignment = Alignment.CenterStart) { info() }
        }
        Box(timeline.frame()) { progress() }
        Box(keys.frame()) { transport() }
        Box(volume.frame(), contentAlignment = Alignment.Center) { speakers() }
    }
}
