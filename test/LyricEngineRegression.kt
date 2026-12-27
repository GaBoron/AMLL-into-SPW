package io.github.gaboron.amllspw.verify

import io.github.gaboron.amllspw.host.HostLyricsAdapter
import io.github.gaboron.amllspw.host.SpwLyricsClient
import io.github.gaboron.amllspw.host.SpwLyricsLine
import io.github.gaboron.amllspw.host.SpwLyricsSnapshot
import io.github.gaboron.amllspw.host.applySpwLyricsLineTypes
import io.github.gaboron.amllspw.host.resolveLyricsLoading
import io.github.gaboron.amllspw.host.resolveSpwLyricsDocument
import io.github.gaboron.amllspw.interop.TrackIdentity
import io.github.gaboron.amllspw.lyrics.*
import io.github.gaboron.amllspw.ui.LyricsPresentation
import javax.management.MBeanServerFactory
import javax.management.StandardMBean
import javax.management.openmbean.ArrayType
import javax.management.openmbean.CompositeData
import javax.management.openmbean.CompositeDataSupport
import javax.management.openmbean.CompositeType
import javax.management.openmbean.OpenType
import javax.management.openmbean.SimpleType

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
    verifySpwLyricsApiResolution()
    println("Lyric engine: TTML, SPL, original text, vocal roles and UTF-16 ruby ranges passed")
}

internal interface TestCurrentLyricsMBean {
    fun getProtocolVersion(): Int
    fun getActive(): Boolean
    fun getSessionId(): String
    fun getSnapshot(): CompositeData?
}

