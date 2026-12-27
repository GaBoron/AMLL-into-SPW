package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import io.github.gaboron.amllspw.lyrics.*
import io.github.gaboron.amllspw.timeline.WordAnimation
import kotlin.math.roundToInt

internal data class GlyphRegion(val bounds: Rect, val part: Int, val character: Int)
internal data class WordRegion(val word: LyricWord, val rects: List<Rect>, val rightToLeft: Boolean,
    val glyphs: List<GlyphRegion>, val characters: Int, val wordIndex: Int) {
    val partOffsets = FloatArray(rects.size)
    val totalWidth: Float
    init {
        var width = 0f
        rects.forEachIndexed { index, rect -> partOffsets[index] = width; width += rect.width }
        totalWidth = width
    }
}
internal data class LyricAuxiliaryText(val layout: TextLayoutResult, val translation: Boolean)
internal data class LyricAuxiliaryLayer(val layout: TextLayoutResult, val top: Float, val height: Float, val opacity: Float)
internal data class LyricRowContent(val baseline: Float, val auxiliary: List<LyricAuxiliaryLayer>)
internal data class LineLayout(
    val line: LyricLine,
    val documentIndex: Int,
    val main: TextLayoutResult,
    val words: List<WordRegion>,
    val auxiliary: List<LyricAuxiliaryText>,
    val height: Float,
    val rubyHeight: Float,
    val emPx: Float,
    val inset: Float = 0f,
    val rubyRuns: List<RubyRun> = emptyList(),
    val upperRomanization: TextLayoutResult? = null,
    val romanizationFirst: Boolean = false,
    val orbitLetters: OrbitLetters? = null,
) {
    val animation by lazy { WordAnimation(words.map { it.word }, IntArray(words.size) { words[it].characters }, line.background) }
    val baseBands by lazy { measureBaseBands() }
    val alignRight get() = main.layoutInput.style.textAlign == TextAlign.Right
    val sungSweep by lazy { SungSweep(this) }
    val content = LyricRowContent(rubyHeight + main.firstBaseline, buildList {
        var top = rubyHeight + main.size.height + 6f
        for (text in auxiliary) {
            val height = text.layout.size.height + 5f
            add(LyricAuxiliaryLayer(text.layout, top, height, 1f))
            top += height
        }
    })
    // Include word float/glow and upper annotations; auxiliary text owns separate effect layers.
    private val effectPadding = maxOf(emPx * 1.5f, MAX_LYRIC_BLUR_RADIUS * 3f)
    // Text is measured at the full column width for alignment and wrapping. Only
    // its ink extent needs a blur mask or intermediate layer, including in duets.
    private val textRows = (listOf(main) + listOfNotNull(upperRomanization))
        .flatMap { text -> (0 until text.lineCount).map { line -> text.getLineLeft(line) to text.getLineRight(line) } }
    // Backdrop sampling needs room for the word lift, but not the much larger glow.
    val backdropBounds by lazy {
        val pad = emPx * .4f
        org.jetbrains.skia.Rect.makeLTRB(
            (textRows.minOfOrNull { it.first } ?: 0f) - pad, rubyHeight - pad,
            (textRows.maxOfOrNull { it.second } ?: 0f) + pad, main.size.height + rubyHeight + pad)
    }
    val layerBounds = org.jetbrains.skia.Rect.makeLTRB(
        textRows.minOfOrNull { it.first }?.minus(effectPadding) ?: -effectPadding, -effectPadding,
        (textRows.maxOfOrNull { it.second } ?: 0f) + effectPadding, main.size.height + rubyHeight + effectPadding)
}
internal data class GroupLayout(val rows: List<LineLayout>, val top: Float, val height: Float,
    val rowHeights: List<Float> = rows.map { it.height }) {
    val startMs = rows.minOf { it.line.startMs }
    val endMs = rows.maxOf { it.line.endMs }
    fun activeAt(timeMs: Long) = timeMs >= startMs && timeMs < endMs
    val backgroundHeight = rows.indices.filter { rows[it].line.background }.sumOf { rowHeights[it].toDouble() }.toFloat()
}

