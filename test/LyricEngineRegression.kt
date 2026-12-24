package io.github.gaboron.amllspw.verify

import io.github.gaboron.amllspw.host.HostLyricsAdapter
import io.github.gaboron.amllspw.host.SpwLyricsLine
import io.github.gaboron.amllspw.host.SpwLyricsSnapshot
import io.github.gaboron.amllspw.host.applySpwLyricsLineTypes
import io.github.gaboron.amllspw.lyrics.*

internal fun verifyLyricEngine() {
    val reader = TtmlReader()
    val raw = """
        <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
            xmlns:itunes="urn:itunes" xml:lang="ja" itunes:timing="Word">
          <head><metadata>
            <ttm:agent xml:id="a"><ttm:name>一</ttm:name></ttm:agent>
            <translation xml:lang="zh-Hans"><text for="key">译文<span ttm:role="x-bg">和声</span></text></translation>
          </metadata></head>
          <body><div><p itunes:key="key" ttm:agent="a" begin="1" end="2"><span begin="1" end="2">🎵歌</span><span ttm:role="x-bg" ttm:agent="b" begin="1.5" end="3">(声)</span><span ttm:role="x-translation" xml:lang="en">Song</span><span ttm:role="x-roman"><span begin="1" end="2">uta</span></span></p></div></body>
        </tt>
    """.trimIndent()
    val doc = checkNotNull(reader.read(raw))
    check(TtmlWriter.write(doc) == raw && doc.durationMs == 3000L)
    check(doc.metadata == listOf(LyricMetadata("language", listOf("ja")), LyricMetadata("agent:a", listOf("一"))))
    check(doc.lines.size == 2)
    val (main, backing) = doc.lines
    check(main.text == "🎵歌" && main.translation == "译文" && doc.displayLines("en-GB").first().translation == "Song")
    check(doc.displayLines("fr").first().translation.isEmpty() && doc.plainText(true) == "🎵歌\n译文\n声\n和声")
    check(backing.duet && backing.background && backing.group == main.group && backing.endMs == 3000L)
    val display = doc.displayLines()
    check(doc.displayLines() === display)
    check(display.first().ruby.single().let { it.start == 0 && it.end == 3 && it.text == "uta" })
    val relative = checkNotNull(reader.read(
        """<tt tickRate="50"><body begin="2s" timeContainer="seq"><p dur="25t">A</p><p dur="15f">B</p></body></tt>"""
    ))
    check(relative.lines.map { it.startMs } == listOf(2000L, 2500L) && relative.durationMs == 3000L)
    check(reader.read("""<!DOCTYPE tt [<!ENTITY leak "test">]><tt><p begin="1">&leak;</p></tt>""") == null)
    check(reader.read("<tt><p>no timestamps</p></tt>") == null)
    check(reader.read("""<tt><p begin="NaNs">A</p></tt>""") == null)
    check(reader.read("""<tt><p begin="2s" end="1s">backwards</p></tt>""") == null)
    check(reader.read("<tt>" + "<div>".repeat(65) + "<p begin=\"1s\">A</p>" + "</div>".repeat(65) + "</tt>") == null)

    val adapter = HostLyricsAdapter()
    val source = adapter.fromSpl("[00:01]男：A & B（C）\n[00:03]女：D", 5000)
    val interpreted = LyricEngine.prepare(source, true, false, false, false, emptyList())
    check(interpreted.lines.map { it.text } == listOf("A & B", "C", "D"))
    check(interpreted.lines[1].background && interpreted.lines[2].duet)
    check(reader.read(TtmlWriter.write(interpreted))?.plainText() == source.plainText())
    val japanese = adapter.fromSpl("[00:01]🎵東京で食べるカレー ABC！", 3000)
    fun furigana(input: LyricDocument, roman: Boolean = false) =
        LyricEngine.prepare(input, false, roman, false, false, emptyList(), furigana = true)
            .lines.single().furigana.map { Triple(it.start, it.end, it.text) }
    val expected = listOf(Triple(2, 4, "とうきょう"), Triple(5, 6, "た"))
    check(furigana(japanese) == expected && furigana(japanese, roman = true) == expected)
    check(furigana(adapter.fromSpl("[00:01]かなカナ", 3000)).isEmpty())
    check(furigana(adapter.fromSpl("[00:01]二人で", 3000)) == listOf(Triple(0, 2, "ふたり")))
    val kanaOnly = LyricEngine.prepare(doc, false, false, false, false, emptyList(), furigana = true)
    check(kanaOnly.lines.first().let { !it.romanizationAbove && it.romanization == "uta" &&
        it.romanizationSyllables == main.romanizationSyllables && it.furigana.single().text == "うた" })
    check(kanaOnly.displayLines().first().ruby == display.first().ruby)
    val annotated = LyricEngine.prepare(doc, false, true, false, false, emptyList(), furigana = true)
    check(annotated.lines.first().furigana.single().let { it.start == 2 && it.end == 3 && it.text == "うた" })
    check(annotated.displayLines().first().ruby == display.first().ruby)
    val chinese = adapter.fromSpl("[00:01]🎵你好", 3000)
    check(furigana(chinese).isEmpty())
    val yue = LyricEngine.prepare(chinese, false, false, true, false, listOf("zh-yue-HK"))
    check(yue.cantonese)
    check(yue.displayLines().single().ruby.map { it.start to it.text } == listOf(2 to "nei5", 3 to "hou2"))
    val mandarin = LyricEngine.prepare(chinese, false, false, true, false, listOf("cmn"))
    check(!mandarin.cantonese && mandarin == chinese)
    val special = LyricDocument(
        listOf(LyricLine(0, 2000, listOf(LyricWord("宇宙", 0, 1000, ruby = "そら"), LyricWord("へ", 1000, 2000)))),
        LyricDocument.Origin.TTML,
        metadata = listOf(LyricMetadata("language", listOf("ja"))),
    )
    val specialPrepared = LyricEngine.prepare(special, false, true, false, false, emptyList(), furigana = true)
    check(specialPrepared.lines.single().furigana.isEmpty())
    check(specialPrepared.displayLines().single().ruby.none { it.start == 0 && it.text != "そら" })
    val korean = adapter.fromSpl("[00:01]사랑해", 3000)
    val ko = LyricEngine.prepare(korean, false, false, false, true, emptyList())
    check(ko.displayLines().single().ruby.map { it.text } == listOf("sa", "rang", "hae"))
    val koSupplied = korean.copy(lines = listOf(korean.lines.single().copy(romanization = "sa rang hae")))
    check(LyricEngine.prepare(koSupplied, false, false, false, false, emptyList())
        .displayLines().single().ruby.map { it.text } == listOf("sa", "rang", "hae"))
    val koInvalid = korean.copy(lines = listOf(korean.lines.single().copy(romanization = "invalid line")))
    check(LyricEngine.prepare(koInvalid, false, false, false, false, emptyList())
        .displayLines().single().ruby.isEmpty())
    val yueSupplied = chinese.copy(lines = listOf(chinese.lines.single().copy(romanization = "nei5 hou2")))
    check(LyricEngine.prepare(yueSupplied, false, false, false, false, listOf("zh-yue-HK"))
        .displayLines().single().ruby.map { it.start to it.text } == listOf(2 to "nei5", 3 to "hou2"))
    val yueInvalid = chinese.copy(lines = listOf(chinese.lines.single().copy(romanization = "invalid line")))
    check(LyricEngine.prepare(yueInvalid, false, false, false, false, listOf("zh-yue-HK"))
        .displayLines().single().ruby.isEmpty())

    // SPW Lyrics API must override pre-populated guesses, including clearing wrong romanization.
    val guessed = LyricDocument(
        listOf(
            LyricLine(629, 2485, listOf(LyricWord("멈춘 시간 속", 629, 2485)), translation = "蒙村  西甘  嗖", romanization = "寻找在停滞的时间里"),
            LyricLine(2485, 5325, listOf(LyricWord("잠든 너를 찾아가", 2485, 5325)), translation = "陷入沉睡的你", romanization = "误判"),
        ),
        LyricDocument.Origin.HOST,
    )
    val apiSnapshot = SpwLyricsSnapshot(
        offsetMs = 0L,
        lines = listOf(
            SpwLyricsLine(629, 2485, "멈춘 시간 속", "寻找在停滞的时间里", "蒙村  西甘  嗖"),
            SpwLyricsLine(2485, 5325, "잠든 너를 찾아가", "陷入沉睡的你", ""),
        ),
    )
    val overridden = applySpwLyricsLineTypes(guessed, apiSnapshot)
    check(overridden.matchedIndices == setOf(0, 1))
    check(overridden.document.lines[0].translation == "寻找在停滞的时间里")
    check(overridden.document.lines[0].romanization == "蒙村  西甘  嗖")
    check(overridden.document.lines[1].translation == "陷入沉睡的你")
    check(overridden.document.lines[1].romanization.isEmpty())

    // Enabling auto ruby replaces Chinese phonetic ("空耳") romanization with standard word-by-word readings.
    val koPhonetic = LyricDocument(
        listOf(LyricLine(629, 2485, listOf(LyricWord("멈춘 시간 속", 629, 2485)), romanization = "蒙村  西甘  嗖")),
        LyricDocument.Origin.HOST,
    )
    val koPhoneticReplaced = LyricEngine.prepare(koPhonetic, false, false, false, true, emptyList())
    check(koPhoneticReplaced.lines.single().romanization.isEmpty())
    check(koPhoneticReplaced.lines.single().annotations.isNotEmpty())
    val koPhoneticKept = LyricEngine.prepare(koPhonetic, false, false, false, false, emptyList())
    check(koPhoneticKept.lines.single().romanization == "蒙村  西甘  嗖")
    check(koPhoneticKept.lines.single().annotations.isEmpty())

    val yuePhonetic = chinese.copy(lines = listOf(chinese.lines.single().copy(romanization = "内猴")))
    val yuePhoneticReplaced = LyricEngine.prepare(yuePhonetic, false, false, true, false, listOf("zh-yue-HK"))
    check(yuePhoneticReplaced.lines.single().romanization.isEmpty())
    check(yuePhoneticReplaced.displayLines().single().ruby.map { it.text } == listOf("nei5", "hou2"))

    val jaPhonetic = LyricDocument(
        listOf(LyricLine(0, 2000, listOf(LyricWord("ありがとう", 0, 2000)), romanization = "啊里嘎都")),
        LyricDocument.Origin.HOST,
    )
    val jaPhoneticReplaced = LyricEngine.prepare(jaPhonetic, false, true, false, false, emptyList())
    check(jaPhoneticReplaced.lines.single().romanization.isEmpty())
    check(!jaPhoneticReplaced.lines.single().romanizationAbove)
    check(jaPhoneticReplaced.lines.single().annotations.isNotEmpty())
    println("Lyric engine: TTML, SPL, original text, vocal roles and UTF-16 ruby ranges passed")
}
