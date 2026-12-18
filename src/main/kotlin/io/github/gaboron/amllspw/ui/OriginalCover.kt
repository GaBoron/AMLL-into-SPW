// SPDX-License-Identifier: AGPL-3.0-only
// react-full/Cover (4d8e027), SteveXMH and AMLL contributors.
package io.github.gaboron.amllspw.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.gaboron.amllspw.timeline.PlaybackClock
import kotlinx.coroutines.delay

internal fun originalCoverAction(zone: Int, playing: Boolean) = when (zone) {
    0 -> "previous"
    2 -> "next"
    else -> if (playing) "pause" else "play"
}

private data class CoverFrame(val key: String, val image: ImageBitmap?, val video: AnimatedPlayerCover?)

@Composable
internal fun OriginalArtwork(song: LyricsPresentation, video: AnimatedPlayerCover?, direction: Int,
    immersive: Boolean, radius: Float, modifier: Modifier, onPlayback: () -> PlaybackClock.Sample,
    transport: (String) -> Unit) {
    val read by rememberUpdatedState(onPlayback)
    var playing by remember(song.trackKey) { mutableStateOf(read().playing == true) }
    VisiblePlayerEffect(song.trackKey) {
        while (true) {
            playing = read().playing == true
            delay(100)
        }
    }
    var pointer by remember(song.trackKey) { mutableStateOf<Offset?>(null) }
    val side = when {
        (pointer?.x ?: .5f) < .25f -> -1f
        (pointer?.x ?: .5f) > .75f -> 1f
        else -> 0f
    }
    val x = animateFloatAsState(((pointer?.x ?: .5f) - .5f) * 12f, spring(1.24f, 800f))
    val y = animateFloatAsState(((pointer?.y ?: .5f) - .5f) * 8f, spring(1.24f, 800f))
    val edge = animateFloatAsState(side, spring(1.04f, 433f))
    val zoom = animateFloatAsState(when {
        immersive -> 1f
        pointer != null -> if (playing) 1.02f else 1f
        playing -> 1f
        else -> .75f
    }, spring(.926f, 467f))
    val shape = RoundedCornerShape(if (immersive) 0.dp else radius.dp)
    var previous by remember { mutableStateOf<CoverFrame?>(null) }
    val current = CoverFrame(song.trackKey, song.artwork, video)
    val displayed = if (song.artworkLoading && video == null) previous ?: current else current
    SideEffect { previous = displayed }
    Box(modifier.pointerInput(song.trackKey) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull() ?: continue
                pointer = if (event.type == PointerEventType.Exit || change.type == PointerType.Touch && !change.pressed)
                    null else Offset((change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f),
                        (change.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f))
            }
        }
    }) {
        AnimatedContent(displayed, Modifier.fillMaxSize().graphicsLayer {
            scaleX = zoom.value
            scaleY = scaleX
            if (!immersive) {
                translationX = x.value.dp.toPx() - edge.value * size.width * .06f
                translationY = y.value.dp.toPx()
                rotationY = edge.value * 2f
            }
        }, contentKey = { it.key }, transitionSpec = {
            val slide = spring<androidx.compose.ui.unit.IntOffset>(.924f, 244f)
            val enter = slideInHorizontally(slide) { (direction * it * .14f).toInt() } +
                scaleIn(initialScale = .99f) + fadeIn(tween(160))
            val exit = slideOutHorizontally(slide) { (-direction * it * .04f).toInt() } + fadeOut(tween(140, 160))
            // OriginalLayout already animates the cover bounds when lyric visibility changes.
            (enter togetherWith exit) using null
        }, label = "album") { frame ->
            Box(Modifier.fillMaxSize().shadow(if (immersive) 0.dp else 20.dp, shape).clip(shape)
                .background(Color(0xff303034))) {
                val art = frame.video?.frame ?: frame.image
                if (art != null) Image(art, if (frame.key == displayed.key) "歌曲封面" else null,
                    Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
        Row(Modifier.fillMaxSize()) {
            repeat(3) { zone ->
                val label = when (zone) { 0 -> "上一首"; 2 -> "下一首"; else -> if (playing) "暂停" else "播放" }
                Box(Modifier.weight(1f).fillMaxHeight().pointerHoverIcon(PointerIcon.Hand)
                    .clickable(interactionSource = null, indication = null, enabled = song.trackKey.isNotEmpty() &&
                        song.transportAvailable, role = Role.Button, onClickLabel = label) {
                        transport(originalCoverAction(zone, read().playing == true))
                    })
            }
        }
    }
}
