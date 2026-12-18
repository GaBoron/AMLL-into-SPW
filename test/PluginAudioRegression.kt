package io.github.gaboron.amllspw.verify

import io.github.gaboron.amllspw.spectrum.*
import io.github.gaboron.amllspw.timeline.PlaybackClock
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.*

internal fun verifyPluginAudio() {
    verifyBeats()
    for (rate in listOf(44100, 48000, 96000, 192000)) verifyWaveform(rate)
    verifyPluginTransport()
}

private fun verifyBeats() {
    val rate = 44100
    val startMs = 12345L
    val period = 60000.0 / 128
    val offset = 1637.0
    var frame = 0L
    val grid = checkNotNull(BeatDetector.detect(rate, 2, startMs) { samples ->
        for (i in samples.indices step 2) {
            val ms = frame++ * 1000.0 / rate - offset
            val age = ms % period
            val kick = if (ms >= 0 && age < 80) sin(age * .4) * exp(-age / 18) else 0.0
            samples[i] = kick.toFloat()
            samples[i + 1] = -samples[i]
        }
        samples.size
    })
    check(abs(grid.periodMs - period) < 1.0)
    check(abs(grid.firstBeatMs - startMs - offset) < 8)
    check(BeatDetector.detect(rate, 1, 0) { it.size } == null)
    verifySpectralBeats()

    val exact = BeatGrid(60000.0 / 137, 207.5)
    var last = -1L
    repeat(10000) { index ->
        last = exact.frameAtOrAfter(last + 1, rate)
        check(last == ((exact.firstBeatMs + index * exact.periodMs) * rate / 1000).roundToLong())
    }

    val cursor = BeatCursor(1000)
    val delayed = BeatGrid(500.0, 1637.0)
    check(cursor.due(null, 0) && !cursor.due(null, 499) && cursor.due(null, 500))
    check(!cursor.due(delayed, 600) && cursor.due(delayed, 1137))
    check(cursor.due(delayed, 1637))
    val adjusted = delayed.copy(firstBeatMs = 1641.0)
    check(!cursor.due(adjusted, 1638) && !cursor.due(adjusted, 1641))
    check(cursor.due(adjusted, 2141))
    cursor.reset()
    check(cursor.due(delayed, 7120) && !cursor.due(delayed, 7137) && cursor.due(delayed, 7637))
    cursor.reset()
    check(cursor.due(delayed, 7150) && cursor.due(delayed, 7637))
    cursor.reset()
    val estimate = BeatGrid(400.0, 8060.0, estimated = true)
    check(cursor.due(null, 5000) && !cursor.due(estimate, 5100))
    check(cursor.due(estimate, 5260) && cursor.due(estimate, 5660))
}

private fun verifySpectralBeats() {
    // Switch between two FFT bins without changing RMS or adding a bass pulse.
    // The arbitrary decoder packet length must not change the spectral hop.
    val rate = 48000
    val startMs = 4200L
    var frame = 0
    val grid = checkNotNull(BeatDetector.detect(rate, 1, startMs) { samples ->
        val count = 1373
        repeat(count) { i ->
            val frequency = if (frame % rate < rate / 2) 750 else 1500
            samples[i] = (.4 * sin(2 * PI * frequency * frame / rate)).toFloat()
            frame++
        }
        count
    })
    check(!grid.estimated && abs(grid.periodMs - 500.0) < 1.5)
    check(abs(grid.firstBeatMs - startMs - 500.0) < 12)
}

