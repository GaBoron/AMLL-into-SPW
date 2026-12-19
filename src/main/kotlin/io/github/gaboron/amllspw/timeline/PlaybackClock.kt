package io.github.gaboron.amllspw.timeline

import io.github.gaboron.amllspw.core.NativeHandle

internal class PlaybackClock(private val nanoTime: () -> Long = System::nanoTime) : AutoCloseable {
    data class Sample(val positionMs: Long, val playing: Boolean?, val seekGeneration: Long, val playbackRate: Float?)
    private enum class Event { SYNC, PLAYING, REQUEST, CANCEL, SEED, CLEAR }
    private val handle = NativeHandle(NativeTime.createClock(), NativeTime::dropClock)
    private val output = LongArray(4)
    private fun send(track: String, type: Event, position: Long = 0, flag: Boolean? = null, rate: Double? = null) =
        handle.access { NativeTime.event(it, track, nanoTime(), type.ordinal, position, flag.code(), rate ?: 0.0) }

    fun sync(track: String, ms: Long, seek: Boolean = false, knownRate: Double? = null) = send(track, Event.SYNC, ms, seek, knownRate)
    fun expectSeek(track: String, targetMs: Long) = send(track, Event.REQUEST, targetMs)
    fun cancelExpectedSeek(track: String, targetMs: Long) = send(track, Event.CANCEL, targetMs)
    fun playing(track: String, value: Boolean) = send(track, Event.PLAYING, flag = value)
    fun playingState(track: String) = sample(track).playing
    fun seed(track: String, positionMs: Long, isPlaying: Boolean?) = send(track, Event.SEED, positionMs, isPlaying)
    fun playbackRate(track: String) = sample(track).playbackRate
    fun now(track: String) = sample(track).positionMs
    @Synchronized fun sample(track: String): Sample = handle.access {
        NativeTime.sample(it, track, nanoTime(), output)
        Sample(output[0], when (output[1]) { 0L -> false; 1L -> true; else -> null }, output[2],
            output[3].takeIf { bits -> bits != 0L }?.let { bits -> Float.fromBits(bits.toInt()) })
    }
    fun clear() = send("", Event.CLEAR)
    override fun close() = handle.close()
}
