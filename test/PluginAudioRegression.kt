package io.github.gaboron.amllspw.verify

import io.github.gaboron.amllspw.spectrum.*
import io.github.gaboron.amllspw.timeline.PlaybackClock
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.*

internal fun verifyPluginAudio() {
    val steps = VolumeSteps()
    check(steps.update(.5f, 0.0) == .5f)
    check(steps.update(.54f, .25) == .5f)
    val high = steps.update(.48f, .25)
    check(steps.update(.54f, .25) == high)
    val low = steps.update(.48f, .25)
    check(high - low > .30f) { "Compressed beat barely moved: $low..$high" }
    check(steps.update(.48f, .5) == .48f) { "A steady signal should settle" }
    for (rate in listOf(44100, 48000, 96000, 192000)) {
        for (mode in VolumeMode.entries) verifyWaveform(rate, mode)
    }
    verifyPluginTransport()
}

private fun verifyWaveform(rate: Int, mode: VolumeMode) {
    val gain = PcmGain(mode, rate, 2)
    val reference = (2 * 10.0.pow(-18.0 / 20)).toFloat()
    val frames = rate / 2000
    val input = FloatArray(2 * frames)
    val pcm = ByteArray(input.size * 2)
    fun block(level: Float, scale: Float = 1f): Float {
        for (i in input.indices step 2) {
            input[i] = level
            input[i + 1] = -level
        }
        return gain.render(input, input.size, pcm, scale)
    }
    fun sample(i: Int) = ((pcm[i * 2].toInt() and 255) or (pcm[i * 2 + 1].toInt() shl 8)) / 32767f
    val ticks = ceil(rate * .5 / frames).toInt()
    val initial = block(reference)
    check(abs(initial - .5f) < .002f)
    check(block(.85f) == initial)
    repeat(ticks - 2) { check(block(reference) == initial) }
    val hit = block(reference)
    val applied = sample(input.lastIndex - 1) / reference
    check(abs(applied - hit) < .0001f && abs(sample(input.lastIndex) + applied * reference) < .0001f)
    check(if (mode == VolumeMode.GAIN) applied > .72f else applied < .28f)
    check(abs(sample(0) / reference - initial) < .03f)
    repeat(ticks - 2) { check(block(reference) == hit) }
    repeat(3) { block(reference) }
    check(abs(block(reference) - .5f) < .015f)
    repeat(ticks + 1) { block(reference, .25f) }
    check(if (mode == VolumeMode.GAIN) block(reference, .25f) < .3f else block(reference, .25f) > .7f)
    check(block(reference, 0f) == 0f)
    check(block(reference, 0f) == 0f && pcm.all { it == 0.toByte() })
    gain.reset()
    check(abs(block(reference) - .5f) < .002f)
    check(block(1f) in .08f.. .85f)
    // A late hit must not leak into the quiet part of the same device write.
    gain.reset()
    repeat(ticks - 4) { block(reference) }
    val packet = FloatArray(frames * 8 * 2) { if (it < frames * 8) reference else .85f }
    val rendered = ByteArray(packet.size * 2)
    gain.render(packet, packet.size, rendered, 1f)
    fun left(frame: Int) = ((rendered[frame * 4].toInt() and 255) or
        (rendered[frame * 4 + 1].toInt() shl 8)) / 32767f
    check(abs(left(frames * 4 - 1) / reference - .5f) < .001f)
    val afterHit = left(frames * 5 - 1) / .85f
    check(if (mode == VolumeMode.GAIN) afterHit > .72f else afterHit < .28f)
    println("PCM $mode $rate Hz: half-second hold and stereo ramp passed")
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
    val owner = DynamicVolume(stored::get, { writes.add(it) }, openAudio = { audio }) { errors.add(it) }
    val session = checkNotNull(owner.start(VolumeMode.GAIN, "id|test.wav", position::get))
    try {
        await { audio.packets >= 32 }
        check(writes == listOf(0f) && audio.seeks.single() == 2000L)
        check(session.accept(null, .016f) != null)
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
        openAudio = { error("No output line") }) { errors.add(it) }
    failed.use {
        val fallback = checkNotNull(it.start(VolumeMode.GAIN, "id|test.wav", position::get))
        await { errors.isNotEmpty() }
        check(writes.last() == .36f)
        fallback.observe(.7f, .008f)
        check(writes.last() in .6f.. .85f)
    }
    check(writes.last() == .36f)
}
