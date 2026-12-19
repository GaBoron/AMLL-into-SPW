package io.github.gaboron.amllspw.host

import io.github.gaboron.amllspw.lyrics.InstrumentalLyrics
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricEngine

internal class HostLyricsAvailability {
    private var since = Long.MIN_VALUE
    val awaitingConfirmation: Boolean get() = since != Long.MIN_VALUE

    fun canPublish(document: LyricDocument, alreadyInstrumental: Boolean, nowNanos: Long = System.nanoTime()): Boolean {
        since = LyricEngine.awaitingSince(since, nowNanos, InstrumentalLyrics.matches(document), alreadyInstrumental)
        return !awaitingConfirmation
    }

    fun reset() { since = Long.MIN_VALUE }
}
