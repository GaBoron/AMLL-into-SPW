package io.github.gaboron.amllspw.verify

import io.github.gaboron.amllspw.spectrum.*
import io.github.gaboron.amllspw.timeline.PlaybackClock
import java.util.concurrent.CopyOnWriteArrayList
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

    val exact = BeatGrid(60000.0 / 137, 207.5)
    var last = -1L
    repeat(10000) { index ->
        last = exact.frameAtOrAfter(last + 1, rate)
        check(last == ((exact.firstBeatMs + index * exact.periodMs) * rate / 1000).roundToLong())
    }

    val cursor = BeatCursor(1000)
    val delayed = BeatGrid(500.0, 1637.0)
    check(!cursor.due(delayed, 0) && !cursor.due(delayed, 1137))
    check(cursor.due(delayed, 1637))
    val adjusted = delayed.copy(firstBeatMs = 1641.0)
    check(!cursor.due(adjusted, 1638) && !cursor.due(adjusted, 1641))
    check(cursor.due(adjusted, 2141))
    cursor.reset()
    check(!cursor.due(delayed, 7120) && cursor.due(delayed, 7137))
    cursor.reset()
    check(!cursor.due(delayed, 7150) && cursor.due(delayed, 7637))
}

private fun verifyWaveform(rate: Int) {
    val steps = ArrayDeque(listOf(1f, .25f))
    val gain = PcmGain(rate, 2, steps::removeFirst)
    val grid = BeatGrid(60000.0 / 127, 7150.0)
    gain.reset(7100, 0f)
    val up = rate / 20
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
    val owner = DynamicVolume(stored::get, { writes.add(it) }, openAudio = { audio },
        detectBeats = { _, _ -> BeatGrid(500.0, 2075.0) }, nextPercent = { 80 }) { errors.add(it) }
    val session = checkNotNull(owner.start("id|test.wav", position::get))
    try {
        session.tick()
        await { audio.packets >= 32 }
        check(writes == listOf(0f) && audio.seeks.single() == 2000L)
        check(session.level.value == .8f)
        position.set(PlaybackClock.Sample(7000, true, 1, 1f))
        session.tick()
        await { audio.seeks.size == 2 }
        check(audio.seeks.last() in 7000..7004)
        position.updateAndGet { it.copy(playing = false) }
        await { audio.flushed && writes.last() == .21f && session.level.value == null }
        position.updateAndGet { it.copy(playing = true) }
        await { session.level.value != null }
        stored.set(0f)
        await { audio.flushed && session.level.value == null }
        stored.set(.36f)
        await { session.level.value != null && !audio.flushed }
    } finally {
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
