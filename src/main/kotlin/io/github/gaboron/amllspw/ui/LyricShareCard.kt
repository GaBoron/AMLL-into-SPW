package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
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

private const val WIDTH = 1080
private const val PAD = 64
private const val COVER = 128
private const val BODY = WIDTH - PAD * 2
private val saltMark by lazy { recordPlayerIcon("salt_mark") }
private val amllMark by lazy { recordPlayerIcon("amll_mark") }

/** Measure in export pixels, independent of monitor scaling and the size of the preview. */
internal suspend fun renderLyricCard(song: LyricsPresentation, selection: LyricDocument,
    includeTranslation: Boolean, language: String, locales: LocaleList): ImageBitmap {
    require(selection.lines.isNotEmpty())
    val density = Density(1f)
    val measurer = TextMeasurer(createFontFamilyResolver(), locales, density, LayoutDirection.Ltr, cacheSize = 32)
    fun measure(text: String, size: Int, bold: Boolean, width: Int = BODY, single: Boolean = false): TextLayoutResult {
        val weight = if (bold) LyricFontWeight.BOLD else LyricFontWeight.MEDIUM
        val style = TextStyle(fontFamily = weight.family, fontWeight = weight.fontWeight,
            fontSize = size.sp, lineHeight = (size * 1.25f).sp)
        return measurer.measure(text, style, constraints = Constraints(maxWidth = width),
            maxLines = if (single) 1 else Int.MAX_VALUE, overflow = if (single) TextOverflow.Ellipsis else TextOverflow.Clip)
    }

    val titleX = if (song.artwork == null) PAD else PAD + COVER + 36
    val title = measure(song.title.ifBlank { "未知歌曲" }, 44, true, WIDTH - PAD - titleX, true)
    val artist = measure(song.artist.ifBlank { song.albumArtist.ifBlank { "未知歌手" } },
        38, false, WIDTH - PAD - titleX, true)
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
    val groups = layoutLyrics(selection, measurer, BODY, fontSize.toFloat(),
        showSecondary = includeTranslation, romanization = false, translation = includeTranslation,
        typography = LyricTypography(weight, bundledFamily = weight.family),
        translationLanguage = language, prepareWordAnimation = false, includeRuby = false) { context.ensureActive() }
    // The player reserves trailing space between groups. Center the visible rows only.
    val bodyHeight = ceil(groups.last().top + groups.last().rowHeights.sum()).toInt()
    require(bodyHeight <= 32_000) { "图片过长，请减少所选行数或复制文本" }
    val height = maxOf(WIDTH, 440 + bodyHeight)
    val ratio = min(1f, 16_000f / height)
    val bitmap = ImageBitmap(ceil(WIDTH * ratio).toInt(), ceil(height * ratio).toInt())
    val base = Color(song.palette.firstOrNull() ?: 0xff283653.toInt())
    val accent = Color(song.palette.lastOrNull() ?: base.toArgb())
    val background = Brush.linearGradient(listOf(lerp(base, Color.Black, .32f), accent),
        Offset.Zero, Offset(WIDTH.toFloat(), height.toFloat()))
    CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(bitmap), Size(WIDTH.toFloat(), height.toFloat())) {
        scale(ratio, pivot = Offset.Zero) {
            drawRect(background)
            val pad = PAD.toFloat()
            song.artwork?.let { cover ->
                val edge = min(cover.width, cover.height)
                val mask = Path().apply { addRoundRect(RoundRect(pad, pad, pad + COVER, pad + COVER, 24f, 24f)) }
                clipPath(mask) {
                    drawImage(cover, IntOffset((cover.width - edge) / 2, (cover.height - edge) / 2),
                        IntSize(edge, edge), IntOffset(PAD, PAD), IntSize(COVER, COVER), filterQuality = FilterQuality.High)
                }
            }
            val headerTop = pad + (COVER - title.size.height - artist.size.height - 6) / 2f
            drawText(title, Color.White, Offset(titleX.toFloat(), headerTop))
            drawText(artist, Color.White.copy(alpha = .86f), Offset(titleX.toFloat(), headerTop + title.size.height + 6))
            val bodyTop = (height - bodyHeight) / 2f + 36f
            for (group in groups) {
                context.ensureActive()
                var y = bodyTop + group.top
                group.rows.forEachIndexed { index, row ->
                    val x = pad + row.inset
                    drawText(row.main, Color.White, Offset(x, y))
                    for (layer in row.content.auxiliary) {
                        drawText(layer.layout, Color.White.copy(alpha = .78f), Offset(x, y + layer.top))
                    }
                    y += group.rowHeights[index]
                }
            }
            val center = height - pad - 22f
            val saltX = pad + 44f
            val crossX = saltX + salt.size.width + 22f
            val markX = crossX + cross.size.width + 22f
            drawPlayerIcon(saltMark, pad, center - 22f, Size(30.5f, 44f))
            drawText(salt, Color.White, Offset(saltX, center - salt.size.height / 2f))
            drawText(cross, Color.White, Offset(crossX, center - cross.size.height / 2f))
            // The three bands occupy x=14..66, y=22..58 of the original 80px tile.
            drawPlayerIcon(amllMark, markX - 14f, center - 40f, Size(80f, 80f))
            drawText(amll, Color.White, Offset(markX + 64f, center - amll.size.height / 2f))
        }
    }
    return bitmap
}
