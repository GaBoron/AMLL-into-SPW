package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.unit.dp
import io.github.gaboron.amllspw.cover.CoverFfmpeg
import io.github.gaboron.amllspw.cover.AnimatedCoverSource
import io.github.gaboron.amllspw.cover.CoverMode
import io.github.gaboron.amllspw.cover.CoverPoster
import io.github.gaboron.amllspw.cover.CoverVideo
import io.github.gaboron.amllspw.cover.CoverVideoDecoder
import io.github.gaboron.amllspw.cover.ImmersiveCoverRenderer
import io.github.gaboron.amllspw.cover.findCoverPoster
import io.github.gaboron.amllspw.cover.prepareImmersiveCover
import io.github.gaboron.amllspw.interop.CoverBridge
import io.github.gaboron.amllspw.interop.CoverInbox
import io.github.gaboron.amllspw.interop.CoverReceiver
import io.github.gaboron.amllspw.interop.PlaybackIdentity
import io.github.gaboron.amllspw.interop.TrackIdentity
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.ui.AmllPlayerStyle
import io.github.gaboron.amllspw.ui.AnimatedPlayerCover
import io.github.gaboron.amllspw.ui.CoverPreview
import io.github.gaboron.amllspw.ui.LyricsPresentation
import io.github.gaboron.amllspw.ui.MixArtwork
import io.github.gaboron.amllspw.ui.PlayerArtwork
import io.github.gaboron.amllspw.ui.PlayerPage
import io.github.gaboron.amllspw.ui.RenderOptions
import io.github.gaboron.amllspw.ui.resolveArtwork
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import java.lang.management.ManagementFactory
import java.nio.file.Path
import javax.management.ObjectName