internal fun layoutLyrics(document: LyricDocument, measurer: TextMeasurer, width: Int, fontSize: Float, showSecondary: Boolean, romanization: Boolean,
    translation: Boolean, typography: LyricTypography = LyricTypography(),
    translationLanguage: String = TranslationSelection.DEFAULT_LANGUAGE,
    prepareWordAnimation: Boolean = true,
    romanizationFirst: Boolean = false,
    original: Boolean = false,
    centered: Boolean = false,
    orbit: Boolean = centered,
    dialogue: Boolean = false,
    includeRuby: Boolean = true,
    japaneseRubyMode: JapaneseRubyMode = if (romanization) JapaneseRubyMode.ROMAN else JapaneseRubyMode.OFF,
    checkActive: () -> Unit = {}): List<GroupLayout> {
    var top = 0f
    val hasDuet = document.lines.any { it.duet }
    val display = document.displayLines(translationLanguage)
    val rowWidth = (width * if (hasDuet) .85f else 1f).roundToInt().coerceAtLeast(1)
    val groups = document.lines.withIndex().groupBy { it.value.group }.values
    return groups.sortedBy { rows -> rows.minOf { it.value.startMs } }.mapIndexed { groupIndex, rows ->
        checkActive()
        val layouts = rows.sortedBy { it.value.background }.map { (index, line) ->
            val size = if (!line.background) fontSize else (fontSize * .7f).coerceAtLeast(if (original) 10f else 0f)
            val (kanaRuby, romanRuby) = if (original || !includeRuby) emptyList<LyricAnnotation>() to display[index].ruby
                else display[index].ruby.partition { it.authoredKana }
            val visibility = if (original) RubyVisibility(romanization, includeRuby) else lineRubyVisibility(
                document, line, japaneseRubyMode, romanization, hasAuthoredKana = kanaRuby.isNotEmpty(),
            )
            val annotations = when {
                !includeRuby -> emptyList()
                original -> display[index].ruby
                visibility.showRoman -> romanRuby
                else -> emptyList()
            }
            val style = typography.textStyle(size).copy(lineHeight = (size * 1.24f).sp,
                textAlign = when {
                    centered -> TextAlign.Center
                    line.duet || (dialogue && !hasDuet && groupIndex % 2 == 1) -> TextAlign.Right
                    else -> TextAlign.Left
                })
            val text = line.text
            val furigana = when {
                !includeRuby -> emptyList()
                original -> line.furigana
                visibility.showFurigana -> (kanaRuby + line.furigana).sortedBy { it.start }
                else -> emptyList()
            }
            val ruby = if (annotations.isEmpty() && furigana.isEmpty()) null else
                layoutRubyLine(line, annotations, furigana, rowWidth, style, measurer)
            val wrapped = if (ruby == null) wrapLyricLine(line, rowWidth, style, measurer) else
                WrappedLyricText(ruby.main.layoutInput.text.text, ruby.offsets)
            val constraints = Constraints(minWidth = rowWidth, maxWidth = rowWidth)
            val main = ruby?.main ?: measurer.measure(AnnotatedString(wrapped.text), style, constraints = constraints)
            var offset = 0
            val regions = if (!prepareWordAnimation) emptyList() else line.words.mapIndexed { wordIndex, word ->
                val byRow = linkedMapOf<Int, Rect>()
                for (sourceOffset in offset until (offset + word.text.length).coerceAtMost(text.length)) {
                    val i = wrapped.offsets[sourceOffset]
                    val rect = main.getBoundingBox(i)
                    if (rect.width > 0) {
                        val row = main.getLineForOffset(i)
                        byRow[row] = byRow[row]?.let { Rect(minOf(it.left, rect.left), minOf(it.top, rect.top), maxOf(it.right, rect.right), maxOf(it.bottom, rect.bottom)) } ?: rect
                    }
                }
                val rtl = offset < text.length && main.getBidiRunDirection(wrapped.offsets[offset]) == androidx.compose.ui.text.style.ResolvedTextDirection.Rtl
                var character = 0
                val glyphs = Regex("\\X").findAll(word.text).mapNotNull { cluster ->
                    if (cluster.value.isBlank()) return@mapNotNull null
                    val positions = cluster.range.map { main.getBoundingBox(wrapped.offsets[offset + it]) }.filter { it.width > 0 }
                    if (positions.isEmpty()) return@mapNotNull null
                    val box = positions.reduce { a, b -> Rect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom)) }
                    val displayOffset = wrapped.offsets[offset + cluster.range.first]
                    val part = byRow.keys.indexOf(main.getLineForOffset(displayOffset))
                    // Full line boxes preserve descenders, but rounded neighbouring metrics can
                    // overlap by a pixel. Give that shared strip to the preceding row only.
                    val row = main.getLineForOffset(displayOffset)
                    val top = if (row == 0) main.getLineTop(row) else maxOf(main.getLineTop(row), main.getLineBottom(row - 1))
                    GlyphRegion(Rect(box.left, top, box.right, main.getLineBottom(row)), part, character++)
                }.distinctBy { it.bounds }.toList()
                offset += word.text.length
                WordRegion(word, byRow.values.toList(), rtl, glyphs, character, wordIndex)
            }
            val romanLine = line.romanization.takeIf { visibility.showRoman && (line.annotations.isEmpty() ||
                line.romanizationSyllables.any { syllable -> line.annotations.none { syllable in it.syllables } }) }.orEmpty()
            val subSize = if (original) maxOf(size * .5f, 10f) else size * typography.auxiliarySizeEm
            val subHeight = if (original) subSize * 1.5f else size * (typography.auxiliarySizeEm + .2f)
            val auxiliaryStyle = style.copy(fontSize = subSize.sp, lineHeight = subHeight.sp)
            val upper = if (line.romanizationAbove && romanLine.isNotBlank())
                measurer.measure(AnnotatedString(romanLine), auxiliaryStyle, constraints = constraints) else null
            val rubyHeight = upper?.let { it.size.height + 5f } ?: 0f
            val secondary = if (showSecondary) listOf(
                display[index].translation.takeIf { translation }.orEmpty() to true,
                romanLine.takeUnless { line.romanizationAbove }.orEmpty() to false,
            ).filter { it.first.isNotBlank() }.map { (text, isTranslation) ->
                LyricAuxiliaryText(measurer.measure(AnnotatedString(text), auxiliaryStyle, constraints = constraints), isTranslation)
            } else emptyList()
            LineLayout(line, index, main, regions, if (romanizationFirst) secondary.asReversed() else secondary,
                main.size.height + rubyHeight + secondary.sumOf { it.layout.size.height + 5 } + 10f, rubyHeight,
                ruby?.emPx ?: ((main.getLineBottom(0) - main.getLineTop(0)) / 1.24f),
                if (line.duet) (width - rowWidth).toFloat() else 0f, ruby?.runs.orEmpty(), upper, romanizationFirst,
                if (orbit && prepareWordAnimation) OrbitLetters(line, regions) else null)
        }
        val h = layouts.sumOf { it.height.toDouble() }.toFloat() +
            if (orbit) layouts.first().emPx * 1.14f else fontSize * .65f
        GroupLayout(layouts, top, h).also { top += h }
    }
}
