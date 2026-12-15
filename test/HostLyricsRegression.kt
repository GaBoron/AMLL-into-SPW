package io.github.gaboron.amllspw.verify

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.LyricsLine as HostLine
import io.github.gaboron.amllspw.host.HostLyricsAdapter
import io.github.gaboron.amllspw.host.HostLyricsAvailability
import io.github.gaboron.amllspw.host.HostSecondaryLyrics
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.romanization.JapaneseAnnotations
import io.github.gaboron.amllspw.romanization.JapaneseReadings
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
    verifySuppliedKoreanRomanization()
    println("Host lyrics: transient gaps, confirmed absence, track reset and supplied readings passed")
}

private fun verifySuppliedKoreanRomanization() {
    val splitter = HostSecondaryLyrics()
    fun line(text: String, secondary: String) =
        LyricLine(0, 5_000, listOf(LyricWord(text, 0, 5_000)), translation = secondary)

    // QQ Music supplies spaced spellings and SPW combines them with the translation.
    val translated = "不需要地图 我的心"
    val reading = "ji do nen pi lyo ob so nei ma mi"
    val main = "지도는 필요 없어 내 맘이"
    val combined = HostLine(0, 5_000, emptyList(), main, "$translated · $reading ")
    val converted = HostLyricsAdapter().convert(listOf(combined)).lines.single()
    check(converted.text == main && converted.translation == translated && converted.romanization == reading) {
        "SPW's combined secondary text lost the supplied QQ Music reading"
    }

    val aspirated = line("그렇겐 못한다", "ge lo ken mo tan da")
    check(splitter.split(aspirated) == aspirated.copy(translation = "", romanization = aspirated.translation))

    val mixed = line("날 싣고 oh", "I set sail\nnal sid go oh")
    check(splitter.split(mixed) == mixed.copy(translation = "I set sail", romanization = "nal sid go oh"))

    val netease = line("시간을 헤치고", "xi ga neul he qi go")
    check(splitter.split(netease) == netease.copy(translation = "", romanization = netease.translation))

    val english = line("너의 모습을 볼 수 있니", "Can you see it when you look at me?")
    check(splitter.split(english) == english)
    val exact = line("사랑해", "saranghae")
    check(splitter.split(exact) == exact.copy(translation = "", romanization = exact.translation))
    val wrongLiteral = line("날 싣고 go", "nal sid go oh")
    check(splitter.split(wrongLiteral) == wrongLiteral)
    val shifted = line("널 가리켜", "gol deul neun na")
    check(splitter.split(shifted) == shifted)
}

private fun verifyInlineHostRomanization() {
    val readings = JapaneseReadings()
    val splitter = HostSecondaryLyrics(readings)
    val annotations = JapaneseAnnotations(readings)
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

    val examples = listOf(
        "ゆらゆらゆらと揺れていた温もり" to "yu la yu la yu la to yu le te yi ta nukumo li",
        "ひらひらひらと舞い落ちる幸せ" to "hi la hi la hi la to ma yi o qi lu xiawa se",
        "どう足掻いたって" to "do wu a ga yi ta te",
        "僕だけの幻" to "boku da ke no maboloxi ",
        "「君をいつか幸せにする」" to "「kimi o yi cu ka xiawa se ni su lu 」",
        "他の誰かではなく" to "hoka no dale ka de wa na ku ",
        "ポケットティッシュを二個もらって帰る" to "po ke  to te i  xi yu wo ni ko mo la  te kae lu ",
    )
    val mixed = examples.map { (original, phonetic) -> line(original, "$phonetic\n$translated") }
    check(splitter.split(mixed.last()) == mixed.last())
    val classified = splitter.split(mixed + line("いまここにいる", "Here I am today\n我在这里"))
    check(classified.last().translation == "Here I am today\n我在这里")
    for ((index, example) in examples.withIndex()) {
        val phonetic = example.second
        val result = classified[index]
        check(result.translation == translated && result.romanization == phonetic.trim()) { "Misclassified $phonetic" }
        val document = LyricDocument(listOf(result), LyricDocument.Origin.HOST)
        val displayed = annotations.apply(document, enabled = true).lines.single()
        check(displayed.romanizationAbove && displayed.annotations.isNotEmpty())
        check(displayed.annotations == annotations.apply(
            document.copy(lines = listOf(result.copy(romanization = ""))), enabled = true
        ).lines.single().annotations) { "Phonetic spelling displaced the Japanese ruby" }
    }

    val bilingual = line("ゆらゆら", "La la la, we sway\n摇摇摆摆")
    check(splitter.split(bilingual) == bilingual)

    val authored = line(text, "This is what you taught me · A lesson I remember")
    check(splitter.split(authored) == authored) { "A punctuation mark split an ordinary translation" }
}
