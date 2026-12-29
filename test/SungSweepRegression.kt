package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.rememberTextMeasurer
import io.github.gaboron.amllspw.lyrics.JapaneseRubyMode
import io.github.gaboron.amllspw.lyrics.LyricAnnotation
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricEngine
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricMetadata
import io.github.gaboron.amllspw.lyrics.LyricSyllable
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.ui.*
import org.jetbrains.skia.Bitmap
import kotlin.math.abs

private data class Mark(val row: Int, val left: Float, val right: Float)

private fun LineLayout.marks(ms: Long) = buildList {
    sungSweep.forEachSpan(ms) { row, left, right -> add(Mark(row, left, right)) }
}

@OptIn(ExperimentalComposeUiApi::class)
internal fun verifySungSweep() {
    val scene = ImageComposeScene(width = 500, height = 400) {
        val measurer = rememberTextMeasurer()
        fun layout(vararg words: LyricWord, width: Int = 440): LineLayout {
            val line = LyricLine(0, 5000, words.toList())
            val doc = LyricDocument(listOf(line), LyricDocument.Origin.TTML)
            return layoutLyrics(doc, measurer, width, 36f, false, true, false).single().rows.single()
        }
        val song = LyricDocument(listOf(LyricLine(0, 4000, listOf(
            LyricWord("食", 0, 1000), LyricWord("べる", 1000, 2000),
            LyricWord("食", 2000, 3000), LyricWord("べる", 3000, 4000)
        ))), LyricDocument.Origin.HOST)
        val supplied = song.copy(lines = listOf(song.lines.single().copy(romanization = "taberu taberu")))
        val kanaOnly = LyricEngine.prepare(supplied, false, false, false, false, emptyList(), furigana = true)
        val row = layoutLyrics(kanaOnly, measurer, 440, 36f, true, true, false,
            japaneseRubyMode = JapaneseRubyMode.BOTH).single().rows.single()
        check(row.upperRomanization == null && row.rubyRuns.map { it.syllable.text } == listOf("た", "た"))
        check(row.auxiliary.single().layout.layoutInput.text.text == "taberu taberu")
        val dual = LyricEngine.prepare(song, false, true, false, false, emptyList(), furigana = true)
        val mixed = song.copy(lines = listOf(song.lines.single().copy(words =
            song.lines.single().words.mapIndexed { index, word -> if (index == 0) word.copy(ruby = "ta") else word }
        )))
        val prepared = LyricEngine.prepare(mixed, false, true, false, false, emptyList(), furigana = true)
        fun renderRuby(
            doc: LyricDocument,
            romanization: Boolean,
            mode: JapaneseRubyMode,
        ) = layoutLyrics(
            doc, measurer, 440, 36f, true, romanization, false,
            japaneseRubyMode = mode,
        ).single().rows.single()

        // Master romanization switch hides all romanization/romaji while preserving Japanese furigana.
        val onlyKana = renderRuby(kanaOnly, false, JapaneseRubyMode.FURIGANA)
        check(onlyKana.auxiliary.isEmpty() && onlyKana.upperRomanization == null)
        check(onlyKana.rubyRuns.map { it.syllable.text } == listOf("た", "た"))
        val onlyRoman = renderRuby(kanaOnly, true, JapaneseRubyMode.ROMAN)
        check(onlyRoman.rubyRuns.isEmpty() && onlyRoman.auxiliary.single().layout.layoutInput.text.text == "taberu taberu")
        val masterOffBoth = renderRuby(kanaOnly, false, JapaneseRubyMode.BOTH)
        check(masterOffBoth.auxiliary.isEmpty() && masterOffBoth.upperRomanization == null)
        check(masterOffBoth.rubyRuns.map { it.syllable.text } == listOf("た", "た"))
        val noJapaneseRuby = renderRuby(kanaOnly, true, JapaneseRubyMode.OFF)
        check(noJapaneseRuby.rubyRuns.isEmpty() && noJapaneseRuby.auxiliary.isEmpty() && noJapaneseRuby.upperRomanization == null)
        val mixedKana = LyricEngine.prepare(mixed, false, false, false, false, emptyList(), furigana = true)
        check(renderRuby(mixedKana, true, JapaneseRubyMode.FURIGANA).rubyRuns.map { it.syllable.text } == listOf("た", "た"))
        val preparedRoman = renderRuby(prepared, true, JapaneseRubyMode.ROMAN).rubyRuns.map { it.syllable.text }
        check(preparedRoman.count { it == "ta" } == 2 && "be" in preparedRoman && "ru" in preparedRoman)
        check(renderRuby(prepared, false, JapaneseRubyMode.ROMAN).rubyRuns.isEmpty())
        check(renderRuby(prepared, true, JapaneseRubyMode.FURIGANA).rubyRuns.map { it.syllable.text } == listOf("た", "た"))
        check(renderRuby(prepared, true, JapaneseRubyMode.OFF).rubyRuns.isEmpty())
        val authoredKana = song.copy(lines = listOf(LyricLine(0, 1000, listOf(LyricWord("食", 0, 1000, ruby = "た")))))
        check(renderRuby(authoredKana, false, JapaneseRubyMode.FURIGANA).rubyRuns.single().syllable.text == "た")
        check(renderRuby(authoredKana, true, JapaneseRubyMode.ROMAN).rubyRuns.isEmpty())
        check(renderRuby(authoredKana, true, JapaneseRubyMode.OFF).rubyRuns.isEmpty())
        val pureKanjiJa = LyricDocument(
            listOf(LyricLine(0, 1000, listOf(LyricWord("歌", 0, 1000, ruby = "uta")))),
            LyricDocument.Origin.TTML,
            metadata = listOf(LyricMetadata("language", listOf("ja"))),
        )
        check(renderRuby(pureKanjiJa, true, JapaneseRubyMode.ROMAN).rubyRuns.single().syllable.text == "uta")
        check(renderRuby(pureKanjiJa, false, JapaneseRubyMode.ROMAN).rubyRuns.isEmpty())
        check(renderRuby(pureKanjiJa, true, JapaneseRubyMode.OFF).rubyRuns.isEmpty())

        // Cantonese and Korean transliterations obey the unified romanization master switch.
        val yueDoc = LyricDocument(
            listOf(LyricLine(
                0, 2000, listOf(LyricWord("攔", 0, 1000), LyricWord("路", 1000, 2000)),
                annotations = listOf(
                    LyricAnnotation(0, 1, listOf(LyricSyllable("laan4", 0, 1000, true))),
                    LyricAnnotation(1, 2, listOf(LyricSyllable("lou6", 1000, 2000, true))),
                ),
            )),
            LyricDocument.Origin.TTML,
            cantonese = true,
        )
        check(renderRuby(yueDoc, true, JapaneseRubyMode.OFF).rubyRuns.map { it.syllable.text } == listOf("laan4", "lou6"))
        check(renderRuby(yueDoc, false, JapaneseRubyMode.OFF).rubyRuns.isEmpty())
        val koDoc = LyricDocument(
            listOf(LyricLine(
                0, 1000, listOf(LyricWord("사랑", 0, 1000)),
                annotations = listOf(LyricAnnotation(0, 2, listOf(LyricSyllable("sarang", 0, 1000, true)))),
            )),
            LyricDocument.Origin.TTML,
        )
        check(renderRuby(koDoc, true, JapaneseRubyMode.OFF).rubyRuns.map { it.syllable.text } == listOf("sarang"))
        check(renderRuby(koDoc, false, JapaneseRubyMode.OFF).rubyRuns.isEmpty())

        val stacked = layoutLyrics(dual, measurer, 140, 36f, false, true, false,
            japaneseRubyMode = JapaneseRubyMode.BOTH).single().rows.single()
        val lower = stacked.rubyRuns.filter { it.syllable.text == "た" }
        val upper = stacked.rubyRuns.filter { it.syllable.text == "ta" }
        check(lower.size == 2 && upper.size == 2 && stacked.main.lineCount >= 2)
        lower.zip(upper).forEach { (kana, roman) ->
            check(roman.offset.y >= 0 && roman.offset.y + roman.text.size.height <= kana.offset.y + .01f)
            check(abs(kana.maskLeft + kana.maskRight - roman.maskLeft - roman.maskRight) < 1f)
            check(kana.motion.progress(500) == roman.motion.progress(500))
        }
        val first = LyricWord("M", 1000, 2000)
        val space = LyricWord("   ", 0, 5000, timed = false)
        val last = LyricWord("N", 3000, 4000)
        val paused = layout(first, space, last)
        val left = paused.words.first().rects.single().right
        val right = paused.words.last().rects.single().left
        check(right > left)
        check(paused.marks(999).isEmpty())
        check(paused.marks(1500).single().right < left)
        check(abs(paused.marks(2000).single().right - left) < .01f)
        val halfway = paused.marks(2500).single().right
        check(halfway > left && halfway < right)
        check(abs(paused.marks(3000).single().right - right) < .01f)
        check(paused.marks(2500).single().right == halfway) // Seeking back cannot leave a stale strip.

        // An untimed TTML separator and an instantaneous host cell must cross in several frames,
        // including when there is no silence available between the two notes.
        for (gap in listOf(space, LyricWord("   ", 2000, 2000), LyricWord("   ", 2000, 2001))) {
            val joined = layout(first, gap, last.copy(startMs = if (gap.timed) gap.endMs else 2000))
            val edges = (1856L..2144L step 16).map { joined.marks(it).single().right }
            check(edges.zipWithNext().all { (a, b) -> b >= a && b - a < (right - left) * .5f })
            check(edges.count { it > left && it < right } >= 3)
        }

        val ruby = layout(first.copy(ruby = "first"), last.copy(startMs = 2000, ruby = "second"))
        check(ruby.rubyRuns.isNotEmpty())
        val band = ruby.baseBands.single()
        check(ruby.rubyRuns.all { it.offset.y + it.text.size.height <= band.top })
        check(band.top < ruby.main.firstBaseline && band.bottom > ruby.main.firstBaseline)
        val gapStart = ruby.words.first().rects.single().right
        val gapEnd = ruby.words.last().rects.single().left
        check(gapEnd > gapStart)
        check(ruby.marks(2000).single().right in gapStart..gapEnd)
        check(abs(ruby.marks(4000).single().right - ruby.words.last().rects.single().right) < .01f)

        val wrapped = layout(first, space, last, width = 50)
        check(wrapped.main.lineCount > 1)
        check(wrapped.marks(2500).single().row == 0)
        check(wrapped.marks(4000).map { it.row }.distinct().size == 2)
        val rtl = layout(first.copy(text = "אב"), space, last.copy(text = "גד"))
        check(rtl.marks(2500).single().left < rtl.marks(2000).single().left)
        check(rtl.marks(3000).single().right == rtl.marks(2000).single().right)
        val plain = layout(LyricWord("one two", 0, 5000, timed = false))
        check(plain.marks(100).single() == plain.marks(4900).single())
    }
    try {
        scene.render(0L).close()
    } finally {
        scene.close()
    }
    for (binary in listOf(false, true)) verifyPaintedSweep(binary)
    verifySunlitWords()
    verifyAdvancedShading()
    println("Lyric marks: untimed spaces, seamless ruby, continuous gaps, wrapping and RTL passed")
}

