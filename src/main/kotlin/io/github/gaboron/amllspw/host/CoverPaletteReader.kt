package io.github.gaboron.amllspw.host

import io.github.gaboron.amllspw.diagnostics.AmllLog
import com.xuncorp.spw.workshop.api.WorkshopApi
import io.github.gaboron.amllspw.cover.NativeCover
import io.github.gaboron.amllspw.core.NativeHandle
import io.github.gaboron.amllspw.cover.FlowArtwork
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.awt.image.BufferedImage
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap

/** Deduplicated artwork requests and a bounded color cache, independent of lyric IO. */
internal class CoverPaletteReader(
    private val cover: (String) -> CompletionStage<ByteArray?> = { WorkshopApi.library.getCoverById(it) },
) : AutoCloseable {
    data class Colors(val palette: List<Int>, val lyric: Int, val glow: Int = lyric,
        val artwork: ImageBitmap, val fingerprint: String) {
        val flowArtwork = FlowArtwork(artwork)
    }

    private val decoder = Executors.newSingleThreadExecutor { r -> Thread(r, "amll-cover-colors").apply { isDaemon = true } }
    private val cache = NativeHandle(NativeCover.newCache(), NativeCover::freeCache)
    // The native LRU owns slot assignment. Only the Compose objects stay on the JVM.
    private val slots = arrayOfNulls<Colors>(32)
    private val pending = mutableMapOf<String, CompletableFuture<Colors?>>()
    private var closed = false

    @Synchronized
    fun load(trackId: String, refresh: Boolean = false): CompletableFuture<Colors?> {
        if (closed || trackId.isBlank()) return CompletableFuture.completedFuture(null)
        pending[trackId]?.let { return it }
        if (!refresh) {
            val slot = cache.access { NativeCover.lookup(it, trackId, false) }
            if (slot >= 0) return CompletableFuture.completedFuture(slots[slot])
        }
        val result = CompletableFuture<Colors?>()
        pending[trackId] = result
        runCatching {
            // Apply the timeout to our dependent stage, never to the host-owned future.
            cover(trackId).thenApplyAsync({ bytes -> bytes?.let(::decode) }, decoder)
                .toCompletableFuture().orTimeout(3, TimeUnit.SECONDS)
        }.onSuccess { request ->
            request.whenComplete { colors, error -> complete(trackId, result, colors, error) }
        }.onFailure { error -> complete(trackId, result, null, error) }
        return result
    }

    private fun complete(trackId: String, result: CompletableFuture<Colors?>, colors: Colors?, error: Throwable?) {
        synchronized(this) {
            if (pending[trackId] !== result) return
            pending.remove(trackId)
            // Missing artwork is cacheable; failed/timed-out requests may be retried later.
            if (!closed && error == null) {
                val slot = cache.access { NativeCover.publish(it, trackId, colors?.fingerprint.orEmpty()) }
                slots[slot] = colors
            }
        }
        if (error != null) AmllLog.warn("封面加载失败", error)
        else AmllLog.debug { "封面加载完成 available=${colors != null}" }
        result.complete(colors)
    }

    private fun decode(bytes: ByteArray): Colors? {
        val fingerprint = NativeCover.fingerprint(bytes)
        synchronized(this) {
            if (closed) return null
            val slot = cache.access { NativeCover.lookup(it, fingerprint, true) }
            if (slot >= 0) return slots[slot]
        }
        val data = NativeCover.thumbnail(bytes) ?: return null
        val image = BufferedImage(data[0], data[1], BufferedImage.TYPE_INT_ARGB)
        image.setRGB(0, 0, image.width, image.height, data, 8, image.width)
        return Colors(data.slice(4..7), data[2], data[3], image.toComposeImageBitmap(), fingerprint)
    }
    override fun close() {
        val requests = synchronized(this) {
            closed = true
            pending.values.toList().also { pending.clear(); slots.fill(null); cache.close() }
        }
        requests.forEach { it.cancel(false) }
        decoder.shutdownNow()
    }
}
