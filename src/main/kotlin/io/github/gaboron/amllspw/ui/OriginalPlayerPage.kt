// SPDX-License-Identifier: AGPL-3.0-only
// Port of react-full/layout and PrebuiltLyricPlayer (4d8e027), SteveXMH and AMLL contributors.
package io.github.gaboron.amllspw.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.gaboron.amllspw.cover.CoverVideoDecoder
import io.github.gaboron.amllspw.lyrics.originalLyrics
import io.github.gaboron.amllspw.timeline.PlaybackClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class OriginalLayout(val style: AmllPlayerStyle, settings: OriginalSettings, video: Boolean, immersion: Float = 0f) {
    private val w = style.width
    private val h = style.height
    private val tall = style.vertical
    private val inset = if (w <= 480) 20f else 48f
    private val small = minOf(if (w <= 480) 72f else 96f, w * .25f)
    private val top = minOf(80f, h * .16f)
    private val edge = if (w <= 480) 32f else 48f
    val immersive = immersion < 1f && tall && when (settings.cover) {
        OriginalCover.AUTO -> video
        OriginalCover.NORMAL -> false
        OriginalCover.IMMERSIVE -> true
    }
    private val bottom = if (tall) h - (h * .06f).coerceIn(16f, 64f) else
        (style.controlsTop + style.controlsHeight + style.gap).coerceAtMost(h - style.bottomButton)
    val buttonTop = if (tall) bottom - style.bottomButton else bottom
    private val controlsBottom = if (settings.showButtons) buttonTop else bottom
    private val controlsHeight = minOf(h * .54f,
        2.5f * style.infoSize + (if (settings.showAlbum) style.infoSize * 1.25f else 0f) +
            24f + style.timeSize * 1.25f + (if (settings.showVolume) 24f + style.volumeInset else 0f) +
            (if (settings.controls == OriginalControls.NONE) 0f else h * .1f) + h * .095f)
    val controlsTop = controlsBottom - controlsHeight
    private val large = minOf(w - edge * 2, controlsTop - top - 12f).coerceAtLeast(1f)
    private val column = (w - 2 * style.gap) * .45f
    private val regularHeader = if (tall) Rect(inset, top, inset + small, top + small) else
        style.cover(false).let { it.translate((column - it.width) / 2 - it.left, 0f) }
    val header = lerp(regularHeader, style.immersivePlayerCover(false), immersion)
    private val regularFull = when {
        !tall -> style.cover(true)
        immersive -> Rect(0f, 0f, w, minOf(w, controlsTop + h * .15f))
        else -> Rect((w - large) / 2, (top + controlsTop - large) / 2,
            (w + large) / 2, (top + controlsTop + large) / 2)
    }
    val full = lerp(regularFull, style.immersivePlayerCover(true), immersion)
    val lyrics = if (tall) Rect(0f, header.bottom, w, maxOf(header.bottom, buttonTop)) else {
        val left = column + style.gap
        val available = (w - 2 * style.gap) * .55f
        Rect(left, style.coverTop - h * .04f - style.gap, left + available *
            (if (style.compactControls) .92f else .85f), style.controlsTop + style.controlsHeight)
    }
    val focus = if (tall) .1f else ((header.center.y - lyrics.top) / lyrics.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
    fun controls(cover: Rect) = if (tall) Rect(edge, controlsTop, w - edge, controlsBottom) else style.controls(cover)
}

private fun Modifier.frame(rect: Rect) = offset(rect.left.dp, rect.top.dp)
    .size(rect.width.coerceAtLeast(1f).dp, rect.height.coerceAtLeast(1f).dp)

@Composable
internal fun OriginalPlayerPage(song: LyricsPresentation, options: RenderOptions, modifier: Modifier,
    preview: CoverPreview, direction: Int, playback: () -> PlaybackClock.Sample, seek: (Long) -> Unit,
    transport: (String) -> Unit, readVolume: () -> Float?, changeVolume: (Float) -> Unit,
    readMode: () -> String?, changeMode: (String) -> Unit, queue: @Composable (Float, Float) -> Unit,
    spectrum: PlayerSpectrumMotion, change: (OriginalSettings?) -> Unit, menu: (@Composable (Float) -> Unit)?,
    onTogether: (() -> Unit)?, lyricsHidden: MutableState<Boolean>, onExitImmersive: () -> Unit,
    immersion: Float, chromeAlpha: Float) {
    // Keep the same popup state as the button moves between the two portrait layouts.
    val currentMenu by rememberUpdatedState(menu)
    val more = remember { movableContentOf<Float> { side -> currentMenu?.invoke(side) } }
    val video = rememberAnimatedPlayerCover((preview as? CoverPreview.Ready)?.cover, false)
    val settings = checkNotNull(options.original)
    val quality = rememberOriginalQuality(song.animatedCover?.audio.takeUnless { song.externalPlayback })
    var hidden by lyricsHidden
    val showing by animateFloatAsState(if (hidden) 0f else 1f, tween(500, easing = CubicBezierEasing(.5f, 0f, .5f, 1f)))
    val lyricAlpha by animateFloatAsState(if (hidden) 0f else 1f,
        if (hidden) tween(250) else tween(500, delayMillis = 250))
    BoxWithConstraints(modifier.fillMaxSize().clipToBounds().background(Color(0xff111111))) {
        val style = AmllPlayerStyle(maxWidth.value, maxHeight.value, original = true,
            pinnedVolume = settings.showVolume && options.dynamicVolume && !song.externalPlayback)
        val minimal = options.immersivePlayer
        val layout = OriginalLayout(style, settings, video != null, immersion)
        val cover = lerp(layout.full, layout.header, showing)
        val density = LocalDensity.current
        if (video != null) {
            val edge = CoverVideoDecoder.outputEdge(cover.width * density.density)
            LaunchedEffect(edge, video) {
                if (video.outputEdge != 0) kotlinx.coroutines.delay(240)
                video.outputEdge = edge
            }
        }
        OriginalBackdrop(song, video?.poster, settings, spectrum)
        OriginalArtwork(song, video, direction, layout.immersive && hidden,
            maxOf(cover.width * .02f, style.height * .007f), Modifier.frame(cover), playback, transport)
        if (minimal) ImmersiveCoverButton(Modifier.frame(cover), if (hidden) "显示歌词" else "隐藏歌词",
            onExitImmersive) { hidden = !hidden }
        if (layout.immersive && showing < 1f) Box(Modifier.frame(cover).graphicsLayer { alpha = (1f - showing) * (1f - immersion) }
            .background(Brush.verticalGradient(0f to Color.Transparent, .7f to Color.Transparent, 1f to Color(0xff111111))))
        Box(Modifier.fillMaxSize().badAppleInk()) {
            val controlsAlpha = chromeAlpha * if (style.vertical) 1f - showing else 1f
            val menuInHeader = style.vertical && showing >= .5f
            if (controlsAlpha > 0f) {
                PlayerControls(song, style, options, Modifier.frame(layout.controls(cover))
                    .graphicsLayer { alpha = controlsAlpha }, playback, seek, transport, readVolume,
                    changeVolume, readMode, changeMode, spectrum = spectrum, quality = quality,
                    onToggleTime = { change(settings.copy(remainingTime = !settings.remainingTime)) }) {
                    OriginalInfo(song, settings, style.infoSize, style.menuSize, more.takeUnless { menuInHeader })
                }
            }
            if (chromeAlpha > 0f && menuInHeader) {
                val left = cover.right + 16f
                Box(Modifier.offset(left.dp, layout.header.top.dp)
                    .size((style.width - left - layout.header.left).coerceAtLeast(1f).dp, layout.header.height.dp)
                    .graphicsLayer { alpha = chromeAlpha * (2f * showing - 1f) }, contentAlignment = Alignment.CenterStart) {
                    OriginalInfo(song, settings, style.smallInfoSize, style.menuSize, more)
                }
            }
            if (lyricAlpha > 0f) {
                OriginalLyricColumn(song, options, layout, Modifier.frame(layout.lyrics)
                    .graphicsLayer { alpha = lyricAlpha }, playback, seek)
            }
            if (chromeAlpha > 0f && settings.showButtons) OriginalBottomControls(style, hidden,
                Modifier.offset(y = layout.buttonTop.dp).graphicsLayer { alpha = chromeAlpha },
                queue, onTogether) { hidden = !hidden }
        }
    }
}

@Composable
private fun OriginalLyricColumn(song: LyricsPresentation, options: RenderOptions, layout: OriginalLayout,
    modifier: Modifier, playback: () -> PlaybackClock.Sample, seek: (Long) -> Unit) {
    val style = layout.style
    val size = checkNotNull(options.original).size.sp(style.width, style.height)
    val source = song.authoredDocument ?: song.document
    key(song.trackKey, source, song.offsetMs) {
        val optimized by produceState<LyricsPresentation?>(null) {
            value = withContext(Dispatchers.Default) {
                LyricsPresentation(trackKey = song.trackKey, document = source.originalLyrics(), offsetMs = song.offsetMs)
            }
        }
        val scene = optimized
        if (scene != null) {
            NativeLyricsSurface(scene, options.copy(typography = options.typography.copy(fontSizeSp = size)), modifier,
                { playback().positionMs }, seek, true, onPlaybackSample = playback, bottomContent = LyricFooterContent(),
                alignPosition = layout.focus, alignAnchor = if (style.vertical) 0f else .5f, foregroundColor = Color.White,
                horizontalPaddingDp = if (style.width <= 500) 20f else size.toFloat(),
                adaptiveInk = options.badApple)
        }
    }
}

@Composable
private fun OriginalInfo(song: LyricsPresentation, settings: OriginalSettings, font: Float, side: Float,
    menu: (@Composable (Float) -> Unit)?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clipToBounds()) {
            @Composable fun line(value: String, primary: Boolean) {
                BasicText(value, Modifier.basicMarquee(iterations = Int.MAX_VALUE), maxLines = 1, softWrap = false,
                    style = TextStyle(fontSize = font.sp, lineHeight = (font * 1.25f).sp,
                        fontWeight = FontWeight.SemiBold, color = Color.White.copy(alpha = if (primary) .9f else .45f)))
            }
            if (settings.showTitle) line(song.title.ifBlank { "未知歌曲" }, true)
            if (settings.showArtist) line(song.artist.ifBlank { "未知创作者" }, false)
            if (settings.showAlbum && song.album.isNotBlank()) line(song.album, false)
        }
        Spacer(Modifier.width(16.dp))
        if (menu != null) menu(side) else Spacer(Modifier.size(side.dp))
    }
}
