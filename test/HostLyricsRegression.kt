package io.github.gaboron.amllspw.verify

import io.github.gaboron.amllspw.host.HostLyricsAvailability
import io.github.gaboron.amllspw.host.HostSecondaryLyrics
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricWord
import java.util.concurrent.TimeUnit

internal fun verifyHostLyricsAvailability() {
    fun hostDocument(text: String) = LyricDocument(
        listOf(LyricLine(0, 5_000, listOf(LyricWord(text, 0, 5_000, timed = false)))),
        LyricDocument.Origin.HOST,
    )
    fun at(ms: Long) = TimeUnit.MILLISECONDS.toNanos(ms)

    val availability = HostLyricsAvailability()
    val lyrics = hostDocument("A line with lyrics")
    val instrumental = hostDocument("纯音乐，请欣赏")
    val empty = LyricDocument.EMPTY

    check(availability.canPublish(lyrics, alreadyInstrumental = false, nowNanos = at(0)))
    check(!availability.canPublish(empty, alreadyInstrumental = false, nowNanos = at(100)))
    check(availability.awaitingConfirmation)
    check(!availability.canPublish(instrumental, alreadyInstrumental = false, nowNanos = at(500)))
    check(availability.canPublish(lyrics, alreadyInstrumental = false, nowNanos = at(700)))
    check(!availability.awaitingConfirmation)

    // A later gap needs its own confirmation window after lyrics have recovered.
    check(!availability.canPublish(instrumental, alreadyInstrumental = false, nowNanos = at(1_100)))
    check(!availability.canPublish(empty, alreadyInstrumental = false, nowNanos = at(2_099)))
    check(availability.canPublish(instrumental, alreadyInstrumental = false, nowNanos = at(2_100)))
    check(!availability.awaitingConfirmation)
    check(availability.canPublish(empty, alreadyInstrumental = true, nowNanos = at(2_200)))
    check(availability.canPublish(lyrics, alreadyInstrumental = true, nowNanos = at(2_300)))

    // Changing tracks (or choosing a non-host lyric source) discards unfinished confirmation.
    check(!availability.canPublish(empty, alreadyInstrumental = false, nowNanos = at(2_400)))
    availability.reset()
    check(!availability.canPublish(empty, alreadyInstrumental = false, nowNanos = at(3_400)))
    verifyInlineHostRomanization()
    println("Host lyrics: transient gaps, confirmed absence, track reset and inline readings passed")
}

private fun verifyInlineHostRomanization() {
    val splitter = HostSecondaryLyrics()
    fun line(text: String, secondary: String) =
        LyricLine(0, 5_000, listOf(LyricWord(text, 0, 5_000)), translation = secondary)

    val text = "最後にあなたが教えてくれた"
    val reading = "sa i go ni a na ta ga o shi e te ku re ta"
    val translated = "这是最后你告诉我的"
    val supplied = line(text, "$translated · $reading")
    check(splitter.split(supplied) == supplied.copy(translation = translated, romanization = reading))
    check(splitter.split(supplied.copy(romanization = "saigo ni anata ga oshiete kureta")).let {
        it.translation == translated && it.romanization == "saigo ni anata ga oshiete kureta"
    })
    val inverted = line("戻らない幸せがあることを", "mo do ra na i shi a wa se ga a ru ko to wo • 有些幸福再也无法重来")
    check(splitter.split(inverted).translation == "有些幸福再也无法重来")

    val authored = line(text, "This is what you taught me · A lesson I remember")
    check(splitter.split(authored) == authored) { "A punctuation mark split an ordinary translation" }
}
