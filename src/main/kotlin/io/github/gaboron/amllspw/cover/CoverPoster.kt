package io.github.gaboron.amllspw.cover

import io.github.gaboron.amllspw.diagnostics.AmllLog
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.nio.file.attribute.FileTime

internal data class CoverPoster(val video: CoverVideo, val image: ImageBitmap, val accent: Int,
    val modifiedAt: FileTime? = null)

/** Resolve sidecars and decode one frame without keeping a video process alive offscreen. */
internal suspend fun findCoverPoster(source: AnimatedCoverSource, previous: CoverPoster? = null): CoverPoster? {
    val candidates = withContext(Dispatchers.IO) {
        // A provider can submit the sidecar itself. Keep the local mode and probe that file just once.
        val local = source.audio?.let(CoverVideo::sidecars).orEmpty()
        (local + listOfNotNull(source.submitted)).distinctBy { it.path }.mapNotNull { video ->
            runCatching { video to Files.getLastModifiedTime(video.path) }.getOrNull()
        }
    }
    for ((candidate, modifiedAt) in candidates) {
        if (previous != null && candidate == previous.video && modifiedAt == previous.modifiedAt) return previous
        val image = readCoverFrames(candidate, still = true) { it.receiveCoverFrame() } ?: continue
        val accent = withContext(Dispatchers.Default) {
            CoverLyricColor.accent(CoverLyricColor.dominant(image.width, image.height, image.asSkiaBitmap()::getColor)).glow
        }
        return CoverPoster(candidate, image, accent, modifiedAt)
    }
    return null
}

internal suspend fun <T> readCoverFrames(video: CoverVideo, still: Boolean, edge: Int = CoverVideoDecoder.EDGE,
    consume: suspend (ReceiveChannel<ImageBitmap>) -> T): T? = coroutineScope {
    val executable = withContext(Dispatchers.IO) { CoverFfmpeg.executable } ?: return@coroutineScope null
    val decoder = CoverVideoDecoder()
    val frames = Channel<ImageBitmap>(Channel.RENDEZVOUS)
    val reader = launch(Dispatchers.IO) {
        try {
            decoder.start(executable, video, still, edge)?.use { stream ->
                val reader = CoverVideoDecoder.FrameReader()
                while (true) frames.send(reader.readFrame(stream) ?: break)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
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
