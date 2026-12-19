package io.github.gaboron.amllspw.spectrum

/** One exclusive SPW decoder and Java Sound output per song. Counts are interleaved samples. */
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

/** Execute device commands on a JVM worker so the decoder and line stay on their owning thread. */
internal class PcmPlayback(
    private val openAudio: () -> PluginAudio,
    private val session: DynamicVolume.Session,
    private val fallback: (Throwable) -> Unit,
) : AutoCloseable {
    @Volatile private var stopped = false
    private val outputLock = Any()
    private var output: PluginAudio? = null
    private val worker = Thread(::run, "amll-pcm-output").apply { isDaemon = true }

    fun start() = worker.start()

    private fun run() {
        try {
            while (!stopped && !session.canOpen()) Thread.sleep(10)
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
        val samples = FloatArray(session.attach(audio) ?: return)
        val pcm = ByteArray(samples.size * 2)
        while (!stopped) {
            when (val command = session.poll(audio, pcm.size) ?: return) {
                NativeVolume.DISCARD -> continue
                NativeVolume.READ -> {
                    val count = audio.read(samples)
                    if (!session.render(samples, count, pcm)) continue
                    synchronized(outputLock) {
                        if (stopped) return
                        audio.write(pcm, count * 2)
                    }
                }
                else -> if (command >= 0) audio.seek(command) else Thread.sleep(-command)
            }
        }
    }

    override fun close() {
        stopped = true
        worker.interrupt()
        // Flush synchronously before returning the live channel to the host.
        synchronized(outputLock) { output?.discard() }
    }
}
