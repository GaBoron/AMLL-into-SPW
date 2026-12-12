package io.github.gaboron.amllspw.ui

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import io.github.gaboron.amllspw.cover.AnimatedCoverSource
import io.github.gaboron.amllspw.cover.CoverMode
import io.github.gaboron.amllspw.cover.CoverPoster
import io.github.gaboron.amllspw.cover.CoverVideoDecoder
import io.github.gaboron.amllspw.cover.findCoverPoster
import io.github.gaboron.amllspw.cover.readCoverFrames
import io.github.gaboron.amllspw.cover.receiveCoverFrame
import io.github.gaboron.amllspw.timeline.PlaybackClock
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.first

internal sealed interface CoverPreview {
    data object Loading : CoverPreview
    data object Unavailable : CoverPreview
    data class Ready(val cover: CoverPoster) : CoverPreview
}

internal class AnimatedPlayerCover(cover: CoverPoster) {
    val poster = cover.image
    val accent = cover.accent
    val inSleeve = cover.video.mode == CoverMode.SLEEVE

    // Read the moving frame only in the cover. The other layers use its stable poster.
    var frame by mutableStateOf(poster)

    suspend fun play(frames: ReceiveChannel<ImageBitmap>, playback: () -> PlaybackClock.Sample) {
        val clock = ArtworkMotionClock()
        var progress = 0.0
        frame = frames.receiveCoverFrame() ?: return
        while (true) {
            val delta = withFrameNanos { clock.advance(it, playback) }
            progress += delta * CoverVideoDecoder.FRAME_RATE
            if (progress < 1.0) continue
            // Keep fractional timing, but never race through the backlog after a stalled window.
            progress %= 1.0
            frame = frames.receiveCoverFrame() ?: return
        }
    }
}

@Composable
internal fun rememberCoverPreview(trackKey: String, source: AnimatedCoverSource?, expanded: Boolean,
    windowVisible: Boolean): CoverPreview {
    if (source == null) return CoverPreview.Unavailable
    var preview by remember(trackKey, source) { mutableStateOf<CoverPreview>(CoverPreview.Loading) }
    var checkedExpanded by remember(trackKey, source) { mutableStateOf<Boolean?>(null) }
    val opening by rememberUpdatedState(expanded)
    // Preserve the ready poster on open while checking for sidecar edits.
    LaunchedEffect(trackKey, source, windowVisible) {
        if (!windowVisible) return@LaunchedEffect
        while (true) {
            val checked = opening
            val poster = findCoverPoster(source, (preview as? CoverPreview.Ready)?.cover)
            checkedExpanded = checked
            preview = poster?.let(CoverPreview::Ready) ?: CoverPreview.Unavailable
            snapshotFlow { opening }.first { it != checked }
        }
    }
    return if (preview == CoverPreview.Unavailable && checkedExpanded != expanded) CoverPreview.Loading else preview
}

internal fun CoverPreview.resolveArtwork(fallback: MixArtwork?): MixArtwork? = when (this) {
    CoverPreview.Loading -> null
    CoverPreview.Unavailable -> fallback
    is CoverPreview.Ready -> {
        val sleeve = fallback?.image?.takeIf { cover.video.mode == CoverMode.SLEEVE } ?: cover.image
        MixArtwork(cover.image, cover.accent, moving = true, sleeveAspect = sleeve.sleeveAspect)
    }
}

@Composable
internal fun rememberCoverMix(mix: PlayerMix, trackKey: String, current: CoverPreview, incoming: CoverPreview): PlayerMix? {
    var held by remember(mix.sequence) { mutableStateOf<MixArtwork?>(null) }
    val beforeHandoff = trackKey == mix.outgoingKey
    val outgoing = if (beforeHandoff) current.resolveArtwork(mix.outgoingArtwork) ?: held else held
    // When opening at handoff, the outgoing sleeve may never have been shown in this composition.
    if (outgoing == null) return null
    if (beforeHandoff) SideEffect { held = outgoing }
    val upcoming = if (!beforeHandoff && current is CoverPreview.Ready) current else incoming
    val fallback = if (!beforeHandoff && current == CoverPreview.Loading) null else mix.incomingArtwork
    return mix.copy(outgoingArtwork = outgoing, incomingArtwork = upcoming.resolveArtwork(fallback))
}

@Composable
internal fun rememberAnimatedPlayerCover(poster: CoverPoster?, still: Boolean,
    onPlayback: () -> PlaybackClock.Sample): AnimatedPlayerCover? {
    if (poster == null) return null
    val playback by rememberUpdatedState(onPlayback)
    val cover = remember(poster, still) { AnimatedPlayerCover(poster) }
    LaunchedEffect(poster, still) {
        if (!still) readCoverFrames(poster.video, still = false) { frames ->
            cover.play(frames) { playback() }
        }
    }
    return cover
}
