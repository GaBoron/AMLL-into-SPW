package io.github.gaboron.amllspw.verify

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import io.github.gaboron.amllspw.cover.CoverFfmpeg
import io.github.gaboron.amllspw.cover.CoverVideo
import io.github.gaboron.amllspw.cover.CoverVideoDecoder
import io.github.gaboron.amllspw.cover.ImmersiveCoverRenderer
import io.github.gaboron.amllspw.cover.prepareImmersiveCover
import io.github.gaboron.amllspw.interop.CoverBridge
import io.github.gaboron.amllspw.interop.CoverInbox
import io.github.gaboron.amllspw.interop.CoverReceiver
import io.github.gaboron.amllspw.interop.PlaybackIdentity
import io.github.gaboron.amllspw.interop.TrackIdentity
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

    System.getenv("AMLL_COVER_FIXTURE_DIR")?.let(::verifyBundledCoverDecoder)
}

private fun coverFrame(argb: Int): ImageBitmap {
    val width = 32
    val height = 20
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
    val track = PlaybackIdentity.Host(TrackIdentity("fixture", audio.toString()))
    val server = ManagementFactory.getPlatformMBeanServer()
    CoverInbox { track }.use { inbox ->
        var updates = 0
        CoverBridge(CoverReceiver(inbox, { true }, { updates++ })).use {
            check(server.getAttribute(CoverBridge.NAME, "ProtocolVersion") == 1)
            fun invoke(operation: String, vararg args: String): Boolean =
                server.invoke(CoverBridge.NAME, operation, args, Array(args.size) { String::class.java.name }) == true
            check(!invoke("submitCover", "fixture", "other", audio.toString(), cover.path.toString()))
            check(invoke("submitCover", "fixture", "fixture", audio.toString(), cover.path.toUri().toString()))
            check(inbox.current(track)?.video == cover)
            check(invoke("clearCover", "fixture", "fixture", audio.toString()) && updates == 2)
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
