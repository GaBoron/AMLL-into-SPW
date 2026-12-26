package io.github.gaboron.amllspw.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.delay

/** Keeps the outgoing document/poem alive while switching between the two native surfaces. */
@Composable
@OptIn(ExperimentalAnimationApi::class)
internal fun LyricsScene(presentation: LyricsPresentation, options: RenderOptions, modifier: Modifier,
    onNextPoem: (String) -> Unit, foregroundColor: Color? = null, horizontalPaddingDp: Float? = null,
    mixHandoff: Boolean = false, lyrics: @Composable (LyricsPresentation) -> Unit) {
    var lastReady by remember { mutableStateOf<LyricsPresentation?>(null) }
    SideEffect {
        if (!presentation.loading) lastReady = presentation.takeIf { it.trackKey.isNotEmpty() }
    }
    var holdExpired by remember(presentation.trackKey) { mutableStateOf(false) }
    val hold = mixHandoff && presentation.loading && options.effectiveLyricTransitionMotion
    LaunchedEffect(presentation.trackKey, hold) {
        if (hold) {
            delay(280)
            holdExpired = true
        }
    }
    val displayed = if (hold && !holdExpired) lastReady ?: presentation else presentation
    val transition = updateTransition(displayed, label = "lyrics scene")
    val duration = when {
        !options.effectiveLyricTransitionMotion -> 0
        mixHandoff -> 260
        else -> 320
    }
    transition.Crossfade(modifier = modifier, animationSpec = tween(duration),
        contentKey = {
            it.trackKey to when {
                it.loading -> "loading"
                it.isInstrumental && it.poem != null -> "instrumental"
                else -> "lyrics"
            }
        }) { scene ->
        val poem = scene.poem
        if (scene.isInstrumental && poem != null) {
            val footer = remember(scene.document, scene.footer) { LyricFooterContent.from(scene.document, scene.footer) }
            val color = foregroundColor ?: if (options.coloredLyrics) Color(scene.lyricColor) else Color.White
            InstrumentalPoetrySurface(poem, options, color,
                Modifier.fillMaxSize(), footer, horizontalPaddingDp) { onNextPoem(scene.trackKey) }
        } else {
            val visible = LocalHdrVisible.current && !transition.isRunning && transition.currentState == displayed
            CompositionLocalProvider(LocalHdrVisible provides visible) { lyrics(scene) }
        }
    }
}
