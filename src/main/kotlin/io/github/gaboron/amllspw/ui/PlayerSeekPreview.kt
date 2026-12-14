package io.github.gaboron.amllspw.ui

import io.github.gaboron.amllspw.lyrics.InstrumentalLyrics
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import kotlin.math.roundToLong

internal data class PlayerSeekPreview(val positionMs: Long, val progress: Float, val lyric: String?)

/** Resolve against the pointer, even when the rail is currently showing a snapped line start. */
internal class PlayerSeekPreviewResolver(document: LyricDocument, private val offsetMs: Long, private val durationMs: Long) {
    private val lines = if (InstrumentalLyrics.matches(document)) emptyList() else document.lines

    fun resolve(fraction: Float, shift: Boolean): PlayerSeekPreview {
        val position = (fraction.toDouble() * durationMs).roundToLong().coerceIn(0, durationMs)
        val line = activeLine(position - offsetMs)
        val lyric = line?.text?.trim()?.replace('\n', ' ')?.replace('\r', ' ')
        if (!shift || line == null) return PlayerSeekPreview(position, fraction, lyric)

        val start = (line.startMs + offsetMs).coerceIn(0, durationMs)
        return PlayerSeekPreview(start, (start.toDouble() / durationMs).toFloat(), lyric)
    }

    // Match the lyric viewport's preference for lead vocals, without retaining focus in gaps.
    private fun activeLine(timeMs: Long): LyricLine? {
        var backing: LyricLine? = null
        for (line in lines) {
            if (!line.active(timeMs) || line.words.none { it.text.isNotBlank() }) continue
            if (!line.background) return line
            if (backing == null) backing = line
        }
        return backing
    }
}
