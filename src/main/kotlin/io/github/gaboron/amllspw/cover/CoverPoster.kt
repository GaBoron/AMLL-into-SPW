package io.github.gaboron.amllspw.cover

import io.github.gaboron.amllspw.diagnostics.AmllLog
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class CoverPoster(val video: CoverVideo, val image: ImageBitmap, val accent: Int,
    val modifiedAt: Long? = null)

/** Resolve sidecars and decode one frame without keeping a video process alive offscreen. */
internal suspend fun findCoverPoster(source: AnimatedCoverSource, previous: CoverPoster? = null): CoverPoster? {
    val candidates = withContext(Dispatchers.IO) {
        // A provider can submit the sidecar itself. Keep the local mode and probe that file just once.
        val local = source.audio?.let(CoverVideo::sidecars).orEmpty()
        (local + listOfNotNull(source.submitted)).distinctBy { it.path }.mapNotNull { video ->
            NativeCover.modified(video.path.toString()).takeUnless { it == Long.MIN_VALUE }?.let { video to it }
        }
    }
    for ((candidate, modifiedAt) in candidates) {
        if (previous != null && candidate == previous.video && modifiedAt == previous.modifiedAt) return previous
        var accent = -1
        val image = readCoverFrames(candidate, still = true, onAccent = { accent = it }) {
            it.receiveCoverFrame()
        } ?: continue
        return CoverPoster(candidate, image, accent, modifiedAt)
    }
    return null
}

internal suspend fun <T> readCoverFrames(video: CoverVideo, still: Boolean, edge: Int = CoverVideoDecoder.EDGE,
    onAccent: (Int) -> Unit = {}, consume: suspend (ReceiveChannel<ImageBitmap>) -> T): T? = coroutineScope {
    val executable = withContext(Dispatchers.IO) { CoverFfmpeg.executable } ?: return@coroutineScope null
    val decoder = CoverVideoDecoder()
    val frames = Channel<ImageBitmap>(Channel.RENDEZVOUS)
    val reader = launch(Dispatchers.IO) {
        try {
            if (decoder.start(executable, video, still, edge)) {
                while (true) {
                    val image = decoder.readFrame() ?: break
                    if (still) onAccent(decoder.accent)
                    frames.send(image)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (isActive) io.github.gaboron.amllspw.telemetry.Telemetry.fault(
                io.github.gaboron.amllspw.telemetry.Fault.cover_decode_fail,
                if (still) null else io.github.gaboron.amllspw.telemetry.Fallback.cover_static)
            if (isActive) AmllLog.warn("动态封面解码失败", error)
        } finally {
            frames.close()
        }
    }
    try {
        consume(frames)
    } finally {
        decoder.close()
        reader.cancel()
    }
}

internal suspend fun ReceiveChannel<ImageBitmap>.receiveCoverFrame(): ImageBitmap? =
    withTimeoutOrNull(5_000L) { receiveCatching().getOrNull() }
