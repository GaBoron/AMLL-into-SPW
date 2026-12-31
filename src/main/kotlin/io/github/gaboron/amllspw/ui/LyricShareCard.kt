package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import io.github.gaboron.amllspw.lyrics.LyricDocument
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.ceil
import kotlin.math.min

private val saltMark by lazy { recordPlayerIcon("salt_mark") }
private val amllMark by lazy { recordPlayerIcon("amll_mark") }

/** Measure in export pixels, independent of monitor scaling and the size of the preview. */
internal suspend fun layoutShareCard(song: LyricsPresentation, selection: LyricDocument,
    includeTranslation: Boolean, language: String, locales: LocaleList,
    template: ShareTemplate = ShareTemplate.CLASSIC,
    rowIds: List<Int> = selection.lines.indices.toList()): ShareCard {
    require(selection.lines.isNotEmpty())
    val density = Density(1f)
    val measurer = TextMeasurer(createFontFamilyResolver(), locales, density, LayoutDirection.Ltr, cacheSize = 32)
    fun measure(text: String, size: Int, bold: Boolean, width: Int = template.bodyWidth, single: Boolean = false): TextLayoutResult {
        val weight = if (bold) LyricFontWeight.BOLD else LyricFontWeight.MEDIUM
        val style = TextStyle(fontFamily = weight.family, fontWeight = weight.fontWeight,
            fontSize = size.sp, lineHeight = (size * 1.25f).sp)
        return measurer.measure(text, style, constraints = Constraints(maxWidth = width),
            maxLines = if (single) 1 else Int.MAX_VALUE, overflow = if (single) TextOverflow.Ellipsis else TextOverflow.Clip)
    }

    val pad = template.pad.toFloat()
    val metaX = template.metadata(0f, song.artwork != null).x
    val metaWidth = if (template.centered) template.bodyWidth else CARD_WIDTH - template.pad - metaX.toInt()
    val title = measure(song.title.ifBlank { "未知歌曲" }, 44, true, metaWidth, true)
    val artist = measure(song.artist.ifBlank { song.albumArtist.ifBlank { "未知歌手" } },
        38, false, metaWidth, true)
    val salt = measure("Salt Player", 34, true)
    val cross = measure("×", 34, false)
    val amll = measure("AMLL into SPW", 34, true)
    val fontSize = when (selection.lines.size) {
        1, 2 -> 108
        3, 4 -> 88
        in 5..10 -> 66
        else -> 50
    }
    val context = currentCoroutineContext()
    val weight = LyricFontWeight.BOLD
    val groups = layoutLyrics(selection, measurer, template.bodyWidth, fontSize.toFloat(),
        showSecondary = includeTranslation, romanization = false, translation = includeTranslation,
        typography = LyricTypography(weight, bundledFamily = weight.family),
        translationLanguage = language, prepareWordAnimation = false, includeRuby = false,
        centered = template.centered && selection.lines.none { it.duet }, orbit = false) { context.ensureActive() }
    // The player reserves trailing space between groups. Center the visible rows only.
    val bodyHeight = ceil(groups.last().top + groups.last().rowHeights.sum()).toInt()
    require(bodyHeight <= 32_000) { "图片过长，请减少所选行数或复制文本" }
    val height = maxOf(CARD_WIDTH, template.top + template.bottom + bodyHeight)
    val bodyTop = (height + template.top - template.bottom - bodyHeight) / 2f
    val rows = buildMap {
        for (group in groups) {
            context.ensureActive()
            var y = bodyTop + group.top
            group.rows.forEachIndexed { index, row ->
                put(rowIds[row.documentIndex], ShareRowLayout(row, pad + row.inset, y))
                y += group.rowHeights[index]
            }
        }
    }
    val ink = template.ink
    return ShareCard(template, height.toFloat(), rows) {
        drawShareDesign(template, song)
        val metaY = template.metadata(size.height, song.artwork != null).y
        val headerTop = metaY - (title.size.height + artist.size.height + 6) / 2f
        fun alignedX(layout: TextLayoutResult) = if (template.centered) metaX - layout.size.width / 2f else metaX
        drawText(title, ink, Offset(alignedX(title), headerTop))
        drawText(artist, ink.copy(alpha = .86f), Offset(alignedX(artist), headerTop + title.size.height + 6))
        val center = size.height - 86f
        val footerWidth = 44 + salt.size.width + 44 + cross.size.width + 64 + amll.size.width
        val start = if (template.centered) (CARD_WIDTH - footerWidth) / 2f else pad
        if (ink != Color.White) drawIntoCanvas {
            it.saveLayer(Rect(0f, center - 44f, size.width, center + 44f),
                Paint().apply { colorFilter = ColorFilter.tint(ink) })
        }
        val saltX = start + 44f
        val crossX = saltX + salt.size.width + 22f
        val markX = crossX + cross.size.width + 22f
        drawPlayerIcon(saltMark, start, center - 22f, Size(30.5f, 44f))
        drawText(salt, Color.White, Offset(saltX, center - salt.size.height / 2f))
        drawText(cross, Color.White, Offset(crossX, center - cross.size.height / 2f))
        // The three bands occupy x=14..66, y=22..58 of the original 80px tile.
        drawPlayerIcon(amllMark, markX - 14f, center - 40f, Size(80f, 80f))
        drawText(amll, Color.White, Offset(markX + 64f, center - amll.size.height / 2f))
        if (ink != Color.White) drawIntoCanvas { it.restore() }
    }
}

internal class ShareCard(
    val template: ShareTemplate,
    val height: Float,
    val rows: Map<Int, ShareRowLayout>,
    val drawFrame: DrawScope.() -> Unit,
) {
    suspend fun bitmap(): ImageBitmap {
        val ratio = min(1f, 16_000f / height)
        val bitmap = ImageBitmap(ceil(CARD_WIDTH * ratio).toInt(), ceil(height * ratio).toInt())
        val context = currentCoroutineContext()
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), Size(CARD_WIDTH.toFloat(), height)) {
            scale(ratio, pivot = Offset.Zero) {
                drawFrame()
                for (row in rows.values) {
                    context.ensureActive()
                    row.draw(this, template.ink)
                }
            }
        }
        return bitmap
    }
}

internal class ShareRowLayout(val line: LineLayout, val x: Float, val y: Float) {
    fun draw(scope: DrawScope, ink: Color, translationAlpha: Float = 1f) = with(scope) {
        drawText(line.main, ink, Offset(x, y))
        for (layer in line.content.auxiliary) {
            drawText(layer.layout, ink.copy(alpha = .78f * ink.alpha * translationAlpha), Offset(x, y + layer.top))
        }
    }
}
