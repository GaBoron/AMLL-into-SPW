package io.github.gaboron.amllspw.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import io.github.gaboron.amllspw.timeline.PlaybackClock
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.sin

private data class StageCover(val track: String, val image: ImageBitmap?, val video: AnimatedPlayerCover?)

/** Only draw scopes observe this clock. Pause, speed changes and seeks use the song's actual position. */
@Composable
private fun rememberStagePosition(track: String, active: Boolean, playback: () -> PlaybackClock.Sample): LongState {
    val read by rememberUpdatedState(playback)
    val position = remember(track) { mutableLongStateOf(read().positionMs) }
    if (active) VisiblePlayerEffect(track) {
        val cadence = FlowCadence()
        while (true) {
            val now = withFrameNanos { it }
            if (!cadence.due(now)) continue
            val sample = read()
            position.longValue = sample.positionMs
            if (sample.playing != true) delay(100)
        }
    }
    return position
}

@Composable
internal fun StageArtwork(stage: PlayerStage, song: LyricsPresentation, slot: Modifier,
    playback: () -> PlaybackClock.Sample, reducedMotion: Boolean, expanded: Boolean,
    video: AnimatedPlayerCover?, pending: Boolean, spectrum: PlayerSpectrumMotion,
    toggleLabel: String, onToggle: () -> Unit, onDoubleClick: (() -> Unit)? = null,
    collectionSpread: Boolean = false) {
    val position by rememberStagePosition(song.trackKey, expanded && !reducedMotion, playback)
    val poster = video?.takeUnless { it.inSleeve && song.artwork != null }?.poster ?: song.artwork
    val incoming = StageCover(song.trackKey, poster, video)
    var held by remember { mutableStateOf(incoming) }
    val cover = if (pending || song.artworkLoading && video?.inSleeve != false) held else incoming
    if (cover != held) SideEffect { held = cover }
    val fade = tween<Float>(if (reducedMotion) 0 else 420)
    val fft = spectrum.takeUnless { reducedMotion }
    when (stage) {
        PlayerStage.COLLECTION -> {
            CollectionPaper()
            if (collectionSpread) {
                val mascot = collectionMascot.rememberValue()
                Canvas(Modifier.fillMaxSize()) { drawCollectionArt(mascot) }
                CollectionTrim(fft)
                Box(slot.coverGestures(toggleLabel, onDoubleClick, onToggle).semantics {
                    contentDescription = "歌曲封面"
                })
                return
            }
        }
        PlayerStage.PEACH -> PeachBackdrop(cover.image, fft, fade) { position }
        PlayerStage.VINYL -> VinylBackdrop()
        PlayerStage.SUNLIT -> SunlitBackdrop()
        PlayerStage.TAPE -> TapeBackdrop()
        PlayerStage.VECTOR -> VectorBackdrop(fft) { position }
        PlayerStage.PRISM -> PrismBackdrop()
        PlayerStage.NEON -> NeonBackdrop(fft) { position }
        PlayerStage.ORRERY -> OrreryBackdrop()
        PlayerStage.COMIC -> ComicBackdrop()
        PlayerStage.HARBOR -> HarborBackdrop { position }
        PlayerStage.POSTER -> {
            Crossfade(cover, Modifier.fillMaxSize().clipToBounds(), animationSpec = fade) { frame ->
                PosterBackdrop(frame.image) { position }
            }
        }
        PlayerStage.DEFAULT -> return
    }
    val facePosition = { if (stage == PlayerStage.SUNLIT && reducedMotion) 0L else position }
    val face = when (stage) {
        PlayerStage.SUNLIT -> slot.sunlitRecord(facePosition)
        PlayerStage.PRISM -> slot.prismRing(fft) { position }
        else -> slot
    }
    Box(face.coverGestures(toggleLabel, onDoubleClick, onToggle).semantics { contentDescription = toggleLabel }) {
        val artwork = Modifier.fillMaxSize().semantics { contentDescription = "歌曲封面" }
        Crossfade(cover, artwork,
            animationSpec = fade) { frame ->
            StageFace(stage, { frame.video?.frame ?: frame.image }, facePosition, song.durationMs, fft)
        }
    }
}

