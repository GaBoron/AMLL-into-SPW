package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.timeline.LyricTimeline
import io.github.gaboron.amllspw.ui.GroupLayout
import io.github.gaboron.amllspw.ui.LyricManualScroll
import io.github.gaboron.amllspw.ui.LyricBlurComposite
import io.github.gaboron.amllspw.ui.LyricBlurLevels
import io.github.gaboron.amllspw.ui.LyricBlurMotion
import io.github.gaboron.amllspw.ui.LyricTextureBlend
import io.github.gaboron.amllspw.ui.lyricBlurRadius
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import io.github.gaboron.amllspw.ui.LyricsPresentation
import io.github.gaboron.amllspw.ui.NativeLyricsSurface
import io.github.gaboron.amllspw.ui.RenderOptions
import io.github.gaboron.amllspw.ui.ViewportMotion
import io.github.gaboron.amllspw.ui.layoutLyrics
import io.github.gaboron.amllspw.ui.LyricContentKey
import io.github.gaboron.amllspw.ui.LyricLayoutLayer
import io.github.gaboron.amllspw.ui.lyricRowContent
import kotlin.math.abs

@OptIn(ExperimentalComposeUiApi::class)
internal fun verifyLyricScrolling() {
    val times = listOf(0L, 1500L, 4000L) + List(12) { 5500L + it * 200 }
    val lines = times.mapIndexed { i, start ->
        val end = times.getOrNull(i + 1) ?: 9500L
        val text = if (i == 1) "One two three four five six ".repeat(6) else if (i >= 4) "One two three four five six seven eight nine" else "Line $i"
        LyricLine(start, end, listOf(LyricWord(text, start, end)), group = i)
    }
    val document = LyricDocument(lines, LyricDocument.Origin.TTML)
    verifyEdgeResistance()
    verifyBlurQueue()
    verifyScrollBlur()
    verifyEarlyCollapse()
    verifyPausedLyrics(document)
    verifyAuxiliaryOrder(lines.first())
    val backing = LyricLine(800, 2200, listOf(LyricWord("Echo", 800, 2200)), background = true)
    val timeline = LyricTimeline(document.copy(lines = lines + backing))
    check(timeline.frame(799).active == setOf(0))
    check(timeline.frame(800).active == setOf(0, lines.size))
    check(timeline.frame(1500).let { it.focus == 1 && it.active == setOf(1, lines.size) })
    check(timeline.frame(2200).active == setOf(1))
    check(timeline.frame(1499).focus == 0)

    for (fps in listOf(30, 60, 120)) {
        val viewport = ViewportMotion().apply { height = 360f }
        val ordinary = ViewportMotion().apply { height = 360f }
        val reference = document.copy(lines = lines.mapIndexed { index, line ->
            if (index == 1) line.copy(words = listOf(LyricWord("Short", 1500, 4000))) else line
        })
        val clock = mutableStateOf(0L)
        var previous = 0f
        var initial = 0f
        var samples = 0
        val scene = ImageComposeScene(width = 360, height = 360) {
            val measurer = rememberTextMeasurer()
            val groups = remember { layoutLyrics(document, measurer, 360, 32f, false, false, false) }
            val short = remember { layoutLyrics(reference, measurer, 360, 32f, false, false, false) }
            remember { verifyEdgeReturn(short, fps) }
            val origins = FloatArray(2)
            Canvas(Modifier.fillMaxSize()) {
                val ms = clock.value
                val focus = times.indexOfLast { it <= ms }
                val rows = viewport.update(groups, focus, ms, 1f / fps, ms * 1_000_000, false)
                val baseline = ordinary.update(short, focus, ms, 1f / fps, ms * 1_000_000, false)
                if (ms in 3900L..4600L) {
                    val lead = 2
                    val rest = size.height * .35f - groups[lead].height * .35f
                    fun progress(index: Int, top: Float, following: Float): Pair<Float, Float> {
                        if (ms < 4000L) origins[index] = top
                        val travel = origins[index] - rest
                        return (origins[index] - top) / travel to (following - top - groups[lead].height) / travel
                    }
                    val (position, gap) = progress(0, rows[2].y.value, rows[3].y.value)
                    val (normal, normalGap) = progress(1, baseline[2].y.value, baseline[3].y.value)
                    check(abs(position - normal) < .08f && abs(gap - normalGap) < .06f) {
                        "Different exit curves at $ms ($fps fps): $position/$gap vs $normal/$normalGap"
                    }
                    if (ms == 4100L) check(gap > .06f) { "Following row moved in lockstep" }
                    if (ms == 4500L) check(position > 1f) { "Missing rebound" }
                }
                val y = rows[focus].y.value
                val paragraph = rows[1].y.value
                if (ms == 0L) initial = paragraph
                if (ms < 1500) check(abs(paragraph - initial) < .1f)
                if (ms == 2000L) check(y > -100f) { "Skipped paragraph opening: $y" }
                if (ms == 4000L) check(y < size.height && paragraph + groups[1].rows.single().height <= size.height) { "Next line still offscreen: $y" }
                if (ms >= 5500) check(y in 0f..300f) { "Late entry at $ms: $y" }
                if (ms > 0) check(abs(paragraph - previous) * fps < 1800f) { "Jump at $ms" }
                previous = paragraph
                rows.forEachIndexed { i, row ->
                    val layout = groups[i].rows.single()
                    val top = row.y.value
                    if (top < size.height && top + layout.height > 0) {
                        check(i == rows.lastIndex || rows[i + 1].y.value >= top + layout.height - 10.1f) { "Overlap at $ms on row $i" }
                        drawText(layout.main, topLeft = Offset(0f, top))
                    }
                }
                samples++
            }
        }
        try {
            for (frame in 0..8 * fps) {
                clock.value = frame * 1000L / fps
                scene.render(frame * 1_000_000_000L / fps).close()
            }
            check(samples >= fps * 8)
        } finally {
            scene.close()
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyEarlyCollapse() {
    val lines = listOf(0L to 9000L, 500L to 1000L, 1200L to 1800L, 6000L to 8000L).mapIndexed { i, (start, end) ->
        val text = if (i == 3) "Incoming phrase with enough words to wrap across lines" else "Voice $i"
        LyricLine(start, end, listOf(LyricWord(text, start, end)), group = i)
    }
    val document = LyricDocument(lines, LyricDocument.Origin.TTML)
    val timeline = LyricTimeline(document)
    for ((fps, rate) in listOf(30 to 1, 60 to 2, 120 to 1)) {
        val viewport = ViewportMotion()
        val clock = mutableStateOf(0L)
        var previous = Float.NaN
        var fading = false
        val scene = ImageComposeScene(width = 360, height = 360) {
            val measurer = rememberTextMeasurer()
            val groups = remember { layoutLyrics(document, measurer, 360, 32f, false, false, false) }
            viewport.height = (groups.first().height + groups.last().height + 4f) / .8f
            Canvas(Modifier.fillMaxSize()) {
                val ms = clock.value.coerceAtMost(6200L)
                val frame = timeline.frame(ms)
                val rows = viewport.update(groups, frame.focus, ms, 1f / fps, clock.value * 1_000_000 / rate,
                    seek = false, playing = ms < 6200, playbackRate = rate.toFloat(), frame = frame)
                val y = rows.last().y.value
                if (ms in 4000..6100 && previous.isFinite()) check(abs(y - previous) * fps < 1800f) { "Fold jump at $ms" }
                previous = y
                if (ms <= 2000) check(rows.all { it.overflowOpacity == 1f })
                if (clock.value >= 6200 + 1800 * rate) check(rows.all { it.overflowOpacity > .99f })
                if (ms in 2000..5999 && rows[1].overflowOpacity in 0.05f..0.95f) fading = true
                if (ms in 5960..6100) {
                    check(rows.first().y.value >= 0f && y + groups.last().height <= viewport.height) {
                        "Clipped incoming voice at $ms ($fps fps, ${rate}x): $y + ${groups.last().height} / ${viewport.height}"
                    }
                    check(rows[1].overflowOpacity == 0f && rows[2].overflowOpacity == 0f)
                }
                rows.forEachIndexed { i, row ->
                    if (row.overflowOpacity > 0f) drawText(groups[i].rows.single().main,
                        topLeft = Offset(0f, row.y.value), alpha = row.overflowOpacity)
                }
            }
        }
        try {
            for (tick in 0..(fps * 62 / (10 * rate) + 2 * fps)) {
                clock.value = tick * 1000L * rate / fps
                scene.render(tick * 1_000_000_000L / fps).close()
            }
            check(fading) { "Missing early fade at $fps fps, ${rate}x" }
        } finally {
            scene.close()
        }
    }
}

private fun verifyEdgeResistance() {
    for (direction in listOf(-1f, 1f)) {
        val scroll = LyricManualScroll()
        val edge = direction * 100f
        scroll.bounds(-100f, 100f, 50f)
        scroll.start(edge)
        scroll.move(direction * 20f)
        val first = abs(scroll.target - edge)
        scroll.move(direction * 20f)
        val second = abs(scroll.target - edge) - first
        check(second > 0f && second < first && first < 20f)
        repeat(1000) { scroll.move(direction * 100f) }
        check(abs(scroll.target - edge) <= 50f)
        scroll.move(-direction * 60f)
        check(abs(scroll.target) <= 90.01f)
        scroll.move(direction * 1000f)
        scroll.advance(0L, input = true, scrolling = false)
        scroll.advance(50_000_000L, input = false, scrolling = false)
        check(abs(scroll.target) > 100f)
        scroll.advance(150_000_000L, input = false, scrolling = false)
        check(scroll.target == edge)
        scroll.bounds(-100f, 100f, 0f)
        scroll.move(direction * 10000f)
        scroll.move(-direction)
        check(scroll.target == edge - direction)
    }
}

private fun verifyEdgeReturn(groups: List<GroupLayout>, fps: Int) {
    for (top in listOf(true, false)) {
        val viewport = ViewportMotion().apply { height = 360f }
        var frame = 0L
        fun sample(held: Boolean): Float {
            val rows = viewport.update(groups, 0, 0L, 1f / fps, frame++ * 1_000_000_000L / fps,
                seek = false, scrolling = held)
            return if (top) rows.first().y.value - 360f * .65f else -rows.last().y.value
        }
        sample(false)
        viewport.scroll(if (top) 100000f else -100000f)
        repeat(4 * fps) { sample(true) }
        var previous = sample(true)
        check(previous in 40f..44f)
        repeat(fps) {
            val distance = sample(false)
            check(distance in -.1f..(previous + .1f)) { "Edge rebound jumped at $fps fps: $previous -> $distance" }
            previous = distance
        }
        check(abs(previous) < .1f)
        viewport.scroll(if (top) -20f else 20f)
        check(sample(false) < 0f)
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyAuxiliaryOrder(line: LyricLine) {
    val text = line.copy(translation = "译文", romanization = "reading")
    val scene = ImageComposeScene(width = 360, height = 360) {
        val measurer = rememberTextMeasurer()
        fun layout(first: Boolean, roman: Boolean = true, above: Boolean = false) = layoutLyrics(
            LyricDocument(listOf(text.copy(romanizationAbove = above)), LyricDocument.Origin.TTML),
            measurer, 360, 32f, true, roman, true, romanizationFirst = first)
        val switched = layout(true)
        fun order(content: io.github.gaboron.amllspw.ui.LyricRowContent) =
            content.auxiliary.map { it.layout.layoutInput.text.text }
        check(order(layout(false).single().rows.single().content) == listOf("译文", "reading"))
        check(order(switched.single().rows.single().content) == listOf("reading", "译文"))
        val upper = layout(true, above = true).single().rows.single()
        check(upper.upperRomanization?.layoutInput?.text?.text == "reading" && order(upper.content) == listOf("译文"))
        val layers = listOf(
            LyricLayoutLayer(LyricContentKey(true, false), .7f, layout(true, roman = false)),
            LyricLayoutLayer(LyricContentKey(true, true), .3f, switched),
        )
        check(order(lyricRowContent(layers, 0, 0)) == listOf("reading", "译文"))
    }
    try { scene.render(0L).close() } finally { scene.close() }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyPausedLyrics(document: LyricDocument) {
    var playing = false
    var position = 500L
    var reads = 0
    val song = LyricsPresentation(trackKey = "paused", document = document)
    val scene = ImageComposeScene(width = 360, height = 360) {
        NativeLyricsSurface(song, RenderOptions(reducedMotion = true), Modifier.fillMaxSize(),
            { reads++; position }, {}, true, onPlaying = { playing })
    }
    try {
        var time = 0L
        fun render() = scene.render(time.also { time += 16_666_667L })
        fun ink() = render().use { image ->
            org.jetbrains.skia.Bitmap.makeFromImage(image).use { bitmap ->
                (0 until 360 step 4).sumOf { y -> (0 until 360 step 4).count { x ->
                    bitmap.getColor(x, y) ushr 24 > 30
                } }
            }
        }
        fun await(condition: () -> Boolean) {
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!condition()) {
                check(System.nanoTime() < deadline) { "Paused lyrics failed to wake" }
                Thread.sleep(5)
            }
        }
        await { ink() > 0 }
        repeat(60) { render().close() }
        val before = ink()
        reads = 0
        repeat(20) { render().close() }
        check(reads < 10) { "Paused lyrics still request every display frame" }
        position = 2000L
        await { ink() != before }
        repeat(60) { render().close() }
        playing = true
        await {
            reads = 0
            repeat(10) { render().close() }
            reads >= 8
        }
    } finally {
        scene.close()
    }
}

private fun verifyBlurQueue() {
    val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    val start = java.util.concurrent.CountDownLatch(1)
    val order = mutableListOf<Any>()
    worker.execute { start.await() }
    val cache = LyricBlurComposite(worker, { true }) { request ->
        order.add(request.owner)
        org.jetbrains.skia.Image.makeRaster(org.jetbrains.skia.ImageInfo.makeA8(1, 1), byteArrayOf(-1), 1)
    }
    try {
        fun request(id: Int) = LyricBlurComposite.Request(id, 1, 1, 0f, -1, 0, 0)
        repeat(100) { cache.getOrPrepare(request(it), prefetch = true) }
        cache.getOrPrepare(request(1))
        cache.getOrPrepare(request(100))
        cache.getOrPrepare(request(100))
        start.countDown()
        worker.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS)
        check(order.take(2) == listOf(1, 100) && order.size == 4) { "Visible masks waited for prefetch: $order" }
    } finally {
        start.countDown()
        cache.close()
        worker.shutdownNow()
    }
}

private fun verifyScrollBlur() {
    for (scale in listOf(1f, .45f, .28f)) {
        for (step in listOf(null, .8f, 1.25f)) {
            val levels = LyricBlurLevels(step, scale)
            val motion = LyricBlurMotion()
            for (depth in 16 downTo 0) {
                val target = if (step == null) lyricBlurRadius(depth) else depth * step
                repeat(36) { motion.updateRadius(target, 1f / 120f) }
                val radius = motion.radius * scale
                val blend = levels.blend(radius)
                check(blend.lower == blend.upper && levels.radius(blend.lower) == radius) {
                    "Settled blur still needs two textures at depth $depth, scale $scale and step $step"
                }
            }
        }
    }

    // Composite over an opaque background. PLUS must never brighten that background,
    // and the two differently sampled textures must retain their combined opacity.
    fun solid(size: Int, color: Int) = Surface.makeRasterN32Premul(size, size).use {
        it.canvas.clear(color)
        it.makeImageSnapshot()
    }
    solid(8, 0x80ff0000.toInt()).use { low ->
        solid(4, 0x8000ff00.toInt()).use { high ->
            LyricTextureBlend().use { blend ->
                Surface.makeRasterN32Premul(8, 8).use { frame ->
                    for (i in 0..16) {
                        frame.canvas.clear(0xff0000ff.toInt())
                        blend.draw(frame.canvas, low, high, Rect.makeWH(8f, 8f), i / 16f, .75f)
                        frame.makeImageSnapshot().use { image ->
                            Bitmap.makeFromImage(image).use { pixels ->
                                val color = pixels.getColor(4, 4)
                                check(abs((color shr 16 and 255) - (96 - i * 6)) <= 2)
                                check(abs((color shr 8 and 255) - i * 6) <= 2)
                                check(abs((color and 255) - 159) <= 2)
                            }
                        }
                    }
                }
            }
        }
    }
}
