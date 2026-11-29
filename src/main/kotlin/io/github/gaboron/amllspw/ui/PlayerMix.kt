package io.github.gaboron.amllspw.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap

internal enum class MixPhase { Started, Handoff, Finished }

internal data class MixArtwork(val image: ImageBitmap?, val accent: Int?)

internal data class PlayerMix(
    val sequence: Long,
    val outgoingKey: String,
    val incomingId: String,
    val outgoingArtwork: MixArtwork,
    val durationMs: Long,
    val incomingArtwork: MixArtwork? = null,
    val phase: MixPhase = MixPhase.Started,
) {
    fun isIncoming(trackKey: String) = trackKey.substringBeforeLast('|') == incomingId
    fun contains(trackKey: String) = trackKey == outgoingKey || isIncoming(trackKey)
}

// A small color preview precedes the main immersive blend near the musical handoff.
internal fun immersiveMixWeight(progress: Float): Float = when {
    progress <= .20f -> progress * .6f
    progress <= .56f -> .12f + (progress - .20f) * (.54f / .36f)
    else -> .66f + (progress - .56f) * (.34f / .44f)
}.coerceIn(0f, 1f)

internal const val MIX_SLEEVE_PREVIEW = .20f

private val sleeveEntrance = spring(dampingRatio = .93f, stiffness = 150f, visibilityThreshold = .001f)
private val sleeveReturn = spring(dampingRatio = 1f, stiffness = 120f, visibilityThreshold = .001f)

@Composable
internal fun rememberMixSleeveProgress(mix: PlayerMix, ready: Boolean): State<Float> {
    val finished = mix.phase == MixPhase.Finished
    val target = when {
        !ready -> 0f
        finished -> 1f
        else -> MIX_SLEEVE_PREVIEW
    }
    val motion = remember(mix.sequence) { MutableTransitionState(if (finished) target else 0f) }
    motion.targetState = target
    return rememberTransition(motion, label = "mixed album sleeves")
        .animateFloat(transitionSpec = { if (targetState == 1f) sleeveReturn else sleeveEntrance }) { it }
}

@Composable
internal fun rememberImmersiveMixProgress(mix: PlayerMix, ready: Boolean): State<Float> {
    val phase = mix.phase
    val progress = remember(mix.sequence) {
        Animatable(when (phase) {
            MixPhase.Started -> 0f
            MixPhase.Handoff -> .5f
            MixPhase.Finished -> 1f
        })
    }
    LaunchedEffect(mix.sequence, phase, ready) {
        if (!ready) return@LaunchedEffect
        fun timing(ms: Int) = tween<Float>(ms, easing = FastOutSlowInEasing)
        when (phase) {
            MixPhase.Started -> progress.animateTo(.20f, timing(minOf(320L, mix.durationMs / 3).coerceAtLeast(1).toInt()))
            MixPhase.Handoff -> {
                progress.animateTo(.56f, timing(220))
                progress.animateTo(.82f, timing(560))
            }
            MixPhase.Finished -> progress.animateTo(1f, timing(260))
        }
    }
    return progress.asState()
}