private fun verifyWaveform(rate: Int) {
    val steps = ArrayDeque(listOf(0f, 1f, .25f))
    val gain = PcmGain(rate, 2, steps::removeFirst)
    val grid = BeatGrid(60000.0 / 127, 7300.0)
    gain.reset(7100)
    val up = rate / 5
    val down = up + (rate * grid.periodMs / 1000).roundToInt()
    val input = FloatArray(2 * (down + 2 * (rate / 2000))) { if (it % 2 == 0) .8f else -.8f }
    val pcm = ByteArray(input.size * 2)
    // Vary packet alignment so both boundaries land inside device writes.
    var offset = 0
    val packet = ByteArray(317 * 4)
    while (offset < input.size) {
        val count = min(317 * 2, input.size - offset)
        gain.render(input, count, packet, grid)
        packet.copyInto(pcm, offset * 2, 0, count * 2)
        offset += count
    }
    fun sample(i: Int) = ((pcm[i * 2].toInt() and 255) or (pcm[i * 2 + 1].toInt() shl 8)) / 32767f
    val ramp = rate / 2000
    check(sample(2 * (up - 1)) == 0f)
    check(sample(2 * up) in 0f.. .05f)
    check(abs(sample(2 * (up + ramp - 1)) - .8f) < .001f)
    check(abs(sample(2 * (down - 1)) - .8f) < .001f)
    check(abs(sample(2 * (down + ramp)) - .2f) < .001f)
    for (i in input.indices step 2) check(abs(sample(i) + sample(i + 1)) < .0001f)
}

private fun verifyPluginTransport() {
    val position = AtomicReference(PlaybackClock.Sample(2000, true, 0, 1f))
    val stored = AtomicReference(.21f)
    val writes = CopyOnWriteArrayList<Float>()
    val errors = CopyOnWriteArrayList<Throwable>()
    val audio = object : PluginAudio {
        override val rate = 48000
        override val channels = 2
        override val queuedFrames = 0
        val seeks = CopyOnWriteArrayList<Long>()
        @Volatile var packets = 0
        @Volatile var closed = false
        @Volatile var flushed = false
        override fun seek(positionMs: Long) { seeks.add(positionMs) }
        override fun ready(bytes: Int) = true
        override fun read(samples: FloatArray): Int {
            Thread.sleep(3)
            samples.fill(if (packets % 25 == 0) .9f else .25f)
            return samples.size
        }
        override fun write(pcm: ByteArray, bytes: Int) {
            check(writes.last() == 0f && pcm.any { it != 0.toByte() })
            flushed = false
            packets++
            position.updateAndGet { it.copy(positionMs = it.positionMs + 4) }
        }
        override fun discard() { flushed = true }
        override fun close() { closed = true }
    }
    fun await(condition: () -> Boolean) {
        val end = System.nanoTime() + 2_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < end) { "Output timeout: $errors $writes" }
            Thread.sleep(2)
        }
    }
    val ready = CountDownLatch(1)
    val owner = DynamicVolume(stored::get, { writes.add(it) }, openAudio = {
        ready.await()
        audio
    }, detectBeats = { _, _ -> null }, nextPercent = { if (it == 80) 40 else 80 }) { errors.add(it) }
    val session = checkNotNull(owner.start("id|test.wav", position::get))
    try {
        session.tick()
        check(writes.single() == .8f && session.level.value == .8f)
        ready.countDown()
        await { audio.packets >= 32 }
        check(writes == listOf(.8f, 0f) && audio.seeks.single() == 2000L)
        check(session.level.value == .8f)
        position.set(PlaybackClock.Sample(7000, true, 1, 1f))
        session.tick()
        await { audio.seeks.size == 2 }
        check(audio.seeks.last() in 7000..7004)
        await { session.level.value == .4f }
        position.updateAndGet { it.copy(playing = false) }
        await { audio.flushed && writes.last() == .21f && session.level.value == null }
        position.updateAndGet { it.copy(playing = true) }
        await { session.level.value != null }
        stored.set(0f)
        await { audio.flushed && session.level.value == null }
        stored.set(.36f)
        await { session.level.value != null && !audio.flushed }
    } finally {
        ready.countDown()
        owner.close()
    }
    await { audio.closed }
    check(audio.flushed && writes.last() == .36f && errors.isEmpty())
    val failed = DynamicVolume(stored::get, { writes.add(it) },
        openAudio = { error("No output line") }, detectBeats = { _, ms -> BeatGrid(500.0, ms.toDouble()) },
        nextPercent = { 79 }) { errors.add(it) }
    failed.use {
        val fallback = checkNotNull(it.start("id|test.wav", position::get))
        await { errors.isNotEmpty() }
        check(writes.last() == .36f)
        await {
            fallback.tick()
            writes.last() == .79f
        }
    }
    check(writes.last() == .36f)
}
