package io.github.gaboron.amllspw.host

import io.github.gaboron.amllspw.interop.localMediaPath
import io.github.gaboron.amllspw.spectrum.BeatDetector
import io.github.gaboron.amllspw.spectrum.BeatGrid
import io.github.gaboron.amllspw.spectrum.PluginAudio
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

/** The decoder is private to this line. Never seek or free SPW's playback channel. */
internal class NativePluginAudio private constructor(
    private val decoder: NativeAudioDecoder,
    private val line: SourceDataLine,
    private val speed: () -> Float,
) : PluginAudio {
    override val rate = decoder.sampleRate
    override val channels = decoder.channels
    override val queuedFrames: Int get() = (line.bufferSize - line.available()) / (2 * channels)

    override fun seek(positionMs: Long) {
        check(decoder.seekTo(positionMs / 1000.0)) { "插件音频定位失败" }
    }

    override fun read(samples: FloatArray): Int {
        // Let SPW handle pitch-preserving time stretch instead of seeking repeatedly to catch up.
        check(speed() == 1f) { "变速播放使用宿主音频" }
        return decoder.readPcm(samples)
    }
    override fun ready(bytes: Int) = line.available() >= bytes

    override fun write(pcm: ByteArray, bytes: Int) {
        check(line.write(pcm, 0, bytes) == bytes) { "插件音频写入失败" }
        if (!line.isRunning) line.start()
    }

    override fun discard() {
        line.stop()
        line.flush()
    }

    override fun close() {
        try {
            line.close()
        } finally {
            decoder.close()
        }
    }

    companion object {
        // Seeking ahead for tempo analysis must never move the live output decoder.
        fun detectBeats(loader: ClassLoader, trackKey: String, positionMs: Long): BeatGrid? {
            val path = localMediaPath(trackKey.substringAfterLast('|', "")) ?: return null
            if (!path.isAbsolute) return null
            val startMs = (positionMs - 3000).coerceAtLeast(0)
            return NativeAudioDecoder(loader).use { decoder ->
                if (!decoder.open(path.toString()) || decoder.sampleRate !in 8000..384000 ||
                    decoder.channels !in 1..8 || !decoder.seekTo(startMs / 1000.0)) return null
                BeatDetector.detect(decoder.sampleRate, decoder.channels, startMs, decoder::readPcm)
            }
        }

        fun open(loader: ClassLoader, trackKey: String, speed: () -> Float): NativePluginAudio {
            val path = localMediaPath(trackKey.substringAfterLast('|', ""))
            require(path != null && path.isAbsolute) { "仅支持本地歌曲" }
            val decoder = NativeAudioDecoder(loader)
            try {
                check(decoder.open(path.toString())) { "插件音频解码不可用" }
                require(decoder.channels in 1..2 && decoder.sampleRate in 8000..384000) { "音频格式不受支持" }
                val format = AudioFormat(decoder.sampleRate.toFloat(), 16, decoder.channels, true, false)
                val line = AudioSystem.getSourceDataLine(format)
                try {
                    line.open(format, decoder.sampleRate * 24 / 1000 * format.frameSize)
                    // The first start can take hundreds of milliseconds on a cold device.
                    // Prime it with silence before sampling the clock or muting SPW.
                    val silence = ByteArray(format.frameSize * (decoder.sampleRate / 1000))
                    check(line.write(silence, 0, silence.size) == silence.size)
                    line.start()
                    line.stop()
                    line.flush()
                    return NativePluginAudio(decoder, line, speed)
                } catch (error: Throwable) {
                    line.close()
                    throw error
                }
            } catch (error: Throwable) {
                decoder.close()
                throw error
            }
        }
    }
}
