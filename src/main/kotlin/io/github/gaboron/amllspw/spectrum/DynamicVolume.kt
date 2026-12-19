package io.github.gaboron.amllspw.spectrum

import io.github.gaboron.amllspw.core.NativeHandle
import io.github.gaboron.amllspw.timeline.PlaybackClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

/** Serializes SPW writes with ownership changes. Rust owns the beat grid, volume and route. */
internal class DynamicVolume(
    private val readStored: () -> Float,
    private val playAt: (Float) -> Unit,
    private val openAudio: ((String) -> PluginAudio)? = null,
    private val detectBeats: (String, Long) -> BeatGrid?,
    private val nextPercent: VolumeDraw? = null,
    private val onFailure: (Throwable) -> Unit,
) : AutoCloseable {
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

    inner class Session(
        private val trackKey: String,
        private val playback: () -> PlaybackClock.Sample,
    ) : AutoCloseable {
        val level = MutableStateFlow<Float?>(null)
        private val engine = NativeHandle(NativeVolume.create(), NativeVolume::release)
        private val route = FloatArray(2)
        private val analysisScope = CoroutineScope(Dispatchers.IO)
        private var analysis: Job? = null
        private var player: PcmPlayback? = null

        // A negative command means leave the host untouched. A negative level hides the overlay.
        private fun publish() {
            if (route[0] >= 0f) playAt(route[0])
            level.value = route[1].takeIf { it >= 0f }
        }

        internal fun startPlayback() {
            if (openAudio == null || trackKey.isEmpty()) return
            val output = PcmPlayback({ openAudio(trackKey) }, this) { error ->
                synchronized(this@DynamicVolume) {
                    if (current !== this) return@synchronized
                    player = null
                    runCatching { detach(closing = false) }.onFailure(onFailure)
                    onFailure(error)
                }
            }
            player = output
            output.start()
        }

        private fun scan(sample: PlaybackClock.Sample) {
            analysis?.cancel()
            analysis = analysisScope.launch {
                try {
                    val grid = runInterruptible { detectBeats(trackKey, sample.positionMs) } ?: return@launch
                    synchronized(this@DynamicVolume) {
                        if (current !== this@Session || !isActive ||
                            playback().seekGeneration != sample.seekGeneration) return@synchronized
                        engine.access {
                            NativeVolume.calibrate(it, sample.positionMs, sample.seekGeneration,
                                grid.periodMs, grid.firstBeatMs, grid.estimated)
                        }
                    }
                } catch (error: Throwable) {
                    if (isActive) onFailure(error)
                }
            }
        }

        fun tick() = synchronized(this@DynamicVolume) {
            if (current !== this) return@synchronized
            try {
                val sample = playback()
                val requested = engine.access {
                    NativeVolume.tick(it, sample.positionMs, sample.seekGeneration, sample.playing == true,
                        storedVolume(), analysis?.isActive == true, nextPercent, route)
                }
                publish()
                if (requested) scan(sample)
            } catch (error: Exception) {
                close()
                onFailure(error)
            }
        }

        private fun storedVolume() = readStored().takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f

        internal fun canOpen() = playback().playing == true && storedVolume() > 0f

        internal fun attach(audio: PluginAudio): Int? = synchronized(this@DynamicVolume) {
            if (current !== this) return@synchronized null
            engine.access { NativeVolume.attach(it, audio.rate, audio.channels) }
        }

        internal fun poll(audio: PluginAudio, bytes: Int): Long? = synchronized(this@DynamicVolume) {
            if (current !== this) return@synchronized null
            val sample = playback()
            val command = engine.access {
                NativeVolume.poll(it, sample.positionMs, sample.seekGeneration, sample.playing == true,
                    storedVolume(), audio.queuedFrames, audio.ready(bytes), System.nanoTime(), route)
            }
            if (command == NativeVolume.DISCARD || command >= 0) audio.discard()
            publish()
            command
        }

        internal fun render(samples: FloatArray, count: Int, pcm: ByteArray) = synchronized(this@DynamicVolume) {
            if (current !== this) return@synchronized false
            val sample = playback()
            val ready = engine.access {
                NativeVolume.render(it, sample.positionMs, sample.seekGeneration, sample.playing == true,
                    storedVolume(), samples, count, pcm, System.nanoTime(), nextPercent, route)
            }
            if (ready) publish()
            ready
        }

        private fun detach(closing: Boolean) {
            engine.access { NativeVolume.detach(it, storedVolume(), closing, route) }
            publish()
        }

        override fun close() {
            synchronized(this@DynamicVolume) {
                if (current !== this) return
                current = null
                analysisScope.cancel()
                try {
                    runCatching { player?.close() }.onFailure(onFailure)
                    runCatching { detach(closing = true) }.onFailure(onFailure)
                } finally {
                    engine.close()
                }
            }
        }
    }
}
