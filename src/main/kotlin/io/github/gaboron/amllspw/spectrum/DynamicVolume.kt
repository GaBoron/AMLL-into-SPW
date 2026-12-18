package io.github.gaboron.amllspw.spectrum

import io.github.gaboron.amllspw.timeline.PlaybackClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.random.Random

private const val MIN_CHANGE = 20

/** Draw uniformly from both allowed intervals, including 0 and 100 at the edges. */
internal fun nextVolumePercent(previous: Int?): Int {
    if (previous == null) return Random.nextInt(101)
    val lowerCount = (previous - MIN_CHANGE + 1).coerceAtLeast(0)
    val upperStart = previous + MIN_CHANGE
    val upperCount = (101 - upperStart).coerceAtLeast(0)
    val index = Random.nextInt(lowerCount + upperCount)
    return if (index < lowerCount) index else upperStart + index - lowerCount
}

/** Only the live channel changes. The user's saved volume remains the restore point. */
internal class DynamicVolume(
    private val readStored: () -> Float,
    private val playAt: (Float) -> Unit,
    private val openAudio: ((String) -> PluginAudio)? = null,
    private val detectBeats: (String, Long) -> BeatGrid?,
    private val nextPercent: (Int?) -> Int = ::nextVolumePercent,
    private val onFailure: (Throwable) -> Unit,
) : AutoCloseable {
    private data class Calibration(val generation: Long, val grid: BeatGrid)

    private var current: Session? = null
    private var closed = false

    @Synchronized
    fun start(trackKey: String, playback: () -> PlaybackClock.Sample): Session? {
        if (closed) return null
        current?.close()
        return Session(trackKey, playback).also {
            current = it
            it.startPlayback()
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        current?.close()
    }

    // Decoder reads can finish after page dismissal, track switch or plugin unload.
    inner class Session(
        private val trackKey: String,
        private val playback: () -> PlaybackClock.Sample,
    ) : AutoCloseable {
        val level = MutableStateFlow<Float?>(null)
        @Volatile private var calibration: Calibration? = null
        private val analysisScope = CoroutineScope(Dispatchers.IO)
        private var analysis: Job? = null
        private var lastScan: PlaybackClock.Sample? = null
        private var player: PcmPlayback? = null
        private var lastStored: Float? = null
        private var previousPercent: Int? = null
        private val hostBeats = BeatCursor(1000)
        private var generation: Long? = null

        private fun beatsFor(seekGeneration: Long): BeatGrid? =
            calibration?.takeIf { it.generation == seekGeneration }?.grid

        private fun nextLevel(): Float {
            val percent = nextPercent(previousPercent)
            previousPercent = percent
            return percent / 100f
        }

        internal fun startPlayback() {
            if (openAudio == null || trackKey.isEmpty()) return
            val output = PcmPlayback(
                { openAudio(trackKey) }, playback, ::storedVolume, ::routeAudio, ::nextLevel, ::beatsFor,
            ) { error ->
                synchronized(this@DynamicVolume) {
                    if (current !== this) return@synchronized
                    player = null
                    restore(storedVolume())
                    onFailure(error)
                }
            }
            player = output
            output.start()
        }

        // Keep overlapping windows around the current position. A seek supersedes an unfinished scan.
        private fun followBeats(sample: PlaybackClock.Sample) {
            val previous = lastScan
            if (previous != null && previous.seekGeneration == sample.seekGeneration &&
                sample.positionMs - previous.positionMs in -500L..5999L) return
            analysis?.cancel()
            lastScan = sample
            analysis = analysisScope.launch {
                try {
                    val grid = runInterruptible { detectBeats(trackKey, sample.positionMs) } ?: return@launch
                    synchronized(this@DynamicVolume) {
                        if (current === this@Session && lastScan === sample && isActive &&
                            playback().seekGeneration == sample.seekGeneration) {
                            calibration = Calibration(sample.seekGeneration, grid)
                        }
                    }
                } catch (error: Throwable) {
                    if (isActive) onFailure(error)
                }
            }
        }

        // Mute SPW only after the independent output has decoded its first packet.
        private fun routeAudio(gain: Float?, stored: Float) = synchronized(this@DynamicVolume) {
            if (current !== this || player == null) return@synchronized
            if (gain == null) {
                restore(stored)
            } else {
                if (level.value == null || stored != lastStored) playAt(0f)
                level.value = gain
            }
            lastStored = stored
        }

        /** The fallback uses song time so speed changes and pauses preserve the beat. */
        fun tick() = synchronized(this@DynamicVolume) {
            if (current !== this) return@synchronized
            try {
                val sample = playback()
                if (sample.playing == true) followBeats(sample)
                if (player != null) return@synchronized
                val stored = storedVolume()
                val grid = beatsFor(sample.seekGeneration)
                if (generation != sample.seekGeneration || stored == 0f || sample.playing != true || grid == null) {
                    hostBeats.reset()
                    restore(stored)
                    generation = sample.seekGeneration
                }
                if (stored == 0f || sample.playing != true || grid == null) return@synchronized
                val previous = level.value
                if (hostBeats.due(grid, sample.positionMs)) {
                    val target = nextLevel()
                    playAt(target)
                    level.value = target
                } else if (previous != null && stored != lastStored) {
                    playAt(previous)
                }
                lastStored = stored
            } catch (error: Exception) {
                close()
                onFailure(error)
            }
        }

        private fun storedVolume() = readStored().takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f

        private fun restore(stored: Float) {
            if (level.value == null) return
            playAt(stored)
            level.value = null
        }

        override fun close() {
            synchronized(this@DynamicVolume) {
                if (current !== this) return
                current = null
                analysisScope.cancel()
                runCatching { player?.close() }.onFailure(onFailure)
                if (level.value != null) runCatching { restore(storedVolume()) }.onFailure(onFailure)
            }
        }
    }
}
