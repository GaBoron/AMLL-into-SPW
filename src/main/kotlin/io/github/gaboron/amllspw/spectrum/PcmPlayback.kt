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
    private val openAudio: () -> PluginAudio,
    private val clock: () -> PlaybackClock.Sample,
    private val storedVolume: () -> Float,
    private val route: (Float?, Float) -> Unit,
    private val nextLevel: () -> Float,
    private val beats: () -> BeatGrid?,
    private val fallback: (Throwable) -> Unit,
) : AutoCloseable {
    @Volatile private var stopped = false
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
                    pump(audio)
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
        val gain = PcmGain(rate, channels, nextLevel)
        var displayed = 0f
        var pending: Float? = null
        // Keep device writes short even while the gain is held between steps.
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
            var heard = submitted - queued
            val position = origin + heard * 1000 / rate
            val seek = generation != sample.seekGeneration
            if (seek || !exhausted && abs(position - sample.positionMs) > 100 && submitted > 0) {
                synchronized(outputLock) { audio.discard() }
                origin = sample.positionMs.coerceAtLeast(0)
                audio.seek(origin)
                generation = sample.seekGeneration
                submitted = 0
                heard = 0
                if (seek) lastWrite = now
                exhausted = false
                pending = null
                gain.reset(origin, restart = seek)
            }
            // Show each gain when playback reaches the corresponding song frame.
            if (pending != null && heard >= gain.changeFrame) {
                displayed = pending
                pending = null
                route(displayed, stored)
            }
            if (exhausted) {
                if (queued == 0 || now - lastWrite > 100_000_000L) route(null, stored)
                // A decoder can also return zero on a read error. If transport keeps
                // advancing past the decoded end, let the host take over the effect.
                check(sample.positionMs <= origin + submitted * 1000 / rate + 250) { "插件音频提前结束" }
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
            val level = gain.render(samples, count, pcm, beats())
            // File reads can finish after a seek, pause or teardown.
            val current = clock()
            if (stopped || current.playing != true || current.seekGeneration != generation || storedVolume() == 0f) continue
            if (heard >= gain.changeFrame) {
                displayed = level
            } else {
                pending = level
            }
            route(displayed, stored)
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
