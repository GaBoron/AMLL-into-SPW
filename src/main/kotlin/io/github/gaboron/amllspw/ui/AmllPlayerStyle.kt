// SPDX-License-Identifier: AGPL-3.0-only
// Layout and style rules ported from amll-dev/applemusic-like-lyrics react-full,
// revision 832bad5f16ec2a7f96d06707ef927c9a4d3713d3 (SteveXMH and AMLL contributors).
package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Rect
import kotlin.math.ceil

/** CSS viewport units, grid fractions and media queries shared by the native player components. */
internal data class AmllPlayerStyle(val width: Float, val height: Float,
    val infoTextHeight: Float? = null, val timeTextHeight: Float? = null,
    val vertical: Boolean = width < height, val immersive: Boolean = false,
    val hasCornerControls: Boolean = false, val original: Boolean = false, val pinnedVolume: Boolean = false,
    val spectrumVolume: Boolean = !original) {
    val volumeInset = if (pinnedVolume) PlayerBubbleStyle.inset.value else 0f
    val em = if (!vertical && height <= 768f) 12.8f else 16f
    val gap = if (height <= 768f) 2f else 8f
    val infoSize = maxOf(height * .02f, em)
    val smallInfoSize = maxOf(height * .02f, 16f).coerceAtMost(20f)
    val timeSize = maxOf(height * .012f, em * .8f)
    val edge = if (vertical) (width * .09f).coerceIn(16f, 96f) else if (width <= 480f) 20f else 3f * em
    val smallCover = (width * .16f).coerceIn(52f, 96f)
    val menuSize = when {
        vertical -> (width * .067f).coerceIn(32f, 44f)
        width <= 1000f -> maxOf(2f * em, minOf(width * .05f, height * .04f))
        else -> height * .035f
    }
    val cornerSize = if (vertical) menuSize else 40f
    val cornerInset = if (vertical) edge else em * 2f
    val cornerBottom = if (vertical) (height * .023f).coerceIn(12f, 32f) else 16f
    private val thumbRow = height * .04f
    val compactControls = width <= 1600f || height <= 1000f
    val bottomButton = if (compactControls) em * 3 else em * 4
    private val bottomRow = if (original) bottomButton else 48f
    private val controlsMargin = -8f + em * 1.75f
    private val horizontal = horizontalGrid()
    val coverSize = horizontal.cover
    val outerGutter = if (vertical) edge else maxOf(edge, (width * .45f - coverSize) / 2f)
    // Keep drawing room for lyric glow without adding a second inset to the visible content edges.
    val lyricDrawingPadding = minOf(32f, outerGutter * .5f)
    val lyricContentLeft = if (vertical) outerGutter else width * .45f + gap + outerGutter * .5f
    val lyricContentRight = width - outerGutter
    val lyricCanvasLeft = lyricContentLeft - lyricDrawingPadding
    val lyricCanvasWidth = lyricContentRight - lyricContentLeft + lyricDrawingPadding * 2f
    val coverTop = horizontal.drag + gap * 2f + thumbRow
    val coverCenter = coverTop + coverSize * .5f
    val controlsTop = coverTop + coverSize + gap + controlsMargin
    val controlsHeight = horizontal.controls
    val smallHeaderTop = (height * .08f).coerceIn(48f, 80f)
    val headerGap = (width * .024f).coerceIn(8f, 16f)
    val lyricTop = if (vertical) smallHeaderTop + smallCover + headerGap else maxOf(30f, coverTop - height * .04f)
    // Keep the entire spectrum hit area clear of the extension row, even with multiple panels.
    private val bottomInset = if (hasCornerControls) cornerBottom + cornerSize + 12f else cornerBottom + 8f
    val lyricBottom = height - if (!vertical) 48f else if (hasCornerControls) bottomInset else 0f
    val portraitButton = minOf((width - edge * 2f) / 5f, height * .1f, 96f).coerceAtLeast(0f)
    // A near-square window needs more of the available height for the artwork.
    private val rowGap = (height * .014f + (height - width) * .03f).coerceIn(6f, 42f)
    private val portraitControlsHeight = minimumControlsForButton(portraitButton) + 3f * rowGap
    private val portraitControlsTop = height - bottomInset - portraitControlsHeight
    val mediaScale = when {
        width <= 480f -> .5f
        height <= 512f -> 1f
        height <= 768f -> 1.5f
        height <= 1080f -> 2f
        else -> 3f
    }
    val playScale = when {
        width <= 480f -> .5f
        height <= 512f -> .5f
        height <= 768f -> .8f
        height <= 1080f -> 1.1f
        else -> 2f
    }

    private data class HorizontalGrid(val cover: Float, val drag: Float, val controls: Float)

    private fun minimumControlsForButton(button: Float): Float =
        maxOf(menuSize, infoTextHeight ?: infoSize * 2.5f) + 24f + (timeTextHeight ?: timeSize * 1.25f) +
            (if (height > 768f) 4f else 0f) + ceil(button) + volumeInset + if (spectrumVolume) PLAYER_SPECTRUM_HEIGHT_DP else 24f

    private fun minimumControls(cover: Float) = minimumControlsForButton(cover * .18f)
    val minimumControlsHeight get() = minimumControls(coverSize)

    private fun horizontalGrid(): HorizontalGrid {
        val preferred = minOf(height * (if (height <= 1000f) .45f else .5f), width * .38f)
        val fixed = thumbRow + bottomRow + gap * 5f + controlsMargin
        // CSS fr tracks have intrinsic minima. Reserve every control's height before
        // sharing the remaining space; only an over-constrained viewport reduces the cover.
        var cover = preferred
        val deficit = 30f + cover + minimumControls(cover) + fixed - height
        if (deficit > 0f) cover = (cover - deficit / 1.18f).coerceAtLeast(0f)
        val weights = floatArrayOf(.45f, 3f, if (original && height <= 768f) .2f else .3f)
        val minima = floatArrayOf(30f, minimumControls(cover), 0f)
        val tracks = FloatArray(3)
        val remaining = weights.indices.toMutableSet()
        var space = (height - fixed - cover).coerceAtLeast(0f)
        while (remaining.isNotEmpty()) {
            val fraction = space / remaining.sumOf { weights[it].toDouble() }.toFloat()
            val frozen = remaining.filter { weights[it] * fraction < minima[it] }
            if (frozen.isEmpty()) {
                remaining.forEach { tracks[it] = weights[it] * fraction }
                break
            }
            frozen.forEach {
                tracks[it] = minima[it]
                space -= minima[it]
                remaining.remove(it)
            }
        }
        return HorizontalGrid(cover, tracks[0], tracks[1])
    }
    fun cover(hiddenLyrics: Boolean): Rect {
        if (!vertical) {
            val left = if (hiddenLyrics) (width - coverSize) / 2f else outerGutter
            return Rect(left, coverTop, left + coverSize, coverTop + coverSize)
        }
        if (!hiddenLyrics) return Rect(edge, smallHeaderTop, edge + smallCover, smallHeaderTop + smallCover)
        val bottom = portraitControlsTop - (height * .035f).coerceIn(12f, 48f)
        if (immersive) {
            // Center-crop within the visible area on short windows, keeping the title clear.
            val top = ((bottom - width) * .5f).coerceAtLeast(0f)
            return Rect(0f, top, width, minOf(top + width, bottom).coerceAtLeast(top))
        }
        val size = minOf(width - edge * 2f, bottom - smallHeaderTop).coerceAtLeast(0f)
        val top = (smallHeaderTop + bottom - size) * .5f
        val x = (width - size) * .5f
        return Rect(x, top, x + size, top + size)
    }

    fun controls(cover: Rect): Rect = if (vertical)
        Rect(edge, portraitControlsTop, width - edge, height - bottomInset)
    else Rect(cover.left, controlsTop, cover.right, controlsTop + controlsHeight)
}
