// SPDX-License-Identifier: AGPL-3.0-only
// Pause geometry originates from react-full/Cover at 832bad5f16ec2a7f96d06707ef927c9a4d3713d3.
package io.github.gaboron.amllspw.ui

import io.github.gaboron.amllspw.telemetry.*

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.gaboron.amllspw.timeline.PlaybackClock
import kotlinx.coroutines.delay

private data class ArtworkFrame(val track: String, val image: ImageBitmap?, val video: AnimatedPlayerCover?)

@Composable
internal fun PlayerArtwork(presentation: LyricsPresentation, modifier: Modifier, viewportHeight: Float, coverSize: Float,
    onPlayback: () -> PlaybackClock.Sample, reducedMotion: Boolean, direction: Int,
    toggleLabel: String, onToggleLyrics: () -> Unit, mix: PlayerMix? = null, mixOverflow: Float = 0f,
    video: AnimatedPlayerCover? = null, coverPending: Boolean = false, sleeveExpansion: Float = 1f) {
    val read by rememberUpdatedState(onPlayback)
    var paused by remember { mutableStateOf(read().playing == false) }
    VisiblePlayerEffect(Unit) {
        while (true) {
            paused = read().playing == false
            delay(100)
        }
    }
    val incoming = when {
        video?.inSleeve == true && presentation.artworkLoading -> null
        video != null -> {
            val sleeve = presentation.artwork?.takeIf { video.inSleeve } ?: video.poster
            ArtworkFrame(presentation.trackKey, sleeve, video)
        }
        coverPending || presentation.artworkLoading -> null
        else -> ArtworkFrame(presentation.trackKey, presentation.artwork, null)
    }
    var previous by remember { mutableStateOf(incoming) }
    if (incoming != null) SideEffect { previous = incoming }
    val frame = incoming ?: previous
    val pause by animateFloatAsState(if (mix == null && paused && frame != null) 1f else 0f,
        if (reducedMotion) snap() else tween(650, easing = CubicBezierEasing(.22f, .8f, .2f, 1f)))
    // A compact lyric header has no room for the record. Retract it as the sleeve
    // shrinks, including when the layout animation reverses partway through.
    val exposure = pause * sleeveExpansion
    val shape = RoundedCornerShape(maxOf(viewportHeight * .007f, coverSize * .02f).dp)
    val tint = LocalPlayerColor.current
    Box(modifier.graphicsLayer {
        scaleX = if (mix == null) 1f - .18f * exposure else 1f
        scaleY = scaleX
        transformOrigin = TransformOrigin(0f, .5f)
    }.clickable(interactionSource = null, indication = null, role = Role.Button, onClickLabel = toggleLabel,
        onClick = onToggleLyrics)
        .semantics { contentDescription = toggleLabel }, contentAlignment = Alignment.Center) {
        // Size the disc from the fitted sleeve width. A landscape sleeve can expose it above and below.
        val aspect = frame?.image.sleeveAspect
        if (mix == null && exposure > .001f) Canvas(Modifier.aspectRatio(aspect.coerceAtMost(1f)).graphicsLayer {
            // Start fully tucked inside even a shallow sleeve. Its edge reveals the opaque disc.
            val tucked = minOf(.58f, .84f / aspect)
            scaleX = tucked + (1f - tucked) * exposure
            scaleY = scaleX
            translationX = size.width * .3f * exposure
            rotationZ = -12f * (1f - exposure)
        }) {
            val radius = size.minDimension * .46f
            drawCircle(Brush.radialGradient(listOf(Color(0xff232326), Color(0xff09090b), Color(0xff303034), Color(0xff0c0c0e)), radius = radius), radius)
            for (i in 1..38) drawCircle(Color.White.copy(alpha = if (i % 4 == 0) .12f else .045f),
                radius * (.31f + i * .0165f), style = Stroke(.65.dp.toPx()))
            drawCircle(Brush.sweepGradient(listOf(Color.Transparent, Color.White.copy(alpha = .16f), Color.Transparent,
                Color.Transparent, Color.White.copy(alpha = .09f), Color.Transparent)), radius)
            drawCircle(tint.copy(alpha = .7f), radius * .26f)
            drawCircle(Color.Black.copy(alpha = .22f), radius * .19f, style = Stroke(radius * .025f))
            drawCircle(Color(0xff09090b), radius * .045f)
            drawCircle(Color.White.copy(alpha = .35f), radius * .05f, style = Stroke(.7.dp.toPx()))
        }
        if (mix != null) {
            val incoming = mix.incomingArtwork
            val progress = rememberMixSleeveProgress(mix, incoming != null)
            Box(Modifier.fillMaxSize()) {
                ArtworkSleeve(mix.outgoingArtwork.image, shape, paused = false, null,
                    mix.outgoingArtwork.sleeveAspect, Modifier.graphicsLayer {
                    val pair = mixingSleeves(size.width, mixOverflow.dp.toPx(), progress.value)
                    scaleX = pair.outgoing / size.width.coerceAtLeast(1f)
                    scaleY = scaleX
                    transformOrigin = TransformOrigin(0f, .5f)
                    alpha = if (pair.outgoing > 0f) 1f else 0f
                })
                if (incoming != null) ArtworkSleeve(incoming.image, shape, paused = false, null,
                    incoming.sleeveAspect, Modifier.graphicsLayer {
                    val pair = mixingSleeves(size.width, mixOverflow.dp.toPx(), progress.value)
                    translationX = pair.outgoing + pair.gap
                    translationY = -pair.incomingLift
                    scaleX = pair.incoming / size.width.coerceAtLeast(1f)
                    scaleY = scaleX
                    transformOrigin = TransformOrigin(0f, .5f)
                    alpha = if (pair.incoming > 0f) 1f else 0f
                })
            }
        } else AnimatedContent(frame, Modifier.fillMaxSize(), contentKey = { it?.track }, transitionSpec = {
            val time = if (reducedMotion) 0 else 620
            (slideInHorizontally(tween(time, easing = FastOutSlowInEasing)) { it * direction / 3 } +
                scaleIn(tween(time, easing = FastOutSlowInEasing), initialScale = .78f) + fadeIn(tween(time / 2))) togetherWith
                (slideOutHorizontally(tween(time, easing = FastOutSlowInEasing)) { -it * direction / 3 } +
                    scaleOut(tween(time, easing = FastOutSlowInEasing), targetScale = .74f) + fadeOut(tween(time * 3 / 4))) using
                SizeTransform(clip = false)
        }, label = "album sleeves") { sleeve ->
            if (sleeve?.video != null && sleeve.video.frame !== sleeve.video.poster)
                visibleMetrics()?.use(Feature.VIDEO)
            if (sleeve != null) ArtworkSleeve(sleeve.video?.frame ?: sleeve.image,
                shape, paused, "歌曲封面", sleeve.image.sleeveAspect)
        }
    }
}

