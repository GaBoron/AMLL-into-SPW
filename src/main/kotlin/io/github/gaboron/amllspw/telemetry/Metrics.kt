package io.github.gaboron.amllspw.telemetry

import io.github.gaboron.amllspw.lyrics.JapaneseRubyMode
import io.github.gaboron.amllspw.ui.PlayerStage
import io.github.gaboron.amllspw.ui.RenderOptions

internal object Feature {
    const val PAGE = 1
    const val FLOW = 2
    const val ENHANCED = 4
    const val IMMERSIVE = 8
    const val VIDEO = 16
    const val WORDS = 32
    const val VOICES = 64
    const val TRANSLATION = 128
    const val ROMANIZATION = 256
    const val RUBY = 512
    const val SPECTRUM = 1024
    const val INSTRUMENTAL = 2048
    const val REDUCED = 4096
    const val HDR = 8192
    const val STAGE = 16384
    const val ORIGINAL = 32768

    fun enabled(o: RenderOptions): Int {
        var bits = 0
        if (o.rebuildPlayerPage) {
            bits = PAGE or when {
                o.original != null -> ORIGINAL
                o.stage != PlayerStage.DEFAULT -> STAGE
                o.immersiveCover -> IMMERSIVE
                o.enhancedFlow -> ENHANCED
                else -> FLOW
            }
        }
        if (o.animatedCover) bits = bits or VIDEO
        if (o.translation) bits = bits or TRANSLATION
        if (o.romanization) bits = bits or ROMANIZATION
        if (o.japaneseRubyMode != JapaneseRubyMode.OFF || o.automaticCantoneseRuby || o.automaticKoreanRuby) bits = bits or RUBY
        if (o.reducedMotion) bits = bits or REDUCED
        if (o.requestsHdr) bits = bits or HDR
        return bits
    }
}

internal enum class Mode { ly, flow, enh, imm, orig, fallback }
internal enum class Fault(val severe: Boolean = false) {
    page_mount_fail(true), lyrics_mount_fail(true), core_load_fail(true), render_init_fail(true),
    render_stopped(true), jni_fail, cover_decode_fail, hdr_init_fail, spectrum_fail
}
internal enum class Fallback { page_host, flow_canvas, enh_basic, immersive_flow, cover_static, hdr_canvas }

internal class Histogram {
    var n = 0
    var nanos = 0L
    var drop = 0
    var budget_n = 0
    val h = IntArray(17)

    fun copyFrom(other: Histogram) {
        n = other.n
        nanos = other.nanos
        drop = other.drop
        budget_n = other.budget_n
        other.h.copyInto(h)
    }

    fun add(delta: Long, budget: Long) {
        if (delta <= 0 || nanos + delta > DAY_NS || n >= 100_000_000) return
        var i = 0
        while (i < edges.size && delta > edges[i]) i++
        h[i]++
        n++
        nanos += delta
        if (budget > 0) {
            budget_n++
            if (delta > budget + budget / 2) drop++
        }
    }

    companion object {
        private val edges = longArrayOf(20,40,60,80,90,100,120,140,167,200,250,334,420,500,667,1000)
            .map { it * 100_000L }.toLongArray()
    }
}

internal const val DAY_NS = 86_400_000_000_000L

internal class Daily(val day: String = "") {
    var run = 0
    var up = 0L
    var visible = 0L
    var lyrics = 0L
    var enabled = 0
    var used = 0
    var styles = 0
    var init = 0
    var first = 0
    var hz = 0
    var dpi = 0
    var gpu = "unknown"
    var backend = "unknown"
    val perf = Array(Mode.entries.size) { Histogram() }
    val errors = IntArray(Fault.entries.size)
    val fallbacks = IntArray(Fallback.entries.size)

    fun snapshot() = Daily(day).also { copy ->
        copy.run = run
        copy.up = up
        copy.visible = visible
        copy.lyrics = lyrics
        copy.enabled = enabled
        copy.used = used
        copy.styles = styles
        copy.init = init
        copy.first = first
        copy.hz = hz
        copy.dpi = dpi
        copy.gpu = gpu
        copy.backend = backend
        perf.forEachIndexed { i, histogram -> copy.perf[i].copyFrom(histogram) }
        errors.copyInto(copy.errors)
        fallbacks.copyInto(copy.fallbacks)
    }
}

// No serialization, native queries or IO while the render thread holds this monitor.
internal class Metrics(var daily: Daily, private var last: Long = System.nanoTime()) {
    private var pages = 0
    private var surfaces = 0
    private var enabled = 0
    @Volatile var alive = true
    @Volatile var generation = 0
    @Volatile var playing = false
        private set

    fun playback(value: Boolean) {
        if (playing != value) generation++
        playing = value
    }

    @Synchronized fun snapshot() = daily.snapshot()

    @Synchronized fun tick(now: Long) {
        val delta = now - last
        if (delta <= 0) return
        last = now
        if (delta > 65_000_000_000L) {
            generation++
            return
        }
        daily.up = (daily.up + delta).coerceAtMost(DAY_NS)
        if (pages > 0) daily.visible = (daily.visible + delta).coerceAtMost(daily.up)
        if (surfaces > 0) daily.lyrics = (daily.lyrics + delta).coerceAtMost(daily.up)
    }

    @Synchronized fun rotate(next: Daily, midnight: Long): Daily {
        tick(midnight)
        val old = daily
        daily = next
        next.enabled = enabled
        next.hz = old.hz
        next.dpi = old.dpi
        next.gpu = old.gpu
        next.backend = old.backend
        generation++
        return old
    }

    @Synchronized fun visible(page: Boolean, delta: Int, now: Long = System.nanoTime()) {
        tick(now)
        if (page) pages += delta else surfaces += delta
        generation++
    }

    @Synchronized fun options(bits: Int) {
        enabled = bits
        daily.enabled = daily.enabled or bits
    }

    @Synchronized fun use(bits: Int, style: Int = 0) {
        daily.used = daily.used or bits
        daily.styles = daily.styles or style
    }

    @Synchronized fun sample(mode: Mode, delta: Long, budget: Long) = daily.perf[mode.ordinal].add(delta, budget)

    @Synchronized fun fault(code: Fault, fallback: Fallback?) {
        daily.errors.increment(code.ordinal)
        if (fallback != null) daily.fallbacks.increment(fallback.ordinal)
    }

    private fun IntArray.increment(i: Int) { if (this[i] < 10_000) this[i]++ }
}

internal class FrameProbe(private val metrics: Metrics) {
    private var previous = 0L
    private var generation = -1
    private var mode: Mode? = null
    private var budget = 0L

    fun background(group: Mode, cap: Int, now: Long = System.nanoTime()) =
        draw(group, now, metrics.playing, metrics.daily.hz, cap)

    fun lyrics(now: Long, playing: Boolean) = draw(Mode.ly, now, playing, metrics.daily.hz)

    fun draw(group: Mode, now: Long, active: Boolean, hz: Int, cap: Int = 0) {
        if (!metrics.alive || !active) {
            previous = 0L
            return
        }
        val target = if (cap > 0) minOf(hz, cap) else hz
        val period = if (target > 0) 1_000_000_000L / target else 0L
        if (previous != 0L && generation == metrics.generation && group == mode && budget == period)
            metrics.sample(group, now - previous, period)
        generation = metrics.generation
        mode = group
        previous = now
        budget = period
    }
}
