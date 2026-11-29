package io.github.gaboron.amllspw.ui

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import io.github.gaboron.amllspw.cover.ImmersiveRevealProgress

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
internal fun rememberImmersiveMixProgress(mix: PlayerMix, ready: Boolean): ImmersiveRevealProgress {
    val finished = mix.phase == MixPhase.Finished
    // Keep the preview target across the musical handoff, just as the ordinary sleeves do.
    val target = when {
        !ready -> 0f
        finished -> 1f
        else -> .35f
    }
    val state = remember(mix.sequence) { MutableTransitionState(if (finished) target else 0f) }
    state.targetState = target
    val transition = rememberTransition(state, label = "immersive cover reveal")
    val ground by transition.animateFloat(
        transitionSpec = { spring(1f, if (targetState == 1f) 130f else 76f, .001f) },
        label = "background",
    ) { it }
    val detail by transition.animateFloat(transitionSpec = { spring(1f, 110f, .001f) }, label = "cover detail") {
        if (it == 1f) 1f else 0f
    }
    return ImmersiveRevealProgress(ground, detail)
}