@Composable
private fun StageFace(stage: PlayerStage, image: () -> ImageBitmap?, position: () -> Long, duration: Long,
    spectrum: PlayerSpectrumMotion?) {
    val tape = if (stage == PlayerStage.TAPE) rememberTapeLabel() else null
    Canvas(Modifier.fillMaxSize()) {
        if (stage == PlayerStage.VECTOR) {
            drawVectorCover(image())
            return@Canvas
        }
        val scale = size.minDimension / 1000f
        if (scale <= 0f) return@Canvas
        withTransform({ scale(scale, scale, Offset.Zero) }) {
            val art = image()
            when (stage) {
                PlayerStage.PEACH -> drawPeachCover(art)
                PlayerStage.COLLECTION -> drawJacket(art, 0, 0, 1000)
                PlayerStage.VINYL -> drawVinyl(art, position(), duration)
                PlayerStage.SUNLIT -> drawSunlitDisc(art, position())
                PlayerStage.TAPE -> drawTape(art, position(), duration, checkNotNull(tape))
                PlayerStage.NEON -> drawNeonCover(art, position(), spectrum)
                PlayerStage.POSTER -> drawPosterPrint(art)
                PlayerStage.ORRERY -> drawOrrery(art, position())
                PlayerStage.COMIC -> drawComicCover(art, position())
                PlayerStage.HARBOR -> drawHarborCover(art)
                PlayerStage.PRISM -> drawPrismLabel(art)
                PlayerStage.VECTOR, PlayerStage.DEFAULT -> Unit
            }
        }
    }
}

internal val stageCenter = Offset(500f, 500f)

/** Center-crop rectangular jackets without making a new bitmap for each frame of a video. */
internal fun DrawScope.drawJacket(art: ImageBitmap?, x: Int, y: Int, edge: Int) {
    if (art == null) {
        drawRect(Brush.linearGradient(listOf(Color(0xfff18763), Color(0xff351f58), Color(0xff1f8992)),
            Offset(x.toFloat(), y.toFloat()), Offset(x + edge.toFloat(), y + edge.toFloat())),
            Offset(x.toFloat(), y.toFloat()), Size(edge.toFloat(), edge.toFloat()))
        val mid = Offset(x + edge * .5f, y + edge * .5f)
        repeat(7) { drawCircle(Color.White.copy(alpha = .4f), edge * (.09f + it * .045f), mid,
            style = Stroke(edge * .009f)) }
        return
    }
    val side = minOf(art.width, art.height)
    drawImage(art, IntOffset((art.width - side) / 2, (art.height - side) / 2), IntSize(side, side),
        IntOffset(x, y), IntSize(edge, edge), filterQuality = FilterQuality.Medium)
}

@Composable
private fun PosterBackdrop(art: ImageBitmap?, position: () -> Long) {
    if (art != null) {
        Image(art, null, Modifier.fillMaxSize().graphicsLayer {
            val phase = (position() % 60_000) * (2.0 * Math.PI / 60_000)
            scaleX = 1.14f + .055f * cos(phase).toFloat()
            scaleY = scaleX
            translationX = size.width * .036f * sin(phase).toFloat()
            translationY = size.height * .03f * cos(phase).toFloat()
        }, contentScale = ContentScale.Crop)
    } else Canvas(Modifier.fillMaxSize()) {
        drawRect(Brush.linearGradient(listOf(Color(0xff5b91a8), Color(0xff923b56), Color(0xff100b25))))
    }
    Canvas(Modifier.fillMaxSize()) {
        drawRect(Brush.verticalGradient(0f to Color(0x99060712), .38f to Color(0x9505070d),
            .68f to Color(0xb3090913), 1f to Color(0xf5030409)))
        val corner = size.minDimension * .047f
        val inset = size.minDimension * .034f
        for (x in listOf(inset, size.width - inset)) for (y in listOf(inset, size.height - inset)) {
            val start = Offset(x, y)
            val color = Color.White.copy(alpha = .55f)
            drawLine(color, start, Offset(x + if (x == inset) corner else -corner, y), density)
            drawLine(color, start, Offset(x, y + if (y == inset) corner else -corner), density)
        }
    }
}

private fun DrawScope.drawPosterPrint(art: ImageBitmap?) {
    drawRect(Color(0xff121216), Offset.Zero, Size(1000f, 1000f))
    drawJacket(art, 0, 50, 900)
    for (i in 0..6) drawRect(Color(0xffe9e3d6), Offset(932f, 60f + i * 135f),
        Size(42f, 68f))
}