private fun verifySpwLyricsApiResolution() {
    val ttmlXml = """
        <tt xmlns="http://www.w3.org/ns/ttml"><body><div>
          <p begin="00:00:01.000" end="00:00:04.000">来自接口的TTML</p>
        </div></body></tt>
    """.trimIndent()
    val ttmlSnapshot = SpwLyricsSnapshot(
        offsetMs = 250L,
        lines = listOf(SpwLyricsLine(1_000, 4_000, "来自接口的TTML", "", "")),
        status = "ready",
        format = "ttml",
        ttml = ttmlXml,
        spl = "[00:01.000]来自接口的TTML[00:04.000]",
    )
    val ttmlResolved = checkNotNull(resolveSpwLyricsDocument(ttmlSnapshot, 10_000L, TtmlReader()::read, LyricEngine::fromSpl))
    check(ttmlResolved.document.source == LyricSource.SPW_LYRICS)
    check(ttmlResolved.document.origin == LyricDocument.Origin.TTML)
    check(ttmlResolved.offsetMs == 250L)
    check(ttmlResolved.document.lines.single().text == "来自接口的TTML")

    val splSnapshot = SpwLyricsSnapshot(
        offsetMs = -120L,
        lines = listOf(
            SpwLyricsLine(1_000, 3_000, "멈춘 시간 속", "寻找在停滞的时间里", "蒙村  西甘  嗖", background = true, agent = "v2"),
        ),
        status = "ready",
        format = "lrc",
        ttml = "",
        spl = "[00:01.000]<00:01.000>멈춘 <00:01.800>시간 <00:02.400>속[00:03.000]\n[00:01.000]蒙村  西甘  嗖\n[00:01.000]寻找在停滞的时间里",
    )
    val splResolved = checkNotNull(resolveSpwLyricsDocument(splSnapshot, 10_000L, TtmlReader()::read, LyricEngine::fromSpl))
    check(splResolved.document.source == LyricSource.SPW_LYRICS)
    check(splResolved.offsetMs == -120L)
    val splLine = splResolved.document.lines.single()
    check(splLine.hasWordTiming)
    check(splLine.translation == "寻找在停滞的时间里")
    check(splLine.romanization == "蒙村  西甘  嗖")
    check(splLine.background)
    check(splLine.agent == "v2")

    val emptyCompleted = SpwLyricsSnapshot(0L, emptyList(), status = "empty", updating = false, format = "empty")
    val emptyUpdating = emptyCompleted.copy(updating = true)
    val emptyResolved = checkNotNull(
        resolveSpwLyricsDocument(emptyCompleted, 10_000L, TtmlReader()::read, LyricEngine::fromSpl)
    )
    check(emptyResolved.document.lines.isEmpty() && emptyResolved.offsetMs == 0L)
    check(emptyCompleted.version != emptyUpdating.version)

    val completedLoading = resolveLyricsLoading(
        followsHost = false,
        document = emptyResolved.document,
        currentLoading = true,
        hostUpdated = false,
        spwSnapshot = emptyCompleted,
        fromSpwLyrics = true,
    )
    check(!completedLoading) { "Completed SPW Lyrics empty state must clear loading without a host callback" }
    check(
        LyricsPresentation(trackKey = "track-1|/music/song.flac", document = emptyResolved.document, loading = completedLoading)
            .isInstrumental
    )
    check(
        resolveLyricsLoading(
            followsHost = false,
            document = emptyResolved.document,
            currentLoading = true,
            hostUpdated = true,
            spwSnapshot = emptyUpdating,
            fromSpwLyrics = true,
        )
    ) { "In-progress SPW Lyrics empty state should remain loading until updating finishes" }
    check(
        resolveLyricsLoading(
            followsHost = false,
            document = LyricDocument.EMPTY,
            currentLoading = true,
            hostUpdated = false,
        )
    )
    check(
        !resolveLyricsLoading(
            followsHost = false,
            document = LyricDocument.EMPTY,
            currentLoading = true,
            hostUpdated = true,
        )
    )
    check(
        !resolveLyricsLoading(
            followsHost = true,
            document = LyricDocument.EMPTY,
            currentLoading = true,
            hostUpdated = false,
        )
    )

    for (fallbackStatus in listOf("loading", "following_host", "unavailable")) {
        check(
            resolveSpwLyricsDocument(
                SpwLyricsSnapshot(0L, emptyList(), status = fallbackStatus),
                10_000L,
                TtmlReader()::read,
                LyricEngine::fromSpl,
            ) == null
        ) { "Status $fallbackStatus should fall back to SPW" }
    }

    val server = MBeanServerFactory.newMBeanServer()
    val lineType = CompositeType(
        "CurrentLyricsLine",
        "CurrentLyricsLine",
        arrayOf("startMs", "endMs", "text", "translation", "romanization", "background", "agent"),
        arrayOf("startMs", "endMs", "text", "translation", "romanization", "background", "agent"),
        arrayOf<OpenType<*>>(
            SimpleType.LONG, SimpleType.LONG, SimpleType.STRING, SimpleType.STRING,
            SimpleType.STRING, SimpleType.BOOLEAN, SimpleType.STRING,
        ),
    )
    val fields = linkedMapOf<String, Any>(
        "sessionId" to "sess-1",
        "revision" to 7L,
        "trackRevision" to 2L,
        "trackId" to "track-1",
        "path" to "/music/song.flac",
        "playbackProvider" to "",
        "origin" to "plugin",
        "source" to "QQ",
        "sourceName" to "QQ 音乐",
        "format" to "lrc",
        "ttml" to "",
        "spl" to splSnapshot.spl,
        "lines" to arrayOf<CompositeData>(
            CompositeDataSupport(
                lineType,
                mapOf(
                    "startMs" to 1_000L,
                    "endMs" to 3_000L,
                    "text" to "멈춘 시간 속",
                    "translation" to "寻找在停滞的时间里",
                    "romanization" to "蒙村  西甘  嗖",
                    "background" to true,
                    "agent" to "v2",
                ),
            ),
        ),
        "offsetMs" to -120L,
        "status" to "ready",
        "updating" to false,
    )
    val keys = fields.keys.toTypedArray()
    val types = fields.values.map { value ->
        when (value) {
            is String -> SimpleType.STRING
            is Boolean -> SimpleType.BOOLEAN
            is Array<*> -> ArrayType<CompositeData>(1, lineType)
            else -> SimpleType.LONG
        } as OpenType<*>
    }.toTypedArray()
    val snapshotData = CompositeDataSupport(
        CompositeType("CurrentLyricsSnapshot", "CurrentLyricsSnapshot", keys, keys, types),
        fields,
    )
    val bean = object : TestCurrentLyricsMBean {
        override fun getProtocolVersion() = 1
        override fun getActive() = true
        override fun getSessionId() = "sess-1"
        override fun getSnapshot() = snapshotData
    }
    server.registerMBean(StandardMBean(bean, TestCurrentLyricsMBean::class.java), SpwLyricsClient.NAME)
    val client = SpwLyricsClient(server)
    val read = checkNotNull(client.read(TrackIdentity("track-1", "/music/song.flac")))
    check(read.status == "ready" && read.offsetMs == -120L && read.spl == splSnapshot.spl && read.lines.size == 1)
    check(client.readVersion(TrackIdentity("track-1", "/music/song.flac")) == read.version)
    check(client.read(TrackIdentity("other-track", "/music/other.flac")) == null)
}
