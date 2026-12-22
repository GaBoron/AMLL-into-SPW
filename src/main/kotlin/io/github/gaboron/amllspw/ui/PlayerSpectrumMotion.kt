package io.github.gaboron.amllspw.ui

import androidx.compose.runtime.*
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.core.NativeHandle
import io.github.gaboron.amllspw.spectrum.NativeSpectrum
import io.github.gaboron.amllspw.spectrum.DynamicVolume
import io.github.gaboron.amllspw.spectrum.SpectrumFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Musical band envelopes preserve their motion across pauses, seeks and track changes. */
@Stable
internal class PlayerSpectrumMotion(val bands: Int = 48) {
    private val engine = NativeHandle(NativeSpectrum.create(bands), NativeSpectrum::release)
    private val levels = FloatArray(bands + 1)
    private val signal = MutableStateFlow(0L)
    private var revision by mutableIntStateOf(0)
    var moving = false
        private set
    internal var volumeAttached by mutableStateOf(false)
    var volumeSession by mutableStateOf<DynamicVolume.Session?>(null)

    fun accept(frame: SpectrumFrame?, seconds: Float = 1f / 60f, detectBass: Boolean = false) {
        moving = engine.access {
            NativeSpectrum.accept(it, frame?.sampleRate ?: -1, frame?.magnitudes,
                frame?.detailMagnitudes, seconds, detectBass)
        }
        if (moving) signal.value++
    }

    fun advance(seconds: Float) {
        if (seconds <= 0f) return
        moving = engine.access { NativeSpectrum.advance(it, seconds, levels) }
        revision++
    }

    fun level(band: Int): Float {
        revision // Register the draw scope's snapshot read without publishing a new array each frame.
        return levels[band]
    }

    fun bassExpansion(): Float {
        revision
        return levels[bands]
    }

    suspend fun animate() {
        var stamp = 0L
        while (true) {
            val seen = signal.value
            if (!moving) {
                signal.first { it != seen }
                stamp = 0L
            }
            withFrameNanos { now ->
                val dt = if (stamp == 0L) 1f / 60f else (now - stamp).coerceAtLeast(0L) / 1_000_000_000f
                stamp = now
                advance(dt)
            }
        }
    }
}

@Composable
internal fun rememberPlayerSpectrum(
    read: () -> SpectrumFrame?, onActive: () -> Unit, onIdle: () -> Unit, pageExpanded: Boolean, detectBass: Boolean,
    dynamicVolume: DynamicVolume?, trackKey: String, playback: () -> PlaybackClock.Sample,
): PlayerSpectrumMotion {
    val reader by rememberUpdatedState(read)
    val clock by rememberUpdatedState(playback)
    val bassEnabled by rememberUpdatedState(detectBass)
    val motion = remember { PlayerSpectrumMotion() }
    // The volume rail and flow share one decoder even when both use it.
    if (!pageExpanded || !LocalPlayerVisible.current || (!detectBass && !motion.volumeAttached)) return motion
    DisposableEffect(motion) {
        onActive()
        onDispose(onIdle)
    }
    if (dynamicVolume != null && motion.volumeAttached) DisposableEffect(dynamicVolume, trackKey) {
        motion.volumeSession = dynamicVolume.start(trackKey) { clock() }
        onDispose {
            motion.volumeSession?.close()
            motion.volumeSession = null
        }
    }
    // A slow spectrum read must not delay a new song's scan or host volume changes.
    motion.volumeSession?.let { session ->
        LaunchedEffect(session) {
            withContext(Dispatchers.Default) {
                while (true) {
                    session.tick()
                    delay(16)
                }
            }
        }
    }
    val metrics = visibleMetrics()
    LaunchedEffect(motion, metrics) {
        launch { motion.animate() }
        var previous = System.nanoTime()
        while (true) {
            val frame = withContext(Dispatchers.Default) {
                runCatching { reader() }.getOrNull()
            }
            val now = System.nanoTime()
            if (frame != null) metrics?.use(io.github.gaboron.amllspw.telemetry.Feature.SPECTRUM)
            motion.accept(frame, (now - previous) / 1_000_000_000f, detectBass = bassEnabled)
            previous = now
            delay(16)
        }
    }
    return motion
}
