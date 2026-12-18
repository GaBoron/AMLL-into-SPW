package io.github.gaboron.amllspw.spectrum

import io.github.gaboron.amllspw.timeline.PlaybackClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.random.Random

internal class VolumeStep(
    percent: Int = Random.nextInt(101),
    val durationMs: Int = Random.nextInt(500, 1001),
) {
    val level = percent / 100f
}

/** Only the live channel changes. The user's saved volume remains the restore point. */
internal class DynamicVolume(
    private val readStored: () -> Float,
    private val playAt: (Float) -> Unit,
    private val openAudio: ((String) -> PluginAudio)? = null,
    private val nextStep: () -> VolumeStep = { VolumeStep() },
    private val onFailure: (Throwable) -> Unit,
) : AutoCloseable {
    private var current: Session? = null
    private var closed = false

    @Synchronized
    fun start(trackKey: String, playback: () -> PlaybackClock.Sample): Session? {
        if (closed) return null
        current?.close()
        return Session(playback).also {
            current = it
            it.startPlayback(trackKey)
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        current?.close()
    }

    // Decoder reads can finish after page dismissal, track switch or plugin unload.
    inner class Session(private val playback: () -> PlaybackClock.Sample) : AutoCloseable {
        val level = MutableStateFlow<Float?>(null)
        private var player: PcmPlayback? = null
        private var lastStored: Float? = null
        private var nextChange = 0L
        private var generation = 0L

        internal fun startPlayback(trackKey: String) {
            if (openAudio == null || trackKey.isEmpty()) return
            val output = PcmPlayback({ openAudio(trackKey) }, playback, ::storedVolume, ::routeAudio, nextStep) { error ->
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

        /** The fallback runs on the player's existing polling loop, even without spectrum data. */
        fun tick(nowNanos: Long = System.nanoTime()) = synchronized(this@DynamicVolume) {
            if (current !== this || player != null) return@synchronized
            try {
                val stored = storedVolume()
                val sample = playback()
                val previous = level.value
                if (stored == 0f || sample.playing != true) {
                    restore(stored)
                } else if (previous == null || generation != sample.seekGeneration || nowNanos - nextChange >= 0L) {
                    val step = nextStep()
                    playAt(step.level)
                    level.value = step.level
                    generation = sample.seekGeneration
                    nextChange = nowNanos + step.durationMs * 1_000_000L
                } else if (stored != lastStored) {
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
                runCatching { player?.close() }.onFailure(onFailure)
                if (level.value != null) runCatching { restore(storedVolume()) }.onFailure(onFailure)
            }
        }
    }
}