internal data class MixingSleeves(val outgoing: Float, val incoming: Float, val gap: Float, val incomingLift: Float)

internal fun mixingSleeves(width: Float, overflow: Float, progress: Float): MixingSleeves {
    fun smooth(fraction: Float): Float {
        val t = fraction.coerceIn(0f, 1f)
        return (t * t * t * (10f + t * (-15f + 6f * t))).coerceIn(0f, 1f)
    }
    // The curve flattens smoothly at the resting layouts. The incoming cover rises only in transit.
    val opened = smooth(progress / MIX_SLEEVE_PREVIEW)
    val settled = smooth((progress - MIX_SLEEVE_PREVIEW) / (1f - MIX_SLEEVE_PREVIEW))
    val preview = opened * (1f - settled)
    val previewGap = width * .035f
    val previewWidth = (width + minOf(overflow, width * .55f)) * .90f - previewGap
    val incoming = previewWidth * .40f * preview + width * settled
    val arch = opened * (1f - opened) + settled * (1f - settled)
    return MixingSleeves(
        outgoing = width * (1f - opened) + previewWidth * .60f * preview,
        incoming = incoming,
        gap = previewGap * preview,
        incomingLift = (width - incoming) * .36f * arch,
    )
}

@Composable
private fun ArtworkSleeve(image: ImageBitmap?, shape: RoundedCornerShape, paused: Boolean, label: String?,
    aspect: Float, modifier: Modifier = Modifier) {
    // Mix transforms apply to the stable slot. Only the fitted sleeve receives a shadow and clipping.
    Box(Modifier.fillMaxSize().then(modifier), contentAlignment = Alignment.Center) {
        val sleeve = Modifier.aspectRatio(aspect).shadow(if (paused) 13.dp else 19.dp, shape,
            ambientColor = Color.Black.copy(alpha = .19f), spotColor = Color.Black.copy(alpha = .19f))
            .clip(shape).background(Color.Black)
        if (image != null) Image(image, label, sleeve, contentScale = ContentScale.Fit)
        else Box(sleeve.then(if (label == null) Modifier else Modifier.semantics { contentDescription = "暂无歌曲封面" }))
    }
}

internal val ImageBitmap?.sleeveAspect: Float get() = this?.let { it.width.toFloat() / it.height } ?: 1f
