package io.github.gaboron.amllspw.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle

private class LastTrackProgress {
    var key = ""
    var displayed = 0f
}

/** Retargets from the width actually on screen, including in the middle of a rapid skip. */
@Composable
internal fun rememberDisplayedTrackProgress(track: String, progress: Float, snap: Boolean): Float {
    val last = remember { LastTrackProgress() }
    val from = remember(track) { last.displayed.takeIf { last.key.isNotEmpty() && track.isNotEmpty() } }
    val transition = remember(track) { Animatable(if (from == null) 1f else 0f) }
    LaunchedEffect(track, snap) {
        if (snap) transition.snapTo(1f)
        else if (from != null) transition.animateTo(1f, tween(320))
    }
    val displayed = if (snap || from == null) progress else from + (progress - from) * transition.value
    SideEffect {
        last.key = track
        last.displayed = displayed
    }
    return displayed
}

private data class ClockDigit(val glyph: Char, val seconds: Long)

internal data class PlayerWholeTime(val elapsed: Long, val total: Long) {
    val remaining: Long get() = total - elapsed
}

internal fun playerWholeTime(positionMs: Long, durationMs: Long): PlayerWholeTime {
    val duration = durationMs.coerceAtLeast(0L)
    // Derive both moving labels from one tick even when the duration has a fractional tail.
    return PlayerWholeTime(positionMs.coerceIn(0L, duration) / 1_000L, duration / 1_000L)
}

@Composable
internal fun PlayerClockText(value: String, seconds: Long, style: TextStyle, modifier: Modifier, reducedMotion: Boolean) {
    val tabular = style.copy(fontFeatureSettings = "tnum")
    Box(modifier) {
        if (reducedMotion) BasicText(value, style = tabular)
        else Row(Modifier.clearAndSetSemantics { text = AnnotatedString(value) },
            verticalAlignment = Alignment.CenterVertically) {
            for ((index, glyph) in value.withIndex()) key(value.lastIndex - index) {
                if (!glyph.isDigit()) BasicText(glyph.toString(), style = tabular)
                else AnimatedContent(ClockDigit(glyph, seconds), Modifier.clipToBounds(), contentKey = { it.glyph },
                    transitionSpec = {
                        val direction = if (targetState.seconds >= initialState.seconds) 1 else -1
                        val enter = slideInVertically(tween(190)) { it * direction } + fadeIn(tween(150))
                        val exit = slideOutVertically(tween(170)) { -it * direction } + fadeOut(tween(130))
                        enter togetherWith exit
                    }, label = "playback clock digit") {
                    BasicText(it.glyph.toString(), style = tabular)
                }
            }
        }
    }
}
