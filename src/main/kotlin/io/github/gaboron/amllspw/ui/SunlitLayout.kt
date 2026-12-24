package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.graphicsLayer

/** Landscape coordinates in dp. The bottom controls stay put when the record moves. */
internal class SunlitLayout(style: AmllPlayerStyle, visible: Float) : StageDock(style) {
    private val left = w * .10f
    private val right = w * .54f
    override val titleSize = maxOf(17f, h * .032f)
    override val lyricSize = minOf(h * .034f, w * .031f).coerceAtLeast(17f)
    private val headerTop = maxOf(40f, minOf(h * .16f, h * .24f - titleSize * 2.6f))
    private val header = Rect(left, headerTop, right, headerTop + titleSize * 2.6f)
    private val padding = style.lyricDrawingPadding
    override val lyrics = Rect(left - padding, header.bottom + h * .012f, right + padding,
        minOf(h * .84f, minOf(keys.top, volume.top) - 8f))
    // Keep a bilingual row clear of the upper fade even in a short window.
    override val focus = (100f / lyrics.height.coerceAtLeast(1f)).coerceIn(.26f, .40f)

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
    override val cover = lerp(Rect((w - side) / 2, top, (w + side) / 2, top + side), cropped, visible)

    // Fade each title in place, so it never travels over the lyrics or the moving jacket.
    override val lyricAlpha = ((visible - .72f) / .28f).coerceIn(0f, 1f)
    private val labelAlpha = (1f - visible / .32f).coerceIn(0f, 1f)

    @Composable
    override fun Header(info: @Composable () -> Unit) {
        if (lyricAlpha > 0f || labelAlpha > 0f) {
            val bounds = if (lyricAlpha > 0f) header else label
            Box(bounds.frame().graphicsLayer { alpha = maxOf(lyricAlpha, labelAlpha) },
                contentAlignment = Alignment.CenterStart) { info() }
        }
    }
}
