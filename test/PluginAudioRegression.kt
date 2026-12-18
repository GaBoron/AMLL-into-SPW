package io.github.gaboron.amllspw.verify

import io.github.gaboron.amllspw.spectrum.*
import io.github.gaboron.amllspw.timeline.PlaybackClock
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.*

internal fun verifyPluginAudio() {
    for (rate in listOf(44100, 48000, 96000, 192000)) verifyWaveform(rate)
    verifyPluginTransport()
}

private fun verifyWaveform(rate: Int) {
    val steps = ArrayDeque(listOf(VolumeStep(0, 500), VolumeStep(100, 1000), VolumeStep(25, 650)))
    val gain = PcmGain(rate, 2, steps::removeFirst)
    val input = FloatArray(2 * (rate / 2 + rate + 2 * (rate / 2000))) { if (it % 2 == 0) .8f else -.8f }
    val pcm = ByteArray(input.size * 2)
    // Vary packet alignment so both boundaries land inside device writes.
    var offset = 0
    val packet = ByteArray(317 * 4)
    while (offset < input.size) {
        val count = min(317 * 2, input.size - offset)
        gain.render(input, count, packet)
        packet.copyInto(pcm, offset * 2, 0, count * 2)
        offset += count
    }
    fun sample(i: Int) = ((pcm[i * 2].toInt() and 255) or (pcm[i * 2 + 1].toInt() shl 8)) / 32767f
    val up = rate / 2
    val down = up + rate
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
    val owner = DynamicVolume(stored::get, { writes.add(it) }, openAudio = { audio }, nextStep = { VolumeStep(80, 750) }) { errors.add(it) }
    val session = checkNotNull(owner.start("id|test.wav", position::get))
    try {
        await { audio.packets >= 32 }
        check(writes == listOf(0f) && audio.seeks.single() == 2000L)
        check(session.level.value == .8f)
        position.set(PlaybackClock.Sample(7000, true, 1, 1f))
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
        openAudio = { error("No output line") }, nextStep = { VolumeStep(79, 600) }) { errors.add(it) }
    failed.use {
        val fallback = checkNotNull(it.start("id|test.wav", position::get))
        await { errors.isNotEmpty() }
        check(writes.last() == .36f)
        fallback.tick()
        check(writes.last() == .79f)
    }
    check(writes.last() == .36f)
}