/** The gold sweep follows word timing even with motion off, leaving future words neutral. */
@OptIn(ExperimentalComposeUiApi::class)
private fun verifySunlitWords() {
    val line = LyricLine(0, 4000, listOf(LyricWord("M", 0, 2000), LyricWord("M", 2000, 4000)))
    val doc = LyricDocument(listOf(line), LyricDocument.Origin.TTML)
    val options = RenderOptions(reducedMotion = true).withStage(PlayerStage.SUNLIT)
    val time = mutableStateOf(2000L)
    lateinit var row: LineLayout
    val scene = ImageComposeScene(width = 180, height = 100) {
        val measurer = rememberTextMeasurer()
        val painter = remember { LyricLinePainter(measurer) }
        DisposableEffect(painter) { onDispose { painter.close() } }
        row = remember { layoutLyrics(doc, measurer, 180, 44f, false, false, false).single().rows.single() }
        Canvas(Modifier.fillMaxSize().background(Color.White)) {
            with(painter) { paintLine(row, time.value, options, 1f, Color.Black, 0f, adaptiveInk = true) }
        }
    }
    fun sample(frame: Long, ms: Long): List<Boolean> {
        time.value = ms
        return scene.render(frame * 16_000_000L).use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                row.words.map { word ->
                    val rect = word.rects.single()
                    val colors = (rect.left.toInt() + 2 until rect.right.toInt() - 2).flatMap { x ->
                        (0 until pixels.height).map { y -> Color(pixels.getColor(x, y)) }
                    }
                    check(colors.any { it.blue < .65f })
                    colors.any { it.red - it.blue > .25f }
                }
            }
        }
    }
    try {
        check(sample(0, 2000) == listOf(true, false))
        check(sample(1, 4000) == listOf(true, true))
        check(sample(2, 0) == listOf(false, false))
    } finally {
        scene.close()
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyPaintedSweep(binary: Boolean) {
    val line = LyricLine(0, 4000, listOf(LyricWord("M", 1000, 2000, ruby = "first"),
        LyricWord("   ", 0, 4000, timed = false), LyricWord("N", 2000, 3000, ruby = "second"),
        LyricWord("O", 3000, 4000, ruby = "third")))
    val doc = LyricDocument(listOf(line), LyricDocument.Origin.TTML)
    val options = RenderOptions(reducedMotion = true).withStage(PlayerStage.TAPE).withBadApple(binary)
    val time = mutableStateOf(500L)
    lateinit var layout: LineLayout
    val scene = ImageComposeScene(width = 500, height = 160) {
        val measurer = rememberTextMeasurer()
        val painter = remember { LyricLinePainter(measurer) }
        DisposableEffect(painter) { onDispose { painter.close() } }
        layout = remember { layoutLyrics(doc, measurer, 500, 42f, false, true, false).single().rows.single() }
        Canvas(Modifier.fillMaxSize().badAppleOutput(binary).background(Color.Black).badAppleInk(binary)) {
            with(painter) { paintLine(layout, time.value, options, 1f, Color.White, 0f, adaptiveInk = true) }
        }
    }
    var frame = 0L
    fun sample(ms: Long, gap: Int): Boolean {
        time.value = ms
        return scene.render(frame++ * 16_000_000L).use { image ->
            val left = layout.words[gap].rects.last().right
            val right = layout.words[gap + 1].rects.first().left
            val y = if (binary) layout.baseBands.first().bottom - 2 else layout.main.firstBaseline - layout.emPx * .4f
            Bitmap.makeFromImage(image).use { it.getColor(((left + right) / 2).toInt(), y.toInt()) != 0xff000000.toInt() }
        }
    }
    try {
        check(!sample(500, 1) && sample(2500, 1)) // Space before the second timed word.
        check(!sample(2500, 2) && sample(4000, 2)) // Padding between two ruby bases.
        check(!sample(500, 1))
    } finally {
        scene.close()
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyAdvancedShading() {
    val options = mutableStateOf(RenderOptions(reducedMotion = true, glow = false))
    val time = mutableStateOf(0L)
    val timed = mutableStateOf(true)
    val stripes = mutableStateOf(false)
    val backdrop = mutableStateOf(Color.Black)
    val ink = mutableStateOf(Color.White)
    val width = 300
    val scene = ImageComposeScene(width = width, height = 110) {
        val measurer = rememberTextMeasurer()
        val painter = remember { LyricLinePainter(measurer) }
        DisposableEffect(painter) { onDispose { painter.close() } }
        val row = remember(timed.value) {
            val line = LyricLine(0, 4000, listOf(
                LyricWord("M", 0, 2000, timed.value), LyricWord("M", 2000, 4000, timed.value)))
            val doc = LyricDocument(listOf(line), LyricDocument.Origin.HOST)
            layoutLyrics(doc, measurer, width, 56f, false, false, false).single().rows.single()
        }
        Canvas(Modifier.fillMaxSize().background(Color.Black)) {
            drawRect(backdrop.value)
            if (stripes.value) for (x in 0 until width step 2) {
                drawRect(Color.Gray, androidx.compose.ui.geometry.Offset(x.toFloat(), 0f),
                    androidx.compose.ui.geometry.Size(1f, size.height))
            }
            with(painter) { paintLine(row, time.value, options.value, 1f, ink.value, 0f, adaptiveInk = ink.value == Color.Black) }
        }
    }
    var frame = 0L
    fun pixels(enabled: Boolean, fill: Boolean = false): List<Int> {
        options.value = options.value.copy(advancedShading = enabled, frostedFill = fill)
        return scene.render(frame++ * 16_000_000L).use { image ->
            Bitmap.makeFromImage(image).use { bitmap ->
                List(bitmap.width * bitmap.height) { bitmap.getColor(it % bitmap.width, it / bitmap.width) and 255 }
            }
        }
    }
    try {
        check(pixels(false) == pixels(true))
        fun halo(): Int {
            val plain = pixels(false)
            val shaded = pixels(true)
            check(plain.any { it == 255 })
            check(plain.indices.all { shaded[it] >= plain[it] })
            return plain.indices.count { plain[it] == 0 && shaded[it] >= 4 }
        }
        time.value = 2000L
        val first = halo()
        check(first > 20)
        time.value = 4000L
        check(halo() > first * 1.5)
        fun checkFill() {
            val plain = pixels(false)
            val frosted = pixels(false, fill = true)
            val interior = plain.indices.filter { plain[it] == 255 }.map { frosted[it] }
            check(interior.average() in 140.0..155.0)
            // The blurred background should still tint the ink on light and dark scenes.
            val sample = plain.indexOf(255)
            for ((background, expected) in listOf(
                Color.White to 0xebebeb, Color(0xff253147) to 0x9fa3ab, Color(0xff588ead) to 0xb1c4cf
            )) {
                backdrop.value = background
                scene.render(frame++ * 16_000_000L).use { image ->
                    Bitmap.makeFromImage(image).use { bitmap ->
                        val rgb = bitmap.getColor(sample % width, sample / width)
                        for (shift in listOf(0, 8, 16))
                            check(abs((rgb shr shift and 255) - (expected shr shift and 255)) <= 6)
                    }
                }
            }
            backdrop.value = Color.White
            ink.value = Color.Black
            check(pixels(false, fill = true)[sample] in 100..115)
            ink.value = Color.White
            backdrop.value = Color.Black
            // A translucent tint alone would leave alternating background stripes visible.
            stripes.value = true
            val striped = pixels(false)
            val glass = pixels(false, fill = true)
            val neighbors = plain.indices.filter { it % width > 0 && plain[it] == 255 && plain[it - 1] == 255 }
            check(neighbors.map { abs(glass[it] - glass[it - 1]) }.average() < 6)
            check(plain.indices.filter { plain[it] == 255 }.map { glass[it] }.average() > interior.average() + 10)
            check(plain.indices.all { plain[it] != 0 || glass[it] == striped[it] })
            stripes.value = false
            check(pixels(false) == plain)
            check(pixels(false, fill = true) == frosted)
            // Direct paragraph rendering and atlas sampling can differ at the edge.
            if (timed.value) check(plain.indices.all { plain[it] != 0 || frosted[it] == 0 })
        }
        checkFill()
        time.value = 0L
        val waiting = pixels(false)
        val glassWaiting = pixels(false, fill = true)
        val peak = waiting.max()
        val solid = waiting.indices.filter { waiting[it] == peak }
        check(peak > 0 && solid.all { abs(glassWaiting[it] - waiting[it]) <= 5 })
        val sweep = (0L..4000L step 500L).map { ms ->
            time.value = ms
            pixels(false, fill = true).sum()
        }
        check(sweep.zipWithNext().all { (before, after) -> after >= before })
        check(sweep.first() < sweep[4] && sweep[4] < sweep.last())
        timed.value = false
        time.value = 0L
        check(halo() > first)
        checkFill()
    } finally {
        scene.close()
    }
}
