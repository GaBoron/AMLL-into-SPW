package io.github.gaboron.amllspw.verify

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import io.github.gaboron.amllspw.host.HostLyricsAdapter
import io.github.gaboron.amllspw.host.TogetherFrame
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.timeline.PlaybackClock

internal fun verifyTogetherPlayback() {
    fun frame(id: String, cover: ByteArray?, position: Long, playing: Boolean, spl: String? = null) =
        TogetherFrame(MediaItem("Title", "Artist", "Album", "Band", "", id = id, duration = 60_000),
            spl, cover, position, playing, 1.25)

    val first = frame("remote:a:1", null, 1_000, false)
    val received = frame("remote:a:1", byteArrayOf(1, 2), 1_000, true,
        "[00:01.000]<00:01.000>One <00:01.400><00:01.600>two[00:02.000]\n[00:01.000]一二")
    val paused = frame("remote:a:1", byteArrayOf(1, 2), 1_500, false)
    val next = frame("remote:b:1", null, 300, true)
    check(received.artworkChanged(first))
    check(!paused.artworkChanged(received))
    check(frame("remote:a:1", byteArrayOf(1, 3), 1_500, false).artworkChanged(paused))
    check(next.artworkChanged(paused))

    val adapter = HostLyricsAdapter()
    check(adapter.fromSpl(first.spl.orEmpty(), first.media.duration).lines.isEmpty())
    val line = adapter.fromSpl(received.spl.orEmpty(), received.media.duration).lines.single()
    check(line.translation == "一二")
    check(line.words == listOf(LyricWord("One ", 1_000, 1_400), LyricWord("two", 1_600, 2_000)))

    var nanos = 0L
    val clock = PlaybackClock { nanos }
    received.sync(clock)
    nanos += 400_000_000
    check(clock.now("remote:a:1|") == 1_500L)
    paused.sync(clock)
    nanos += 400_000_000
    check(clock.now("remote:a:1|") == 1_500L)
    next.sync(clock)
    check(clock.now("remote:a:1|") == 0L && clock.now("remote:b:1|") == 300L)
    println("Together playback: late cover, SPL timing, pause and session change passed")
}
