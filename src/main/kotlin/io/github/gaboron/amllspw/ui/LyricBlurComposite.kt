package io.github.gaboron.amllspw.ui

import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorFilter
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import org.jetbrains.skia.Rect as SkiaRect
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutorService

/** Background-composed idle rows need one texture draw, without per-frame shadow/blend layers. */
internal class LyricBlurComposite(
    private val worker: ExecutorService,
    private val alive: (Request) -> Boolean,
    private val build: (Request) -> Image,
) : AutoCloseable {
    data class Request(val owner: Any, val width: Int, val height: Int, val radius: Float, val color: Int, val shadow: Int, val shadowAlpha: Int) {
        val scale: Int get() = LyricGaussianBlur.sampleScale(radius)
        val sampledWidth: Int get() = (width + scale - 1) / scale
        val sampledHeight: Int get() = (height + scale - 1) / scale
        // The kernel returns F16. Only the finished, tinted idle row is stored as N32.
        val bytes: Int get() = sampledWidth * sampledHeight * 8
        val textureBytes: Int get() = sampledWidth * sampledHeight * 4
    }
    private data class Ready(val request: Request, val image: Image)
    private val gate = Any()
    private val visible = linkedSetOf<Request>()
    private val warming = linkedSetOf<Request>()
    private var running: Request? = null
    private var scheduled = false
    private val ready = ConcurrentLinkedQueue<Ready>()
    private val cache = LinkedHashMap<Request, Image>(16, .75f, true)
    private var cachedBytes = 0
    private var queuedBytes = 0
    private var generation = 0
    private var closed = false

    fun getOrPrepare(request: Request, prefetch: Boolean = false): Image? {
        drain()
        cache[request]?.let { return it }
        if (request.textureBytes > BUDGET / 4) return null
        synchronized(gate) {
            if (closed || running == request || request in visible) return null
            if (prefetch) {
                if (visible.isNotEmpty() || warming.size >= 3) return null
                warming.add(request)
            } else {
                warming.remove(request)
                // New viewport requests displace old misses. A still-visible miss retries next frame.
                if (visible.size >= 24) visible.remove(visible.first())
                visible.add(request)
            }
            if (scheduled) return null
            scheduled = true
        }
        worker.execute(::prepare)
        return null
    }

    private fun prepare() {
        while (true) {
            val request: Request
            val stamp: Int
            synchronized(gate) {
                val queue = if (visible.isNotEmpty()) visible else warming
                if (queue.isEmpty()) {
                    scheduled = false
                    return
                }
                request = queue.first()
                queue.remove(request)
                running = request
                stamp = generation
            }
            val image = runCatching { if (alive(request)) build(request) else null }.getOrNull()
            synchronized(gate) {
                running = null
                if (image != null) {
                    if (!closed && generation == stamp && alive(request) && queuedBytes + request.textureBytes <= BUDGET) {
                        queuedBytes += request.textureBytes
                        ready.add(Ready(request, image))
                    } else image.close()
                }
            }
        }
    }

    private fun drain() {
        while (true) {
            val item = ready.poll() ?: break
            synchronized(gate) { queuedBytes -= item.request.textureBytes }
            if (!alive(item.request) || cache.containsKey(item.request)) { item.image.close(); continue }
            cache[item.request] = item.image
            cachedBytes += item.request.textureBytes
            val entries = cache.entries.iterator()
            while (cachedBytes > BUDGET && entries.hasNext()) {
                val old = entries.next()
                cachedBytes -= old.key.textureBytes
                old.value.close()
                entries.remove()
            }
        }
    }

    fun discard(owner: Any) {
        synchronized(gate) {
            visible.removeAll { it.owner === owner }
            warming.removeAll { it.owner === owner }
        }
        val entries = cache.entries.iterator()
        while (entries.hasNext()) {
            val entry = entries.next()
            if (entry.key.owner === owner) {
                cachedBytes -= entry.key.textureBytes
                entry.value.close()
                entries.remove()
            }
        }
    }

    fun clear() {
        synchronized(gate) {
            generation++
            while (true) { (ready.poll() ?: break).image.close() }
            queuedBytes = 0
            visible.clear()
            warming.clear()
        }
        cache.values.forEach { it.close() }
        cache.clear()
        cachedBytes = 0
    }

    override fun close() {
        synchronized(gate) { closed = true }
        clear()
    }

    private companion object { const val BUDGET = 32 * 1024 * 1024 }
}

internal fun composeLyricBlur(request: LyricBlurComposite.Request, mask: Image): Image {
    val info = ImageInfo.makeN32Premul(request.sampledWidth, request.sampledHeight)
    return Surface.makeRaster(info).use { surface ->
        val bounds = SkiaRect.makeWH(request.sampledWidth.toFloat(), request.sampledHeight.toFloat())
        Paint().use { shadow ->
            if (request.shadow > 0 && request.shadowAlpha > 0) ImageFilter.makeDropShadow(0f, 0f,
                request.shadow.toFloat() / request.scale, request.shadow.toFloat() / request.scale,
                request.shadowAlpha shl 24).use { shadow.imageFilter = it }
            val canvas = surface.canvas
            canvas.saveLayer(Canvas.SaveLayerRec(bounds, shadow, null, null,
                Canvas.SaveLayerFlags(Canvas.SaveLayerFlagsSet.F16ColorType)))
            try {
                ColorFilter.makeBlend(request.color, BlendMode.SRC_IN).use { tint ->
                    Paint().use { paint ->
                        paint.colorFilter = tint
                        canvas.drawImageRect(mask, lyricBlurImageBounds(mask), bounds, SamplingMode.LINEAR, paint, true)
                    }
                }
            } finally { canvas.restore() }
        }
        surface.makeImageSnapshot()
    }
}