internal fun verifyAnimatedCover() {
    val red = 0xffc02020.toInt()
    val blue = 0xff2040d0.toInt()
    val poster = coverFrame(red)
    val next = coverFrame(blue)
    val backdrop = prepareImmersiveCover(poster, moving = true) {}
    ImmersiveCoverRenderer.makeEffect().use { effect ->
        ImmersiveCoverRenderer(effect, backdrop).use { renderer ->
            Surface.makeRasterN32Premul(220, 180).use { surface ->
                val slot = Rect.makeXYWH(60f, 40f, 100f, 100f)
                fun draw(video: ImageBitmap?): Pair<Int, Int> {
                    renderer.draw(surface.canvas, 220f, 180f, slot, video = video)
                    return surface.makeImageSnapshot().use { image ->
                        Bitmap.makeFromImage(image).use { it.getColor(110, 90) to it.getColor(160, 90) }
                    }
                }
                val resting = draw(null)
                val moving = draw(next)
                check(resting.first == red && moving.first == blue)
                check(resting.second == moving.second && draw(null) == resting)
            }
        }
    }

    var identity: PlaybackIdentity? = PlaybackIdentity.Host(TrackIdentity("one", "track.flac"))
    val host = checkNotNull(identity)
    val endpoint = ObjectName("example:type=Playback")
    val external = PlaybackIdentity.External(endpoint, "player", "session", 1, "example:track")
    val video = CoverVideo(Path.of("video.mp4"), "mov")
    CoverInbox { identity }.use { inbox ->
        check(inbox.submit("one", host, video))
        val before = checkNotNull(inbox.current(host))
        check(inbox.submit("two", host, video))
        check(checkNotNull(inbox.current(host)).revision > before.revision && !inbox.clear("one", host))
        identity = external
        check(inbox.current(external) == null && !inbox.submit("one", host, video))
        check(inbox.submit("one", external, video))
        identity = external.copy(trackRevision = 2)
        check(inbox.current(identity) == null && !inbox.clear("one", external))
        identity = host
        check(inbox.current(host) == null)
    }
    println("Animated cover: PAM frame colors, immersive motion and stable seam, submission ownership and identity expiry passed")

    verifyCoverModes()
    verifyCoverSpeed()
    verifyCoverHandoff()
    System.getenv("AMLL_COVER_FIXTURE_DIR")?.let(::verifyBundledCoverDecoder)
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyCoverModes() {
    val red = 0xffdc1122.toInt()
    val blue = 0xff1122df.toInt()
    val green = 0xff11df22.toInt()
    val album = coverFrame(red, height = 32)
    val track = mutableStateOf(LyricsPresentation(trackKey = "album", artwork = album))
    val video = CoverVideo(Path.of("animation.mp4"), "mov", CoverMode.SLEEVE)
    val poster = CoverPoster(video, coverFrame(blue), blue)
    val replacement = poster.copy(video = video.copy(mode = CoverMode.REPLACE))
    val original = MixArtwork(album, red)
    check(CoverPreview.Ready(poster).resolveArtwork(original)?.sleeveAspect == 1f)
    check(CoverPreview.Ready(replacement).resolveArtwork(original)?.sleeveAspect == 1.6f)
    val current = mutableStateOf<AnimatedPlayerCover?>(null)
    val scene = ImageComposeScene(width = 220, height = 180) {
        PlayerArtwork(track.value, Modifier.size(180.dp), 180f, 180f,
            { PlaybackClock.Sample(0, false, 0, 1f) }, true, 1, "歌词", {}, video = current.value)
    }
    try {
        var time = 0L
        // The last two points lie above and below the wide sleeve, inside the full-size disc.
        fun pixels() = scene.render(time.also { time += 16_666_667L }).use { image ->
            Bitmap.makeFromImage(image).use {
                listOf(it.getColor(72, 90), it.getColor(178, 90), it.getColor(72, 25),
                    it.getColor(118, 32), it.getColor(118, 148))
            }
        }
        val resting = pixels()
        val record = resting[1]
        check(record ushr 24 == 255 && resting == listOf(red, record, red, red, red))
        val black = 0xff000000.toInt()
        val animated = AnimatedPlayerCover(poster)
        current.value = animated
        check(pixels() == listOf(blue, record, black, black, black))
        animated.frame = coverFrame(green)
        check(pixels() == listOf(green, record, black, black, black))
        current.value = AnimatedPlayerCover(replacement)
        val replaced = pixels()
        check(replaced.take(2) == listOf(blue, record) && replaced[2] ushr 24 < 64 &&
            replaced.takeLast(2).all { it ushr 24 == 255 && it != blue }) {
            "The disc must extend past the landscape sleeve at its original size: $replaced"
        }
        current.value = null
        check(pixels() == resting)
        track.value = track.value.copy(artwork = poster.image)
        check(pixels() == replaced) { "Static and animated landscape sleeves must expose the same disc" }
    } finally {
        scene.close()
    }
    println("Animated cover modes: paused record, sleeve aspect, live frames, mix geometry and withdrawal passed")
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyCoverSpeed() {
    val frames = Channel<ImageBitmap>(Channel.UNLIMITED)
    // Encode each frame number in blue to check order and pacing independently of decoder throughput.
    val black = 0xff000000.toInt()
    repeat(160) { check(frames.trySend(coverFrame(black + it)).isSuccess) }
    val video = CoverVideo(Path.of("motion.mp4"), "mov")
    val cover = AnimatedPlayerCover(CoverPoster(video, coverFrame(black), black))
    var playing = true
    val scene = ImageComposeScene(width = 32, height = 20) {
        LaunchedEffect(Unit) { cover.play(frames) { PlaybackClock.Sample(0, playing, 0, 1f) } }
        Image(cover.frame, null)
    }
    try {
        var now = 0L
        var index = 0
        fun second(): Int {
            val start = index
            repeat(50) {
                val next = scene.render(now).use { image ->
                    Bitmap.makeFromImage(image).use { it.getColor(16, 10) and 255 }
                }
                check(next in index..index + 1) { "Video skipped or restarted at $index -> $next" }
                index = next
                now += 20_000_000L
            }
            return index - start
        }
        val normal = second()
        playing = false
        val slowing = second()
        val paused = second()
        playing = true
        val rising = second()
        val resumed = second()
        val counts = listOf(normal, slowing, paused, rising, resumed)
        check(normal in 22..24 && paused in 5..7 && resumed in 23..25 &&
            slowing in (paused + 1) until normal && rising in (paused + 1) until resumed) { "Frame counts: $counts" }
        println("Animated cover playback: continuous frames per second across pause and resume $counts")
    } finally {
        scene.close()
        frames.cancel()
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyCoverHandoff() {
    val original = 0xffed2828.toInt()
    val blue = 0xff143ae6.toInt()
    val green = 0xff099f42.toInt()
    val still = coverFrame(original)
    val video = CoverVideo(Path.of("video.mp4"), "mov")
    val first = CoverPreview.Ready(CoverPoster(video, coverFrame(blue), blue))
    val second = CoverPreview.Ready(CoverPoster(video, coverFrame(green), green))
    val center = AmllPlayerStyle(640f, 360f).cover(false).center
    for (immersive in listOf(false, true)) {
        val sceneState = mutableStateOf<Pair<LyricsPresentation, CoverPreview>>(
            LyricsPresentation(trackKey = "a", artwork = still) to CoverPreview.Loading,
        )
        val scene = ImageComposeScene(width = 640, height = 360) {
            val (presentation, cover) = sceneState.value
            val options = RenderOptions(immersiveCover = immersive, animatedCover = true, reducedMotion = true)
            PlayerPage(presentation, options, Modifier, onPlayback = { PlaybackClock.Sample(0, true, 0, 1f) },
                onSeek = {}, onTransport = {}, coverPreview = cover, lyrics = {})
        }
        try {
            var time = 0L
            fun sample(): Int = scene.render(time.also { time += 16_666_667L }).use { image ->
                Bitmap.makeFromImage(image).use { it.getColor(center.x.toInt(), center.y.toInt()) }
            }
            fun settle(expected: Int, rejected: Int) {
                val deadline = System.nanoTime() + 4_000_000_000L
                do {
                    val color = sample()
                    check(color != rejected) { "The unresolved cover flashed ($immersive)" }
                    if (color == expected) return
                    Thread.sleep(10L)
                } while (System.nanoTime() < deadline)
                error("The prepared cover never displayed ($immersive)")
            }
            check(sample() != original) { "The original artwork showed on the first frame ($immersive)" }
            sceneState.value = sceneState.value.first to first
            settle(blue, original)
            sceneState.value = LyricsPresentation(trackKey = "b", artwork = still) to CoverPreview.Loading
            repeat(10) { check(sample() == blue) { "The prior cover disappeared before the next poster was ready ($immersive)" } }
            sceneState.value = sceneState.value.first to second
            settle(green, original)
            sceneState.value = LyricsPresentation(trackKey = "c", artwork = still) to CoverPreview.Unavailable
            settle(original, blue)
        } finally {
            scene.close()
        }
    }
    println("Animated cover handoff: no original artwork on open or during track changes in either layout")
}

private fun coverFrame(argb: Int, height: Int = 20): ImageBitmap {
    val width = 32
    val header = "P7\nWIDTH $width\nHEIGHT $height\nDEPTH 4\nMAXVAL 255\nTUPLTYPE RGB_ALPHA\nENDHDR\n".toByteArray()
    val rgba = byteArrayOf((argb shr 16).toByte(), (argb shr 8).toByte(), argb.toByte(), (argb ushr 24).toByte())
    val pixels = ByteArray(width * height * 4) { rgba[it % 4] }
    return (header + pixels).inputStream().buffered().use { input ->
        checkNotNull(CoverVideoDecoder.readFrame(input)).also {
            check(it.width == width && it.height == height && CoverVideoDecoder.readFrame(input) == null)
        }
    }
}

/** Optional native smoke check on a short red-to-blue H.264 fixture named 封面.test.cover.MP4. */
private fun verifyBundledCoverDecoder(directory: String) {
    val audio = Path.of(directory).resolve("封面.test.flac")
    val cover = CoverVideo.sidecars(audio).first()
    check(cover.path.fileName.toString() == "封面.test.cover.MP4")
    val prepared = runBlocking { findCoverPoster(AnimatedCoverSource(audio, null, 0L)) }
    check(prepared?.video == cover && prepared.image.isRed())
    val track = PlaybackIdentity.Host(TrackIdentity("fixture", audio.toString()))
    val server = ManagementFactory.getPlatformMBeanServer()
    var playing: PlaybackIdentity = track
    CoverInbox { playing }.use { inbox ->
        var updates = 0
        CoverBridge(CoverReceiver(inbox, { true }, { updates++ })).use {
            check(server.getAttribute(CoverBridge.NAME, "ProtocolVersion") == 1)
            fun invoke(operation: String, vararg args: Any): Boolean =
                server.invoke(CoverBridge.NAME, operation, args,
                    args.map { if (it is Long) "long" else "java.lang.String" }.toTypedArray()) == true
            check(!invoke("submitCover", "fixture", "other", audio.toString(), cover.path.toString()))
            check(invoke("submitCover", "fixture", "fixture", audio.toString(), cover.path.toUri().toString()))
            val submitted = checkNotNull(inbox.current(track))
            check(submitted.video == cover.copy(mode = CoverMode.SLEEVE))
            val source = AnimatedCoverSource(audio, submitted.video, submitted.revision)
            check(runBlocking { findCoverPoster(source) }?.video == cover)
            check(runBlocking { findCoverPoster(source.copy(audio = null)) }?.video == submitted.video)
            val args = arrayOf("fixture", "fixture", audio.toString(), cover.path.toString())
            check(!invoke("submitCoverWithMode", *args, "unknown") && inbox.current(track) == submitted)
            check(invoke("submitCoverWithMode", *args, "replace") && inbox.current(track)?.video == cover)
            check(invoke("clearCover", "fixture", "fixture", audio.toString()) && updates == 3)

            val endpoint = ObjectName("example:type=Player")
            playing = PlaybackIdentity.External(endpoint, "player", "s", 3, "example:song")
            val external = arrayOf<Any>("art", endpoint.toString(), "player", "s", 3L, "example:song")
            check(invoke("submitExternalCover", *external, cover.path.toString()))
            check(inbox.current(playing)?.video == submitted.video)
            check(invoke("submitExternalCoverWithMode", *external, cover.path.toString(), "replace"))
            check(inbox.current(playing)?.video == cover && invoke("clearExternalCover", *external))
        }
        check(!server.isRegistered(CoverBridge.NAME))
    }
    val executable = checkNotNull(CoverFfmpeg.executable)
    CoverVideoDecoder().use { decoder ->
        checkNotNull(decoder.start(executable, cover, still = true)).use { stream ->
            val first = checkNotNull(CoverVideoDecoder.readFrame(stream))
            check(first.width == 96 && first.height == 144 && first.isRed())
            check(CoverVideoDecoder.readFrame(stream) == null)
        }
    }
    CoverVideoDecoder().use { decoder ->
        checkNotNull(decoder.start(executable, cover, still = false)).use { stream ->
            check(checkNotNull(CoverVideoDecoder.readFrame(stream)).isRed())
            var blueSeen = false
            repeat(64) {
                val red = checkNotNull(CoverVideoDecoder.readFrame(stream)).isRed()
                if (!red) blueSeen = true
                if (red && blueSeen) {
                    println("Animated cover native smoke: sidecar selection, JMX lifecycle, still frame, aspect ratio and loop passed")
                    return
                }
            }
            error("The cover did not loop back to the red frame")
        }
    }
}

private fun ImageBitmap.isRed(): Boolean {
    val color = asSkiaBitmap().getColor(width / 2, height / 2)
    return (color ushr 16 and 255) > (color and 255)
}
