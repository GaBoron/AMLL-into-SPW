package io.github.gaboron.amllspw.spectrum

internal interface OutputMeter : AutoCloseable {
    /** Null when no session is available. Zero is a valid silent sample. */
    fun peak(): Float?
}

/** Keep COM activation, reads and release on the same thread, independent of UI and decoder latency. */
internal class OutputMonitor(
    open: () -> OutputMeter,
    playing: () -> Boolean,
    accept: (Float?, Float) -> Unit,
    onFailure: (Throwable) -> Unit,
) : AutoCloseable {
    @Volatile private var stopped = false

    private val worker = Thread({
        try {
            open().use { meter ->
                var previous = System.nanoTime()
                while (!stopped) {
                    val active = playing()
                    val peak = if (active) meter.peak() else 0f
                    val now = System.nanoTime()
                    if (!stopped) accept(peak, (now - previous) / 1_000_000_000f)
                    previous = now
                    Thread.sleep(if (active) 8L else 32L)
                }
            }
        } catch (failure: Throwable) {
            if (!stopped) {
                accept(null, 0f)
                onFailure(failure)
            }
        }
    }, "amll-output-meter").apply {
        isDaemon = true
        start()
    }

    override fun close() {
        stopped = true
        worker.interrupt()
    }
}
