package io.github.gaboron.amllspw.ui

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import io.github.gaboron.amllspw.cover.AnimatedCoverSource
import io.github.gaboron.amllspw.cover.CoverFfmpeg
import io.github.gaboron.amllspw.cover.CoverLyricColor
import io.github.gaboron.amllspw.cover.CoverVideo
import io.github.gaboron.amllspw.cover.CoverVideoDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class AnimatedPlayerCover(val poster: ImageBitmap, val accent: Int) {
    // Read the moving frame only in the cover draw/composition scope. Background preparation uses the poster.
    var frame by mutableStateOf(poster)
}

@Composable
internal fun rememberAnimatedPlayerCover(trackKey: String, source: AnimatedCoverSource?, still: Boolean): AnimatedPlayerCover? {
    if (source == null) return null
    var cover by remember(trackKey, source, still) { mutableStateOf<AnimatedPlayerCover?>(null) }
    LaunchedEffect(trackKey, source, still) {
        val candidates = withContext(Dispatchers.IO) {
            (source.audio?.let(CoverVideo::sidecars).orEmpty() + listOfNotNull(source.submitted)).distinct()
        }
        if (candidates.isEmpty()) return@LaunchedEffect
        val executable = withContext(Dispatchers.IO) { CoverFfmpeg.executable } ?: return@LaunchedEffect
        for (candidate in candidates) {
            val complete = coroutineScope {
                val decoder = CoverVideoDecoder()
                val frames = Channel<ImageBitmap>(Channel.RENDEZVOUS)
                val reader = launch(Dispatchers.IO) {
                    try {
                        decoder.start(executable, candidate, still)?.use { stream ->
                            while (true) frames.send(CoverVideoDecoder.readFrame(stream) ?: break)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // A bad file or decoder failure leaves the ordinary artwork available.
                    } finally {
                        frames.close()
                    }
                }
                try {
                    val poster = withTimeoutOrNull(FRAME_TIMEOUT_MS) { frames.receiveCatching().getOrNull() }
                        ?: return@coroutineScope false
                    val accent = withContext(Dispatchers.Default) {
                        CoverLyricColor.accent(CoverLyricColor.dominant(poster.width, poster.height,
                            poster.asSkiaBitmap()::getColor)).glow
                    }
                    val playing = AnimatedPlayerCover(poster, accent)
                    cover = playing
                    if (still) return@coroutineScope true
                    while (true) {
                        playing.frame = withTimeoutOrNull(FRAME_TIMEOUT_MS) { frames.receiveCatching().getOrNull() }
                            ?: break
                    }
                    cover = null
                    false
                } finally {
                    decoder.close()
                    reader.cancel()
                }
            }
            if (complete) break
        }
    }
    return cover
}

private const val FRAME_TIMEOUT_MS = 5_000L
