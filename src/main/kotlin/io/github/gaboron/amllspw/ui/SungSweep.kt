package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlin.math.abs

/** A visual line box includes the ruby lane. Only the base glyphs own the lyric decorations. */
internal fun LineLayout.measureBaseBands(): List<Rect> {
    val left = FloatArray(main.lineCount) { Float.POSITIVE_INFINITY }
    val right = FloatArray(main.lineCount) { Float.NEGATIVE_INFINITY }
    val top = FloatArray(main.lineCount) { maxOf(main.getLineTop(it), main.getLineBaseline(it) - emPx * .94f) }
    for (run in rubyRuns) {
        val bottom = run.offset.y + run.text.size.height
        val row = main.getLineForVerticalPosition(bottom)
        top[row] = maxOf(top[row], bottom)
    }
    for (word in words) for (glyph in word.glyphs) {
        val box = glyph.bounds
        val row = main.getLineForVerticalPosition(box.center.y)
        left[row] = minOf(left[row], box.left)
        right[row] = maxOf(right[row], box.right)
    }
    return List(main.lineCount) { row ->
        val bottom = minOf(main.getLineBottom(row), main.getLineBaseline(row) + emPx * .22f)
        val start = left[row].takeIf { it.isFinite() } ?: main.getLineLeft(row)
        val end = right[row].takeIf { it.isFinite() } ?: main.getLineRight(row)
        Rect(start, minOf(top[row], bottom), end, bottom)
    }
}

/** Visual progress for solid marks. Never change the timing used by the text, ruby or seek targets. */
internal class SungSweep(layout: LineLayout) {
    private class Part(var from: Float, var to: Float, var start: Double, var end: Double) {
        fun edge(ms: Double): Float = if (start == end) to
            else from + (to - from) * ((ms - start) / (end - start)).toFloat()

        fun bridgeTo(next: Part, ms: Double): Float {
            val distance = next.from - to
            if (distance == 0f) return to
            val interval = next.start - end
            val t = (ms - end) / interval
            // Cubic Hermite interpolation matches the adjacent speeds. Limit both tangents
            // to keep the control points in order through slow pauses and very short gaps.
            fun tangent(part: Part): Double {
                if (part.end <= part.start) return 0.0
                return ((part.to - part.from) / (part.end - part.start) * interval / distance).coerceIn(0.0, 1.5)
            }
            val u = 1.0 - t
            val progress = t * t * (3 - 2 * t) + t * u * (u * tangent(this) - t * tangent(next))
            return to + distance * progress.toFloat()
        }
    }

    private class Run(val row: Int, val rtl: Boolean, val origin: Float) {
        val parts = ArrayList<Part>()

        fun edge(ms: Double): Float {
            var previous: Part? = null
            for (part in parts) {
                if (ms < part.start) return previous?.bridgeTo(part, ms) ?: origin
                if (ms < part.end) return part.edge(ms)
                previous = part
            }
            return parts.last().to
        }
    }

    private val runs = ArrayList<Run>()

    init {
        if (!layout.line.hasWordTiming) {
            // Line-timed lyrics keep their full-width mark, separately for each wrapped line.
            layout.baseBands.forEachIndexed { row, band ->
                append(row, false, Part(band.left, band.right, 0.0, 0.0))
            }
        } else appendWords(layout)
    }

    private fun appendWords(layout: LineLayout) {
        val text = layout.main
        for (word in layout.words) {
            val source = word.word
            // Host separators can have a zero or token duration. Let the adjacent notes carry
            // these along with any ruby padding, but respect deliberately sustained spaces.
            if (source.text.isBlank() && (!source.timed || source.endMs - source.startMs < BRIDGE_MS)) continue
            val rtl = word.rightToLeft
            val start = if (source.timed) source.startMs.toDouble() else layout.line.startMs.toDouble()
            val duration = if (source.timed) (source.endMs - source.startMs).coerceAtLeast(1) else 0L
            if (word.totalWidth <= 0f) continue
            val rate = duration.toDouble() / word.totalWidth
            for ((i, box) in word.rects.withIndex()) {
                val row = text.getLineForVerticalPosition(box.center.y)
                val from = if (rtl) box.right else box.left
                val to = if (rtl) box.left else box.right
                val end = if (i == word.rects.lastIndex) start + duration else start + rate * word.partOffsets[i + 1]
                append(row, rtl, Part(from, to, start + rate * word.partOffsets[i], end))
            }
        }
    }

    private fun append(row: Int, rtl: Boolean, part: Part) {
        val run = runs.lastOrNull()
        val previous = run?.parts?.last()
        if (run == null || previous == null || run.row != row || run.rtl != rtl ||
            (if (rtl) previous.to < part.from else previous.to > part.from)) {
            runs += Run(row, rtl, part.from).also { it.parts += part }
            return
        }
        val pause = part.start - previous.end
        if (pause < 0) {
            // Simultaneous words keep independent edges, meeting in the middle of any padding.
            val middle = (previous.to + part.from) * .5f
            previous.to = middle
            part.from = middle
            runs += Run(row, rtl, middle).also { it.parts += part }
            return
        }
        if (abs(previous.to - part.from) > .01f && pause < BRIDGE_MS) {
            // Trim just the ends of the two linear segments. Interpolate across the resulting
            // window so abutting timestamps cannot jump the whole gap in a single frame.
            val borrow = (BRIDGE_MS - pause) * .5
            val end = previous.end - minOf(borrow, (previous.end - previous.start) * .25)
            val start = part.start + minOf(borrow, (part.end - part.start) * .25)
            if (end < previous.end) previous.to = previous.edge(end)
            previous.end = end
            if (start > part.start) part.from = part.edge(start)
            part.start = start
        }
        run.parts += part
    }

    fun forEachRun(ms: Long, emit: (row: Int, origin: Float, edge: Float) -> Unit) {
        for (run in runs) {
            val edge = run.edge(ms.toDouble())
            if (edge != run.origin) emit(run.row, run.origin, edge)
        }
    }

    fun forEachSpan(ms: Long, emit: (row: Int, left: Float, right: Float) -> Unit) {
        forEachRun(ms) { row, start, end -> emit(row, minOf(start, end), maxOf(start, end)) }
    }

    private companion object {
        const val BRIDGE_MS = 180.0
    }
}

/** One rectangle per continuous run avoids seams at fractional word boundaries. */
internal fun DrawScope.paintSungSweep(layout: LineLayout, ms: Long, color: Color, underline: Boolean) {
    val em = layout.emPx
    val height = if (underline) maxOf(1f, em * .075f) else em * .92f
    layout.sungSweep.forEachSpan(ms) { row, left, right ->
        val band = layout.baseBands[row]
        val top = if (underline) band.bottom - height else band.center.y - height / 2
        drawRect(color, Offset(left, maxOf(top, band.top)), Size(right - left, minOf(height, band.height)))
    }
}
