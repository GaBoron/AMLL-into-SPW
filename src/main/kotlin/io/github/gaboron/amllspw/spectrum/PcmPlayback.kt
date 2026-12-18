package io.github.gaboron.amllspw.spectrum

import io.github.gaboron.amllspw.timeline.PlaybackClock
import kotlin.math.abs

/** One exclusive decoder and output line per local playback session. Counts are interleaved samples. */
internal interface PluginAudio : AutoCloseable {
    val rate: Int
    val channels: Int
    val queuedFrames: Int
    fun seek(positionMs: Long)
    fun read(samples: FloatArray): Int
    fun ready(bytes: Int): Boolean
    fun write(pcm: ByteArray, bytes: Int)
    fun discard()
}

/** SPW remains the transport clock. Only a prepared, current session can take over the sound. */
internal class PcmPlayback(
    private val mode: VolumeMode,
    private val openAudio: () -> PluginAudio,
    private val openMeter: (() -> OutputMeter)?,
    private val clock: () -> PlaybackClock.Sample,
    private val storedVolume: () -> Float,
    private val route: (Float?, Float) -> Unit,
    private val onFailure: (Throwable) -> Unit,
    private val fallback: (Throwable) -> Unit,
) : AutoCloseable {
    @Volatile private var stopped = false
    @Volatile private var outputScale = 1f
    private val outputLock = Any()
    private var output: PluginAudio? = null
    private val worker = Thread(::run, "amll-pcm-output").apply { isDaemon = true }

    fun start() = worker.start()

    private fun run() {
        try {
            while (!stopped && (clock().playing != true || storedVolume() == 0f)) Thread.sleep(10)
            if (stopped) return
            openAudio().use { audio ->
                synchronized(outputLock) {
                    if (stopped) return
                    output = audio
                }
                try {
                    // Endpoint enumeration can block for longer than the entire output buffer.
                    val monitor = openMeter?.let {
                        OutputMonitor(it, { !stopped }, { scale, _ ->
                            outputScale = scale?.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 1f
                        }, onFailure, OutputMeter::outputScale)
                    }
                    monitor.use { pump(audio) }
                } finally {
                    synchronized(outputLock) { output = null }
                }
            }
        } catch (error: Throwable) {
            if (!stopped) fallback(error)
        }
    }

    private fun pump(audio: PluginAudio) {
        val rate = audio.rate
        val channels = audio.channels
        val gain = PcmGain(mode, rate, channels)
        // Group writes for the device only. Each group contains eight independent gain ramps.
        val samples = FloatArray((rate / 2000) * 8 * channels)
        val pcm = ByteArray(samples.size * 2)
        var generation: Long? = null
        var origin = 0L
        var submitted = 0L
        var lastWrite = 0L
        var exhausted = false
        while (!stopped) {
            val sample = clock()
            val stored = storedVolume()
            if (sample.playing != true || stored == 0f) {
                if (generation != null) {
                    synchronized(outputLock) { audio.discard() }
                    route(null, stored)
                    generation = null
                }
                Thread.sleep(10)
                continue
            }
            val now = System.nanoTime()
            val queued = audio.queuedFrames
            val position = origin + (submitted - queued) * 1000 / rate
            val seek = generation != sample.seekGeneration
            if (seek || !exhausted && abs(position - sample.positionMs) > 100 && submitted > 0) {
                synchronized(outputLock) { audio.discard() }
                origin = sample.positionMs.coerceAtLeast(0)
                audio.seek(origin)
                generation = sample.seekGeneration
                submitted = 0
                if (seek) lastWrite = now
                exhausted = false
                gain.reset()
            }
            if (exhausted) {
                if (queued == 0 || now - lastWrite > 100_000_000L) route(null, stored)
                Thread.sleep(8)
                continue
            }
            if (!audio.ready(pcm.size)) {
                check(now - lastWrite < 500_000_000L) { "音频输出设备无响应" }
                Thread.sleep(1)
                continue
            }
            val count = audio.read(samples)
            if (count == 0) {
                check(submitted > 0) { "无法读取本地音频" }
                exhausted = true
                continue
            }
            val level = gain.render(samples, count, pcm, outputScale)
            // File reads can finish after a seek, pause or teardown.
            val current = clock()
            if (stopped || current.playing != true || current.seekGeneration != generation || storedVolume() == 0f) continue
            route(level, stored)
            synchronized(outputLock) {
                if (stopped) return
                audio.write(pcm, count * 2)
            }
            submitted += count / channels
            lastWrite = System.nanoTime()
        }
    }

    override fun close() {
        stopped = true
        worker.interrupt()
        // Flush synchronously before returning the live channel to the host.
        synchronized(outputLock) { output?.discard() }
    }
}
