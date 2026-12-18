package io.github.gaboron.amllspw.host

import androidx.compose.runtime.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import io.github.gaboron.amllspw.ui.LocalBadApple
import io.github.gaboron.amllspw.ui.RenderOptions
import io.github.gaboron.amllspw.ui.badAppleInk
import io.github.gaboron.amllspw.ui.badAppleOutput
import io.github.gaboron.amllspw.ui.NativeLyricsSurface
import io.github.gaboron.amllspw.ui.LyricsScene
import io.github.gaboron.amllspw.ui.LocalPlayerLyricFraming
import io.github.gaboron.amllspw.ui.LocalHdrVisible
import io.github.gaboron.amllspw.timeline.PlaybackClock

/** Host adapter only: the drawing layer receives values and callbacks, never Workshop API objects. */
@Composable
internal fun NativeLyricsContent(runtime: AmllRuntime, modifier: Modifier, showSecondary: Boolean,
    options: RenderOptions = runtime.preferences.options.collectAsState().value) {
    val presentation by runtime.presentation.collectAsState()
    val loop by runtime.lyricLoop.collectAsState()
    val mix by runtime.mix.collectAsState()
    val framing = LocalPlayerLyricFraming.current
    val hdr = rememberHdrLyrics(options.requestsHdr && LocalHdrVisible.current)
    val sceneOptions = if (options.typography.fontSizeSp == null && framing.fontSize != null)
        options.copy(typography = options.typography.copy(fontSizeSp = framing.fontSize)) else options
    // The host can still mount the standalone column when the full-page hook is unavailable.
    val surface = if (options.badApple && !LocalBadApple.current)
        modifier.badAppleOutput(true).background(Color.Black).badAppleInk(true) else modifier
    LyricsContextMenu(runtime, presentation, options, surface) {
        LyricsScene(presentation, sceneOptions, Modifier.fillMaxSize(), runtime::nextPoem, framing.color, framing.horizontalPaddingDp,
            mixHandoff = mix?.isIncoming(presentation.trackKey) == true) { scene ->
            // A departing track keeps its last playhead instead of jumping to zero during the fade.
            val lastPlayback = remember(scene.trackKey) { arrayOf(PlaybackClock.Sample(0L, null, 0L, null)) }
            val readPlayback = {
                // The host's onTime callback freezes when its own lyric document is empty (e.g. raw TTML).
                val sample = if (scene.trackKey == presentation.trackKey) runtime.clock.sample(scene.trackKey) else null
                lastPlayback[0] = sample?.takeIf { it.playbackRate != null } ?: lastPlayback[0].copy(playing = false)
                lastPlayback[0]
            }
            NativeLyricsSurface(scene, sceneOptions.copy(background = false), Modifier.fillMaxSize(),
                { readPlayback().positionMs }, { runtime.seekTo(scene.trackKey, it) }, showSecondary,
                onPlaybackSample = readPlayback, alignPosition = framing.position, alignAnchor = framing.anchor,
                foregroundColor = framing.color, horizontalPaddingDp = framing.horizontalPaddingDp,
                adaptiveInk = framing.adaptiveInk || options.badApple, hdr = if (LocalHdrVisible.current) hdr else null,
                loop = loop.takeIf { scene.trackKey == presentation.trackKey && scene.document == presentation.document },
                onLoopPoint = { runtime.selectLoop(scene, it) })
        }
    }
}
