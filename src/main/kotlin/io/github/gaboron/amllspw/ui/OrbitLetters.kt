package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Matrix
import io.github.gaboron.amllspw.lyrics.LyricLine
import java.util.IdentityHashMap
import kotlin.math.PI
import kotlin.math.sin

/** Use the shaped advances for timing, then reserve space in visual order, including RTL. */
internal class OrbitLetters(line: LyricLine, words: List<WordRegion>) {
    internal class Letter(val glyph: GlyphRegion, val start: Float, val end: Float, val direction: Float)

    private val startMs = line.startMs
    private val rows: List<List<Letter>>

    init {
        val count = words.sumOf { it.glyphs.size }.coerceAtLeast(1)
        val step = (line.endMs - line.startMs).coerceAtLeast(1).toFloat() / count
        val letters = ArrayList<Letter>(count)
        for (region in words) {
            val word = region.word
            val msPerPixel = (word.endMs - word.startMs).coerceAtLeast(1).toFloat() / region.totalWidth.coerceAtLeast(1f)
            for (glyph in region.glyphs) {
                val part = region.rects.getOrNull(glyph.part) ?: continue
                val rtl = region.rightToLeft
                val x = if (rtl) part.right - glyph.bounds.right else glyph.bounds.left - part.left
                // Line-timed lyrics get a travelling motion only. Their ink stays fully lit.
                val start = if (line.hasWordTiming) (word.startMs - startMs) +
                    (region.partOffsets[glyph.part] + x) * msPerPixel else letters.size * step
                val duration = if (line.hasWordTiming) glyph.bounds.width * msPerPixel else step
                letters.add(Letter(glyph, start, start + duration, if (rtl) -1f else 1f))
            }
        }
        rows = letters.groupBy { it.glyph.bounds.top }.values.map { row -> row.sortedBy { it.glyph.bounds.left } }
    }

    fun frame(layout: LineLayout, timeMs: Long, highlight: Float): Flight {
        val flight = Flight()
        val time = (timeMs - startMs).toFloat()
        val amount = highlight * when {
            layout.rubyRuns.isNotEmpty() || layout.upperRomanization != null -> .30f
            rows.size > 1 || layout.line.background -> .42f
            else -> 1f
        }
        for (row in rows) flight.arrange(row, layout, time, amount)
        return flight
    }

    class Echo(val rect: Rect, val intensity: Float, val drift: Float)

    class Flight {
        private val transforms = IdentityHashMap<GlyphRegion, Matrix>()
        operator fun get(glyph: GlyphRegion): Matrix? = transforms[glyph]
        var echo: Echo? = null
            private set
        var tail: Echo? = null
            private set
        var raised: Rect? = null
            private set

        // Keep just the two strongest outlines, even for densely timed runs.
        private fun rememberEcho(rect: Rect, lift: Float, drift: Float) {
            if (lift < .08f || lift <= (tail?.intensity ?: 0f)) return
            val next = Echo(rect, lift, drift.coerceIn(-.5f, 1.5f))
            if (lift > (echo?.intensity ?: 0f)) {
                tail = echo
                echo = next
            } else tail = next
        }

        internal fun arrange(row: List<Letter>, layout: LineLayout, time: Float, amount: Float) {
            val em = layout.emPx
            var extra = 0f
            for (letter in row) {
                val rect = letter.glyph.bounds
                val duration = letter.end - letter.start
                val attack = ramp((time - letter.start + 180f) / (180f + minOf(155f, duration * .48f)))
                val release = ramp((time - letter.end + minOf(100f, duration * .26f)) / 330f)
                val lift = attack * (1f - release) * amount
                if (rect.width > em * .24f) rememberEcho(rect, lift, (time - letter.start) / (duration + 220f))
                // Fold edge-on before the syllable, face the listener at full size, then recoil.
                val fold = sin(PI.toFloat() * attack) * (1f - release) * amount
                val recoil = sin(PI.toFloat() * release) * attack * amount
                val yaw = (1.25f * fold - .57f * recoil) * letter.direction
                val pitch = -.34f * fold + .29f * recoil
                val roll = (.18f * fold - .12f * recoil) * letter.direction
                val zoom = 1f + 1.1f * lift * lift
                val focal = maxOf(em * 3.5f, rect.width * 2f, rect.height * 2f)
                val m = projectedPlane(rect.center, yaw, pitch, roll, zoom, focal)
                val ink = m.map(rect)
                val growth = (ink.width - rect.width).coerceAtLeast(0f)
                val x = rect.center.x + extra + growth / 2f - ink.center.x
                val y = rect.center.y - em * (.52f * lift + .14f * fold)
                m.place(x, y)
                transforms[letter.glyph] = m
                extra += growth
            }
            // Absorb the extra width symmetrically. Only long lines need to pull back.
            val left = row.first().glyph.bounds.left
            val right = row.last().glyph.bounds.right
            val middle = (left + right) / 2f
            val room = minOf(middle, layout.main.size.width - middle) * 2f
            val fit = (room / (right - left + extra).coerceAtLeast(1f)).coerceIn(.1f, 1f)
            val x = middle * (1f - fit) - extra * fit / 2f
            val y = row.first().glyph.bounds.center.y * (1f - fit)
            for (letter in row) {
                val transform = transforms.getValue(letter.glyph)
                transform.place(x, y, fit)
                val bounds = transform.map(letter.glyph.bounds)
                if (bounds.top >= 0f) continue
                val previous = raised
                raised = if (previous == null) bounds else Rect(minOf(previous.left, bounds.left),
                    minOf(previous.top, bounds.top), maxOf(previous.right, bounds.right), 0f)
            }
        }
    }
}

private fun ramp(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
