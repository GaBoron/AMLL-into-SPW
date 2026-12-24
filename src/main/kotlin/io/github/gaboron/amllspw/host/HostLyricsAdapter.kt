package io.github.gaboron.amllspw.host

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.LyricsLine as HostLine
import io.github.gaboron.amllspw.lyrics.HostRow
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricEngine
import io.github.gaboron.amllspw.lyrics.LyricWord

/** Snapshot SPW-owned objects before passing them to the lyric engine. */
internal class HostLyricsAdapter {
    fun fromSpl(spl: String, durationMs: Long) = LyricEngine.fromSpl(spl, durationMs)

    fun convert(source: List<HostLine>, cantonese: Boolean = false, splitSecondary: Boolean = true): LyricDocument = LyricEngine.host(
        source.map { row ->
            HostRow(row.startTime, row.endTime, row.pureMainText, row.pureSubText.orEmpty(),
                row.lyricsCells.map { LyricWord(it.text, it.startTime, it.endTime) })
        }, cantonese, splitSecondary
    )
}
