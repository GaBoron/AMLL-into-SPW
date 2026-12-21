package io.github.gaboron.amllspw.verify

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.MutableWindowInsets
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.gaboron.amllspw.cover.inkContrast
import io.github.gaboron.amllspw.cover.inkLuminance
import io.github.gaboron.amllspw.host.NativeEndSeek
import io.github.gaboron.amllspw.host.NativeFullscreenIcon
import io.github.gaboron.amllspw.host.opaqueWindowArea
import io.github.gaboron.amllspw.host.startPlayerPreferenceScope
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricWord
import io.github.gaboron.amllspw.timeline.PlaybackClock
import io.github.gaboron.amllspw.ui.AmllPlayerStyle
import io.github.gaboron.amllspw.ui.LineLayout
import io.github.gaboron.amllspw.ui.LyricLinePainter
import io.github.gaboron.amllspw.ui.LyricsPresentation
import io.github.gaboron.amllspw.ui.OriginalSettings
import io.github.gaboron.amllspw.ui.PlayerControls
import io.github.gaboron.amllspw.ui.PlayerPage
import io.github.gaboron.amllspw.ui.PlayerPointerIdle
import io.github.gaboron.amllspw.ui.PlayerMediaButtonContent
import io.github.gaboron.amllspw.ui.PlayerValueHandoff
import io.github.gaboron.amllspw.ui.RenderOptions
import io.github.gaboron.amllspw.ui.VisiblePlayerEffect
import io.github.gaboron.amllspw.ui.WindowFrameInsets
import io.github.gaboron.amllspw.ui.WindowPlayerMountDecision
import io.github.gaboron.amllspw.ui.WindowPlayerMountStatus
import io.github.gaboron.amllspw.ui.WindowPlayerPage
import io.github.gaboron.amllspw.ui.layoutLyrics
import io.github.gaboron.amllspw.ui.playerWholeTime
import io.github.gaboron.amllspw.ui.rememberDisplayedTrackProgress
import io.github.gaboron.amllspw.ui.trackPlayerPointer
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.Bitmap
import java.awt.Rectangle
import java.awt.event.MouseEvent
import java.awt.geom.Area
import java.awt.image.BufferedImage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun verifyPlayerFeedback() {
    verifyWordContrast(0xffc8d4ca.toInt(), 0xff22090f.toInt())
    verifyWordContrast(0xff38302d.toInt(), 0xfff8d8b0.toInt())
    verifyMediaButtonPull(reducedMotion = false)
    verifyMediaButtonPull(reducedMotion = true)
    verifySkipRoll(-1)
    verifySkipRoll(1)
    verifyProgressHandoff()
    verifySeekAndVolumeHandoff()
    verifySeekSecondaryCancellation()
    verifyLiveVolumeDrag()
    verifyRapidPlayerSkips()
    verifyPortraitPlayer()
    verifyPlayerCaptionPolarity()
    verifyNativeFullscreenTint()
    verifyWindowPlayerPage()
    verifyMaximizedWindowPlayerPage()
    verifyCenteredPanelDoesNotMount()
    verifyPlayerPreferenceScope()
    verifyPlayerOcclusionCoverage()
    verifyPlayerClockTicks()
    verifyPointerHideAndRestore()
    println("Player feedback: lyric contrast, fullscreen tint, caption polarity, button motion, window animation, rapid skips, clock and pointer passed")
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyNativeFullscreenTint() {
    val hostTint = Color(0x80315a9c)
    val painter = ColorPainter(Color.White)
    val pageDark = mutableStateOf<Boolean?>(null)
    val scene = ImageComposeScene(width = 32, height = 32) {
        NativeFullscreenIcon(painter, "Fullscreen", Modifier.fillMaxSize(), hostTint, pageDark.value)
    }
    try {
        var time = 0L
        fun pixel() = scene.render(time.also { time += 16_666_667L }).use { image ->
            Bitmap.makeFromImage(image).use { it.getColor(16, 16) }
        }
        fun expect(dark: Boolean?, expected: Int) {
            pageDark.value = dark
            val actual = pixel()
            check(listOf(0, 8, 16, 24).all { shift -> abs((actual ushr shift and 255) - (expected ushr shift and 255)) <= 2 }) {
                "The fullscreen icon had tint ${actual.toUInt().toString(16)} for page polarity $dark"
            }
        }
        expect(null, 0x80315a9c.toInt())
        expect(true, 0x80ffffff.toInt())
        expect(false, 0x80000000.toInt())
        expect(true, 0x80ffffff.toInt())
        expect(null, 0x80315a9c.toInt())
    } finally { scene.close() }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyPlayerCaptionPolarity() {
    fun track(key: String, color: Int): LyricsPresentation {
        val cover = BufferedImage(96, 96, BufferedImage.TYPE_INT_RGB).apply {
            setRGB(0, 0, width, height, IntArray(width * height) { color }, 0, width)
        }.toComposeImageBitmap()
        return LyricsPresentation(trackKey = key, title = key, artist = "Artist", artwork = cover)
    }
    val bright = track("Bright cover", 0xfff4efdd.toInt())
    val dark = track("Dark cover", 0xff170d25.toInt())
    val current = mutableStateOf(bright)
    val immersive = mutableStateOf(false)
    var darkBackground: Boolean? = null
    val scene = ImageComposeScene(width = 640, height = 360) {
        PlayerPage(current.value, RenderOptions(immersiveCover = immersive.value, reducedMotion = true), Modifier,
            onPlayback = { PlaybackClock.Sample(0, false, 0, 1f) }, onSeek = {}, onTransport = {},
            onBackgroundDarkChanged = { darkBackground = it }, lyrics = {})
    }
    try {
        var time = 0L
        fun frame() = scene.render(time.also { time += 16_666_667L }).close()
        fun expect(expected: Boolean) {
            frame()
            val deadline = System.nanoTime() + 5_000_000_000L
            while (darkBackground != expected && System.nanoTime() < deadline) {
                Thread.sleep(12)
                frame()
            }
            check(darkBackground == expected) { "The player reported the wrong polarity for ${current.value.title}" }
        }
        expect(true)
        immersive.value = true
        expect(false)
        current.value = dark
        expect(true)
        current.value = bright
        expect(false)
        immersive.value = false
        expect(true)
    } finally { scene.close() }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyWindowPlayerPage() {
    val expanded = mutableStateOf(false)
    val cover = mutableStateOf(Color.Red)
    val enabled = mutableStateOf(true)
    val visible = mutableStateOf(true)
    val mounted = mutableStateOf(false)
    val windowSize = mutableStateOf(IntSize(170, 100))
    val hostStillAnimating = mutableStateOf(false)
    var viewport = IntSize.Zero
    var interactive = false
    var pageFrames = 0
    var pageDisposals = 0
    val scene = ImageComposeScene(width = 160, height = 100) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Box(Modifier.size(48.dp, 8.dp).background(Color.Blue))
            if (!mounted.value && (expanded.value || hostStillAnimating.value)) {
                Box(Modifier.fillMaxSize().background(Color.Magenta))
            }
            if (enabled.value) WindowPlayerPage(expanded.value, reducedMotion = false, windowSize.value, mounted.value,
                onMount = { mounted.value = true }, onUnmount = { mounted.value = false }, windowVisible = visible.value) { open ->
                SideEffect { interactive = open }
                VisiblePlayerEffect(Unit) { while (true) withFrameNanos { pageFrames++ } }
                DisposableEffect(Unit) { onDispose { pageDisposals++ } }
                Box(Modifier.fillMaxSize().background(cover.value).onSizeChanged { viewport = it })
            }
            Box(Modifier.fillMaxWidth().height(4.dp).background(Color.Green))
        }
    }
    try {
        var time = 0L
        fun frame() = scene.render(time.also { time += 16_666_667L }).use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                check(pixels.getColor(150, 1) == 0xff00ff00.toInt()) { "The host title bar must stay above the page" }
                pixels.getColor(156, 96)
            }
        }
        check(frame() == 0xff000000.toInt())
        expanded.value = true
        check(frame() == 0xffff00ff.toInt() && !mounted.value) { "An incomplete viewport must keep the host fallback" }
        expanded.value = false
        windowSize.value = IntSize(160, 100)
        repeat(3) { check(frame() == 0xff000000.toInt()) }
        check(mounted.value) { "The independent surface must take ownership before the first opening frame" }
        expanded.value = true
        hostStillAnimating.value = true
        frame()
        check(viewport == IntSize(160, 100) && !interactive)
        repeat(24) { check(frame() and 0xff == 0) { "The host page must never show through the opening animation" } }
        check(frame() == 0xffff0000.toInt() && interactive)
        check(pageFrames > 0)
        visible.value = false
        check(frame() == 0xffff0000.toInt() && mounted.value && pageDisposals == 0) {
            "Occlusion must retain the player while the host draws only a spacer"
        }
        val suspendedAt = pageFrames
        cover.value = Color.Yellow
        repeat(3) { check(frame() == 0xffffff00.toInt()) }
        check(pageFrames == suspendedAt) { "Hidden player effects must stop requesting frames" }
        visible.value = true
        check(frame() == 0xffffff00.toInt() && interactive) {
            "Uncovering an expanded page must draw its current track without replaying the opening animation"
        }
        frame()
        check(pageFrames > suspendedAt)
        expanded.value = false
        frame()
        check(!interactive)
        repeat(18) { check(frame() and 0xff == 0) { "The host page must never show through the closing animation" } }
        check(frame() == 0xff000000.toInt() && mounted.value)
        enabled.value = false
        frame()
        check(frame() == 0xffff00ff.toInt() && !mounted.value) { "Unmounting must restore the host fallback" }

        expanded.value = true
        visible.value = false
        windowSize.value = IntSize.Zero
        enabled.value = true
        repeat(2) { check(frame() == 0xffff00ff.toInt() && !mounted.value) }
        val beforeRestore = pageFrames
        windowSize.value = IntSize(160, 100)
        repeat(5) {
            val pixel = frame()
            check(pixel == 0xffff00ff.toInt() || pixel == 0xffffff00.toInt()) {
                "Startup restoration must never expose an empty scaffold"
            }
        }
        val restored = frame()
        check(mounted.value && interactive && restored == 0xffffff00.toInt()) {
            "Restored mount=${mounted.value}, interactive=$interactive, pixel=${restored.toUInt().toString(16)}"
        }
        check(pageFrames == beforeRestore)
        visible.value = true
        repeat(3) { check(frame() == 0xffffff00.toInt() && interactive) }
        check(pageFrames > beforeRestore) { "An initially hidden restored player must resume its frame clock" }
    } finally { scene.close() }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
private fun verifyMaximizedWindowPlayerPage() {
    // Reproduce WindowsSaltWindowFrame on a 175% display (frame+padding = 12px, top = 10px).
    val maximizedInsets = WindowInsets(left = 12, top = 10, right = 12, bottom = 12)
    val floatingInsets = WindowInsets(0, 0, 0, 0)
    val frameInsets = MutableWindowInsets(maximizedInsets)
    val expanded = mutableStateOf(false)
    val mounted = mutableStateOf(false)
    val decisions = mutableListOf<WindowPlayerMountDecision>()
    val scene = ImageComposeScene(width = 320, height = 180, density = Density(1.75f)) {
        Box(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(frameInsets)) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                if (!mounted.value && expanded.value) {
                    Box(Modifier.fillMaxSize().background(Color.Magenta))
                }
                WindowPlayerPage(
                    expanded = expanded.value,
                    reducedMotion = false,
                    windowSize = IntSize(320, 180),
                    mounted = mounted.value,
                    onMount = { mounted.value = true },
                    onUnmount = { mounted.value = false },
                    onMountDecision = { decisions += it },
                ) {
                    Box(Modifier.fillMaxSize().background(Color.Red))
                }
                Box(Modifier.fillMaxWidth().height(8.dp).background(Color.Green))
            }
        }
    }
    try {
        var time = 0L
        fun render(checkFrame: (Bitmap) -> Unit) = scene.render(time.also { time += 16_666_667L }).use { image ->
            Bitmap.makeFromImage(image).use(checkFrame)
        }
        // Cold start directly in 175% maximized state; mount before the first player open.
        repeat(3) {
            render { pixels ->
                check(pixels.getColor(160, 14) == 0xff00ff00.toInt()) { "Title bar must stay visible while collapsed" }
                check(pixels.getColor(160, 100) == 0xff000000.toInt())
            }
        }
        check(mounted.value) { "A 175% maximized host window with WindowsSaltWindowFrame insets must mount" }
        check(decisions.size == 1 && decisions.single().status == WindowPlayerMountStatus.MOUNTED &&
            decisions.single().actual == IntRect(12, 10, 308, 168) &&
            decisions.single().expected == IntRect(12, 10, 308, 168) &&
            !decisions.single().usedFallbackInsets) {
            "Unexpected cold-start maximized mount decision: $decisions"
        }

        // First open in maximized mode: no stock magenta flash, no blank collapse, title bar stays on top.
        expanded.value = true
        repeat(24) {
            render { pixels ->
                check(pixels.getColor(160, 14) == 0xff00ff00.toInt()) { "Title bar disappeared during maximized open" }
                val center = pixels.getColor(160, 100)
                check(center and 0xff == 0) { "Stock host page flashed through during maximized open: ${center.toUInt().toString(16)}" }
            }
        }
        render { pixels ->
            check(pixels.getColor(160, 14) == 0xff00ff00.toInt()) { "Title bar missing over maximized rebuilt page" }
            for ((x, y) in listOf(14 to 100, 160 to 100, 305 to 100, 160 to 165)) {
                check(pixels.getColor(x, y) == 0xffff0000.toInt()) {
                    "Maximized rebuilt page did not cover ($x,$y): ${pixels.getColor(x, y).toUInt().toString(16)}"
                }
            }
        }

        // Transition maximized -> floating -> maximized without losing mount, flashing stock, or spamming mount logs.
        frameInsets.insets = floatingInsets
        repeat(3) {
            render { pixels ->
                check(pixels.getColor(160, 4) == 0xff00ff00.toInt()) { "Floating title bar missing" }
                for ((x, y) in listOf(2 to 100, 160 to 100, 317 to 100, 160 to 177)) {
                    check(pixels.getColor(x, y) == 0xffff0000.toInt()) {
                        "Floating rebuilt page did not fill ($x,$y): ${pixels.getColor(x, y).toUInt().toString(16)}"
                    }
                }
            }
        }
        frameInsets.insets = maximizedInsets
        repeat(3) {
            render { pixels ->
                check(pixels.getColor(160, 14) == 0xff00ff00.toInt()) { "Maximized title bar missing after restore" }
                for ((x, y) in listOf(14 to 100, 160 to 100, 305 to 100, 160 to 165)) {
                    check(pixels.getColor(x, y) == 0xffff0000.toInt()) {
                        "Re-maximized rebuilt page did not fill ($x,$y): ${pixels.getColor(x, y).toUInt().toString(16)}"
                    }
                }
            }
        }
        check(mounted.value && decisions.size == 1) {
            "Window placement changes must keep mount and avoid extra mount logs: mounted=${mounted.value}, decisions=$decisions"
        }
    } finally { scene.close() }

    // Also verify floating cold start -> maximize before first open -> open.
    val floatFirstInsets = MutableWindowInsets(floatingInsets)
    val floatFirstExpanded = mutableStateOf(false)
    val floatFirstMounted = mutableStateOf(false)
    val floatFirstScene = ImageComposeScene(width = 320, height = 180, density = Density(1.75f)) {
        Box(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(floatFirstInsets)) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                if (!floatFirstMounted.value && floatFirstExpanded.value) {
                    Box(Modifier.fillMaxSize().background(Color.Magenta))
                }
                WindowPlayerPage(
                    expanded = floatFirstExpanded.value,
                    reducedMotion = true,
                    windowSize = IntSize(320, 180),
                    mounted = floatFirstMounted.value,
                    onMount = { floatFirstMounted.value = true },
                    onUnmount = { floatFirstMounted.value = false },
                ) {
                    Box(Modifier.fillMaxSize().background(Color.Red))
                }
                Box(Modifier.fillMaxWidth().height(8.dp).background(Color.Green))
            }
        }
    }
    try {
        var time = 0L
        fun render(checkFrame: (Bitmap) -> Unit) = floatFirstScene.render(time.also { time += 16_666_667L }).use { image ->
            Bitmap.makeFromImage(image).use(checkFrame)
        }
        repeat(2) { render {} }
        check(floatFirstMounted.value)
        floatFirstInsets.insets = maximizedInsets
        floatFirstExpanded.value = true
        repeat(2) {
            render { pixels ->
                check(pixels.getColor(160, 14) == 0xff00ff00.toInt())
                check(pixels.getColor(160, 100) == 0xffff0000.toInt())
            }
        }
    } finally { floatFirstScene.close() }

    // Verify Win32 maximized fallback path when ancestor WindowInsets are unavailable.
    val fallbackMounted = mutableStateOf(false)
    val fallbackDecisions = mutableListOf<WindowPlayerMountDecision>()
    val fallbackScene = ImageComposeScene(width = 320, height = 180, density = Density(1f)) {
        Box(Modifier.fillMaxSize().background(Color.Black).padding(start = 12.dp, top = 10.dp, end = 12.dp, bottom = 12.dp)) {
            WindowPlayerPage(
                expanded = true,
                reducedMotion = true,
                windowSize = IntSize(320, 180),
                mounted = fallbackMounted.value,
                onMount = { fallbackMounted.value = true },
                onUnmount = { fallbackMounted.value = false },
                fallbackFrameInsets = { WindowFrameInsets(12, 12, 12, 12) },
                onMountDecision = { fallbackDecisions += it },
            ) {
                Box(Modifier.fillMaxSize().background(Color.Red))
            }
            Box(Modifier.fillMaxWidth().height(8.dp).background(Color.Green))
        }
    }
    try {
        var time = 0L
        repeat(3) {
            fallbackScene.render(time.also { time += 16_666_667L }).use { image ->
                if (it == 2) Bitmap.makeFromImage(image).use { pixels ->
                    check(pixels.getColor(160, 14) == 0xff00ff00.toInt())
                    check(pixels.getColor(160, 100) == 0xffff0000.toInt())
                }
            }
        }
        check(fallbackMounted.value && fallbackDecisions.size == 1 && fallbackDecisions.single().usedFallbackInsets) {
            "Expected confirmed Windows maximized fallback mount, got mounted=${fallbackMounted.value}, decisions=$fallbackDecisions"
        }
    } finally { fallbackScene.close() }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
private fun verifyCenteredPanelDoesNotMount() {
    // A centered panel with 12dp margin on all 4 sides must NEVER mount, neither floating nor maximized,
    // and must keep the stock host page visible instead of replacing it with an empty spacer.
    val floatingMounted = mutableStateOf(false)
    val floatingWindowSize = mutableStateOf(IntSize(320, 180))
    val floatingDecisions = mutableListOf<WindowPlayerMountDecision>()
    val floatingScene = ImageComposeScene(width = 320, height = 180, density = Density(1.75f)) {
        Box(Modifier.fillMaxSize().background(Color.Black).padding(12.dp)) {
            if (!floatingMounted.value) {
                Box(Modifier.fillMaxSize().background(Color.Magenta))
            }
            WindowPlayerPage(
                expanded = true,
                reducedMotion = true,
                windowSize = floatingWindowSize.value,
                mounted = floatingMounted.value,
                onMount = { floatingMounted.value = true },
                onUnmount = { floatingMounted.value = false },
                onMountDecision = { floatingDecisions += it },
            ) {
                Box(Modifier.fillMaxSize().background(Color.Red))
            }
        }
    }
    try {
        var time = 0L
        for (size in listOf(IntSize(320, 180), IntSize(320, 180), IntSize(328, 184), IntSize(336, 190))) {
            floatingWindowSize.value = size
            floatingScene.render(time.also { time += 16_666_667L }).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    check(pixels.getColor(160, 90) == 0xffff00ff.toInt()) {
                        "Centered 12dp panel must keep stock host page instead of mounting"
                    }
                }
            }
        }
        check(!floatingMounted.value)
        check(floatingDecisions.size == 1 && floatingDecisions.single().status == WindowPlayerMountStatus.BLOCKED &&
            floatingDecisions.single().actual == IntRect(21, 21, 299, 159) &&
            floatingDecisions.single().expected == IntRect(0, 0, 320, 180)) {
            "Blocked mount log must fire once without resize spam: $floatingDecisions"
        }
    } finally { floatingScene.close() }

    // Same 12dp centered panel inside a 175% maximized WindowsSaltWindowFrame: still rejected.
    val maxInsets = MutableWindowInsets(WindowInsets(12, 10, 12, 12))
    val maxMounted = mutableStateOf(false)
    val maxDecisions = mutableListOf<WindowPlayerMountDecision>()
    val maxScene = ImageComposeScene(width = 320, height = 180, density = Density(1.75f)) {
        Box(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(maxInsets).padding(12.dp)) {
            if (!maxMounted.value) {
                Box(Modifier.fillMaxSize().background(Color.Magenta))
            }
            WindowPlayerPage(
                expanded = true,
                reducedMotion = true,
                windowSize = IntSize(320, 180),
                mounted = maxMounted.value,
                onMount = { maxMounted.value = true },
                onUnmount = { maxMounted.value = false },
                fallbackFrameInsets = { WindowFrameInsets(12, 12, 12, 12) },
                onMountDecision = { maxDecisions += it },
            ) {
                Box(Modifier.fillMaxSize().background(Color.Red))
            }
        }
    }
    try {
        var time = 0L
        repeat(3) {
            maxScene.render(time.also { time += 16_666_667L }).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    check(pixels.getColor(160, 90) == 0xffff00ff.toInt())
                }
            }
        }
        check(!maxMounted.value && maxDecisions.size == 1 &&
            maxDecisions.single().status == WindowPlayerMountStatus.BLOCKED &&
            maxDecisions.single().actual == IntRect(33, 31, 287, 147) &&
            maxDecisions.single().expected == IntRect(12, 10, 308, 168)) {
            "Centered 12dp panel inside maximized frame must stay blocked: $maxDecisions"
        }
    } finally { maxScene.close() }

    // Even when Win32 maximized fallback insets are available without ancestor WindowInsets,
    // a 12dp centered panel (21px at 175%) does not match the actual 12px border and must stay blocked.
    val fallbackRejectedMounted = mutableStateOf(false)
    val fallbackRejectedDecisions = mutableListOf<WindowPlayerMountDecision>()
    val fallbackRejectedScene = ImageComposeScene(width = 320, height = 180, density = Density(1.75f)) {
        Box(Modifier.fillMaxSize().background(Color.Black).padding(12.dp)) {
            if (!fallbackRejectedMounted.value) {
                Box(Modifier.fillMaxSize().background(Color.Magenta))
            }
            WindowPlayerPage(
                expanded = true,
                reducedMotion = true,
                windowSize = IntSize(320, 180),
                mounted = fallbackRejectedMounted.value,
                onMount = { fallbackRejectedMounted.value = true },
                onUnmount = { fallbackRejectedMounted.value = false },
                fallbackFrameInsets = { WindowFrameInsets(12, 12, 12, 12) },
                onMountDecision = { fallbackRejectedDecisions += it },
            ) {
                Box(Modifier.fillMaxSize().background(Color.Red))
            }
        }
    }
    try {
        var time = 0L
        repeat(3) {
            fallbackRejectedScene.render(time.also { time += 16_666_667L }).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    check(pixels.getColor(160, 90) == 0xffff00ff.toInt())
                }
            }
        }
        check(!fallbackRejectedMounted.value && fallbackRejectedDecisions.size == 1 &&
            fallbackRejectedDecisions.single().status == WindowPlayerMountStatus.BLOCKED &&
            fallbackRejectedDecisions.single().actual == IntRect(21, 21, 299, 159) &&
            fallbackRejectedDecisions.single().expected == IntRect(12, 12, 308, 168)) {
            "Centered 12dp panel must not pass Win32 maximized fallback: $fallbackRejectedDecisions"
        }
    } finally { fallbackRejectedScene.close() }
}

private fun verifyPlayerPreferenceScope() {
    val options = MutableStateFlow(RenderOptions(rebuildPlayerPage = true))
    val original = MutableStateFlow<OriginalSettings?>(null)
    val rebuild = AtomicBoolean(false)
    val warmupError = AtomicReference<Throwable?>(null)
    val warmupFailed = CountDownLatch(1)
    val scope = startPlayerPreferenceScope(
        options = options,
        originalSettings = original,
        onRebuildPage = { rebuild.set(it) },
        warmup = { throw IllegalStateException("simulated warmup failure") },
        onWarmupFailure = {
            warmupError.set(it)
            warmupFailed.countDown()
        },
    )
    try {
        check(rebuild.get()) { "rebuildPage must initialize synchronously before async collection runs" }
        check(warmupFailed.await(2, TimeUnit.SECONDS)) { "Warmup failure was not reported" }
        check(warmupError.get() is IllegalStateException)

        // Preference collection must survive an isolated warmup failure.
        options.value = RenderOptions(rebuildPlayerPage = false)
        val offDeadline = System.nanoTime() + 2_000_000_000L
        while (rebuild.get() && System.nanoTime() < offDeadline) Thread.sleep(5)
        check(!rebuild.get()) { "Preference collection stopped after warmup failure" }

        original.value = OriginalSettings()
        val onDeadline = System.nanoTime() + 2_000_000_000L
        while (!rebuild.get() && System.nanoTime() < onDeadline) Thread.sleep(5)
        check(rebuild.get()) { "Session override did not re-enable rebuildPage after warmup failure" }
    } finally {
        scope.cancel()
    }

    // Cancellation must exit warmup cleanly without reporting a failure.
    val started = CountDownLatch(1)
    val cancelledCleanly = CountDownLatch(1)
    val unexpectedFailure = AtomicReference<Throwable?>(null)
    val cancelScope = startPlayerPreferenceScope(
        options = options,
        originalSettings = original,
        onRebuildPage = {},
        warmup = {
            started.countDown()
            try {
                delay(60_000)
            } finally {
                cancelledCleanly.countDown()
            }
        },
        onWarmupFailure = { unexpectedFailure.set(it) },
    )
    check(started.await(2, TimeUnit.SECONDS))
    cancelScope.cancel()
    check(cancelledCleanly.await(2, TimeUnit.SECONDS)) { "Warmup did not exit on scope cancellation" }
    check(unexpectedFailure.get() == null) { "Cancellation must not be reported as a warmup failure" }
}

private fun verifyPlayerOcclusionCoverage() {
    val window = Rectangle(-160, 20, 160, 120)
    val exposed = Area(window)
    exposed.subtract(opaqueWindowArea(Rectangle(-160, 20, 80, 120), corner = 0))
    check(!exposed.isEmpty) { "Partial coverage must leave the player visible" }
    exposed.subtract(opaqueWindowArea(Rectangle(-80, 20, 80, 120), corner = 0))
    check(exposed.isEmpty) { "Adjacent opaque windows can cover the player together" }

    val corners = Area(window)
    corners.subtract(opaqueWindowArea(window, corner = 12))
    check(!corners.isEmpty) { "The corners of a floating window may leave the player visible" }
    corners.subtract(opaqueWindowArea(Rectangle(-180, 0, 200, 160), corner = 12))
    check(corners.isEmpty) { "A larger floating window can fully cover the player" }
}

private fun verifyPlayerClockTicks() {
    val duration = 256_540L
    val before = playerWholeTime(33_999L, duration)
    check(before.elapsed == 33L && before.remaining == 223L)
    check(playerWholeTime(33_001L, duration) == before)
    val after = playerWholeTime(34_000L, duration)
    check(after.elapsed == before.elapsed + 1 && after.remaining == before.remaining - 1)
    check(playerWholeTime(duration, duration).remaining == 0L)
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyPointerHideAndRestore() {
    val idle = PlayerPointerIdle(nowNanos = 0)
    val mouseSource = java.awt.Canvas()
    val lyric = Offset(140f, 80f)
    val scene = ImageComposeScene(width = 160, height = 100) {
        Box(Modifier.fillMaxSize().trackPlayerPointer(idle)) {
            Box(Modifier.fillMaxSize().pointerHoverIcon(PointerIcon.Hand))
        }
    }
    try {
        scene.render(0).close()
        fun move(position: Offset, screenX: Int?) {
            val native = screenX?.let {
                MouseEvent(mouseSource, MouseEvent.MOUSE_MOVED, 0L, 0, position.x.toInt(), position.y.toInt(),
                    it, 141, 0, false, MouseEvent.NOBUTTON)
            }
            scene.sendPointerEvent(PointerEventType.Move, position, nativeEvent = native)
        }
        move(lyric, 512)
        val since = checkNotNull(idle.idleSince)
        check(since != 0L)
        move(lyric + Offset(1f, 0f), null)
        idle.expire(since)
        check(idle.hidden) { "Layout-driven movement over lyrics must not keep the cursor visible" }
        scene.sendPointerEvent(PointerEventType.Exit, lyric)
        scene.sendPointerEvent(PointerEventType.Enter, lyric)
        check(idle.hidden) { "Changing the lyric hit target woke a stationary desktop pointer" }
        move(lyric, 512)
        check(idle.hidden) { "A stationary pointer event must not reveal the cursor" }
        move(lyric + Offset(3f, 0f), 515)
        idle.expire(since)
        check(!idle.hidden && idle.idleSince != since) { "The first motion should reveal and restart the pointer timer" }
    } finally { scene.close() }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyPortraitPlayer() {
    val width = mutableStateOf(640)
    val reduced = mutableStateOf(false)
    val commands = mutableListOf<String>()
    val track = LyricsPresentation(trackKey = "portrait", title = "Title", artist = "Artist", durationMs = 60_000L)
    val scene = ImageComposeScene(width = 640, height = 620) {
        Box(Modifier.size(width.value.dp, 620.dp)) {
            PlayerPage(track, RenderOptions(reducedMotion = reduced.value), Modifier,
                onPlayback = { PlaybackClock.Sample(0L, false, 0L, 1f) }, onSeek = {},
                onTransport = { commands += it }, readVolume = { .65f },
                cornerControls = { side ->
                    Box(Modifier.size(side.dp).semantics { contentDescription = "extension" })
                }, lyrics = {})
        }
    }
    try {
        var time = 0L
        fun render(ms: Long = 16L) {
            time += ms * 1_000_000L
            scene.render(time).close()
        }
        fun bounds(label: String) = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
            .single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(label) }.boundsInRoot
        fun tap(label: String) {
            val point = bounds(label).center
            scene.sendPointerEvent(PointerEventType.Press, point, type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Release, point, type = PointerType.Touch)
            render()
        }
        render()
        val large = bounds("隐藏歌词").width
        width.value = 610
        repeat(3) { render() }
        render(140)
        val moving = bounds("隐藏歌词").width
        render(500)
        val compact = bounds("隐藏歌词").width
        check(large > moving && moving > compact) { "The cover jumped at the portrait breakpoint" }
        check(abs(compact - AmllPlayerStyle(610f, 620f).smallCover) <= 1f) {
            "A paused header sleeve still leaves room for the record"
        }
        width.value = 360
        render()
        check(abs(bounds("更多").center.x - bounds("extension").center.x) <= 1f)
        check(bounds("播放").right <= bounds("下一首").left && bounds("下一首").right <= bounds("更多").left)
        tap("播放")
        tap("暂停")
        tap("下一首")
        check(commands == listOf("play", "pause", "next"))
        tap("隐藏歌词")
        repeat(3) { render() }
        render(650)
        check(bounds("音量").bottom + 8f <= bounds("extension").top) {
            "Extension controls must not enter the volume hit area"
        }
        reduced.value = true
        width.value = 640
        repeat(3) { render() }
        check(abs(bounds("音量").center.x - 320f) <= 1f) { "Reduced motion should switch layouts immediately" }
    } finally {
        scene.close()
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyRapidPlayerSkips() {
    val firstColor = 0xff34105a.toInt()
    val covers = (0 until 8).map { index ->
        val color = if (index == 0) firstColor else 0xff000000.toInt() or ((32 * index) shl 8) or (25 * index)
        BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB).apply {
            setRGB(0, 0, width, height, IntArray(width * height) { color }, 0, width)
        }.toComposeImageBitmap()
    }
    fun track(index: Int, loading: Boolean = false) = LyricsPresentation(trackKey = "track-$index",
        title = "Track $index", artist = "Artist", durationMs = 230_000L + index * 1_000L,
        artwork = covers[index], artworkLoading = loading)
    val current = mutableStateOf(track(0))
    val marker = Color.Magenta
    val scene = ImageComposeScene(width = 640, height = 360) {
        val presentation = current.value
        PlayerPage(presentation, RenderOptions(immersiveCover = true), Modifier,
            onPlayback = { PlaybackClock.Sample(if (presentation.trackKey == "track-0") 144_000L else 0L, true, 0, 1f) },
            onSeek = {}, onTransport = {}, readVolume = { .65f },
            pageMenu = { Box(Modifier.size(12.dp).background(marker)) },
            lyrics = { Box(Modifier.size(24.dp).background(marker)) })
    }
    try {
        var time = 0L
        val coverCenter = AmllPlayerStyle(640f, 360f).cover(false).center
        fun frame() = scene.render(time.also { time += 16_666_667L }).use { image ->
            Bitmap.makeFromImage(image).use { bitmap ->
                fun visible(x: IntRange, y: IntRange) =
                    x.any { col -> y.any { row -> bitmap.getColor(col, row) == 0xffff00ff.toInt() } }
                check(visible(0..270, 150..300) && visible(250..620, 0..150)) {
                    "The rebuilt player lost its controls or lyrics while switching tracks"
                }
                bitmap.getColor(coverCenter.x.toInt(), coverCenter.y.toInt())
            }
        }
        val deadline = System.nanoTime() + 5_000_000_000L
        var initial = frame()
        while (initial != firstColor && System.nanoTime() < deadline) {
            Thread.sleep(12)
            initial = frame()
        }
        check(initial == firstColor) { "The immersive layer was never drawn before the fast skips" }
        for (index in listOf(1, 2, 1, 3, 4, 3, 5, 6, 3, 0, 7, 6)) {
            current.value = track(index, loading = true)
            frame()
            current.value = track(index)
            repeat(3) {
                frame()
                Thread.sleep(12)
            }
        }
        repeat(36) { frame() }

    } finally { scene.close() }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifySkipRoll(direction: Int) {
    val color = Color.Red
    var clicks = 0
    val scene = ImageComposeScene(width = 120, height = 100) {
        Box(Modifier.offset(30.dp, 20.dp)) {
            PlayerMediaButtonContent("Skip", 60f, 16f, enabled = true, reducedMotion = false,
                icon = { modifier, _ -> Box(modifier.background(color)) }, rollDirection = direction, onClick = { clicks++ })
        }
    }
    try {
        var time = 0L
        fun frame(): Set<Int> = scene.render(time.also { time += 16_666_667L }).use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                (0 until pixels.width).filterTo(mutableSetOf()) { x -> pixels.getColor(x, 50) == 0xffff0000.toInt() }
            }
        }
        val rest = frame()
        val center = Offset(60f, 50f)
        scene.sendPointerEvent(PointerEventType.Press, center, type = PointerType.Touch)
        scene.sendPointerEvent(PointerEventType.Release, center, type = PointerType.Touch)
        val rolled = List(32) { frame() }
        check(clicks == 1 && rolled.all { xs -> xs.isNotEmpty() && xs.all { it in 30..89 } })
        val moving = rolled.first { xs -> abs(xs.average() - rest.average()) > 5f }
        check((moving.average() - rest.average()) * direction > 0f)
        check(rolled.any { xs -> xs.any { it < 38 } && xs.any { it > 81 } } && rolled.last() == rest) {
            "The skip glyph should wrap through the opposite edge and settle at its starting point"
        }
    } finally { scene.close() }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyProgressHandoff() {
    val track = mutableStateOf("first" to .82f)
    val snapped = mutableStateOf(false)
    var displayed = 0f
    val scene = ImageComposeScene(width = 80, height = 30) {
        val (key, progress) = track.value
        val width = rememberDisplayedTrackProgress(key, progress, snapped.value)
        SideEffect { displayed = width }
    }
    try {
        var time = 0L
        fun frame(): Float {
            scene.render(time).close()
            time += 16_666_667L
            return displayed
        }
        check(frame() == .82f)
        track.value = "second" to .04f
        check(frame() == .82f)
        repeat(8) { frame() }
        val partial = frame()
        check(partial in .06f..0.80f)
        track.value = "third" to 0f
        check(abs(frame() - partial) < .06f) { "Fast skips should retarget the visible progress" }
        track.value = "third" to .55f
        snapped.value = true
        check(frame() == .55f) { "A seek must interrupt the reset immediately" }
    } finally { scene.close() }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyWordContrast(background: Int, ink: Int) {
    val line = LyricLine(0, 2_000, listOf(LyricWord("MMM ", 0, 800), LyricWord("MMM", 1_000, 2_000)))
    val document = LyricDocument(listOf(line), LyricDocument.Origin.TTML)
    val options = RenderOptions(glow = false, scale = false, reducedMotion = true)
    lateinit var layout: LineLayout
    val scene = ImageComposeScene(width = 455, height = 108) {
        val measurer = rememberTextMeasurer()
        val painter = remember(measurer) { LyricLinePainter(measurer) }
        DisposableEffect(painter) { onDispose { painter.close() } }
        layout = remember(measurer) {
            layoutLyrics(document, measurer, 455, 58f, false, false, false).single().rows.single()
        }
        Canvas(Modifier.fillMaxSize().background(Color(background))) {
            with(painter) { paintLine(layout, 900, options, 1f, Color(ink), 0f, adaptiveInk = true) }
        }
    }
    try {
        scene.render(0L).use { image ->
            Bitmap.makeFromImage(image).use { bitmap ->
                val base = inkLuminance(background)
                fun strongest(word: Int): Double {
                    val rect = layout.words[word].rects.single()
                    var strongest = base
                    for (x in rect.left.toInt() until rect.right.toInt()) {
                        for (y in rect.top.toInt() until rect.bottom.toInt()) {
                            val level = inkLuminance(bitmap.getColor(x, y))
                            if (abs(level - base) > abs(strongest - base)) strongest = level
                        }
                    }
                    return strongest
                }
                val sung = strongest(0)
                val upcoming = strongest(1)
                check(inkContrast(sung, upcoming) >= 2.4 && inkContrast(upcoming, base) >= 2.0) {
                    "Upcoming words need to look lighter or darker while remaining visible"
                }
            }
        }
    } finally { scene.close() }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyMediaButtonPull(reducedMotion: Boolean) {
    val marker = 0xff16cb75.toInt()
    val center = Offset(90f, 90f)
    var playClicks = 0
    var nextClicks = 0
    val scene = ImageComposeScene(width = 230, height = 200) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Box(Modifier.offset(60.dp, 60.dp)) {
                PlayerMediaButtonContent("Play", 60f, 16f, enabled = true, reducedMotion = reducedMotion,
                    icon = { modifier, _ -> Box(modifier.background(Color(marker))) }, onClick = { playClicks++ })
            }
            Box(Modifier.offset(120.dp, 60.dp)) {
                PlayerMediaButtonContent("Next", 60f, 16f, enabled = true, reducedMotion = reducedMotion,
                    icon = { modifier, _ -> Box(modifier.background(Color.Red)) }, onClick = { nextClicks++ })
            }
        }
    }
    var time = 0L
    fun frame(): Offset {
        time += 16_666_667L
        return scene.render(time).use { image ->
            Bitmap.makeFromImage(image).use { bitmap ->
                var xTotal = 0
                var yTotal = 0
                var pixels = 0
                for (y in 55..125) for (x in 55..125) {
                    if (bitmap.getColor(x, y) != marker) continue
                    xTotal += x
                    yTotal += y
                    pixels++
                }
                check(pixels > 0) { "The playback button disappeared while pulled" }
                Offset(xTotal.toFloat() / pixels + .5f, yTotal.toFloat() / pixels + .5f)
            }
        }
    }
    fun stableFrame(): Offset {
        repeat(4) { frame() }
        return frame()
    }
    fun event(kind: PointerEventType, location: Offset, down: Boolean, button: PointerButton? = null) {
        scene.sendPointerEvent(kind, location, timeMillis = time / 1_000_000L,
            buttons = PointerButtons(isPrimaryPressed = down), button = button)
    }
    fun press() = event(PointerEventType.Press, center, down = true, button = PointerButton.Primary)
    fun move(location: Offset) = event(PointerEventType.Move, location, down = true)
    fun release(location: Offset) = event(PointerEventType.Release, location, down = false, button = PointerButton.Primary)
    try {
        val origin = frame()
        press()
        move(center + Offset(18f, 0f))
        val near = stableFrame() - origin
        move(center + Offset(55f, 0f))
        val far = stableFrame() - origin
        val diagonal = center + Offset(55f, 43f)
        move(diagonal)
        val held = stableFrame() - origin
        if (reducedMotion) {
            check(held.getDistance() < 1f)
        } else {
            check(near.x in 7f..14f && far.x > near.x && far.x - near.x < near.x) {
                "Dragging farther should add less visual travel ($near, $far)"
            }
            check(held.x > 8f && held.y > 7f && held.getDistance() < 28f) {
                "The button should follow diagonally beyond its hit target ($held)"
            }
        }
        release(diagonal)
        val returning = List(32) { frame() - origin }
        if (!reducedMotion) {
            check(returning.any { it.x in 3f..held.x - 3f }) { "The button snapped back on release" }
            check(returning.any { it.x < -1f }) { "The release did not produce a spring rebound" }
        }
        check(returning.last().getDistance() < 1f && playClicks == 0 && nextClicks == 0)

        press()
        move(center + Offset(30f, 0f))
        move(center)
        release(center)
        check(playClicks == 0) { "Returning to the button before release triggered playback" }

        press()
        release(center + Offset(2f, 2f))
        check(playClicks == 1 && nextClicks == 0) { "A normal click was swallowed by the drag handler" }
    } finally { scene.close() }
}

private fun verifySeekAndVolumeHandoff() {
    val seek = NativeEndSeek()
    check(seek.target("a", 60_000L, 60_000L, 0L) == 59_750L)
    check(seek.target("a", 60_000L, 60_000L, 100_000_000L) == null)
    check(seek.target("b", 60_000L, 60_000L, 100_000_000L) == 59_750L)
    check(seek.target("b", 3_000L, 60_000L, 150_000_000L) == 3_000L)
    check(seek.target("b", 60_100L, 60_000L, 200_000_000L) == 59_750L)
    check(seek.target("b", 60_000L, 60_000L, 1_200_000_000L) == 59_750L)
    check(seek.target("short", 1L, 1L, 0L) == 0L)

    val handoff = PlayerValueHandoff(.01f)
    handoff.preview = .9f
    check(handoff.value(.2f) == .9f && handoff.committedValue(.2f) == .2f)
    handoff.submit(.9f, .2f, 0L)
    handoff.preview = null
    handoff.sample(.2f, 100L)
    check(handoff.committedValue(.2f) == .9f)
    handoff.sample(.895f, 200L)
    check(handoff.committedValue(.895f) == .895f)
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifySeekSecondaryCancellation() {
    val seeks = mutableListOf<Long>()
    val volumes = mutableListOf<Float>()
    val reducedMotion = mutableStateOf(false)
    val scene = ImageComposeScene(width = 340, height = 240) {
        PlayerControls(LyricsPresentation(trackKey = "seek", durationMs = 60_000L),
            AmllPlayerStyle(840f, 600f), RenderOptions(reducedMotion = reducedMotion.value), Modifier.fillMaxSize(),
            onPlayback = { PlaybackClock.Sample(20_000L, false, 0L, 1f) },
            onSeek = { seeks += it }, onTransport = {},
            readVolume = { .2f }, onVolume = { volumes += it }, readMode = { null }, onMode = {}) {}
    }
    try {
        var time = 0L
        fun render() { scene.render(time.also { time += 16_666_667L }).close() }
        fun nodes() = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
        fun control(label: String) = nodes().single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(label) }
        fun progress() = control("播放进度").config[SemanticsProperties.ProgressBarRangeInfo].current
        fun labels() = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
        render()
        val seekY = control("播放进度").boundsInRoot.center.y
        val volumeY = control("音量").boundsInRoot.center.y
        val restingLabels = labels()
        val playback = progress()
        fun railEnd() = scene.render(time.also { time += 16_666_667L }).use { image ->
            Bitmap.makeFromImage(image).use { bitmap ->
                (0 until bitmap.width).last { x -> bitmap.getColor(x, seekY.roundToInt()) ushr 24 > 128 }
            }
        }
        fun event(type: PointerEventType, x: Float, primary: Boolean, secondary: Boolean,
            button: PointerButton? = null, y: Float = seekY) {
            scene.sendPointerEvent(type, Offset(x, y), timeMillis = time / 1_000_000L,
                buttons = PointerButtons(isPrimaryPressed = primary, isSecondaryPressed = secondary), button = button)
            render()
        }

        val restingEnd = railEnd()
        event(PointerEventType.Press, 250f, false, true, PointerButton.Secondary)
        check(progress() == playback && labels() == restingLabels) { "A secondary press started a seek preview" }
        event(PointerEventType.Release, 250f, false, false, PointerButton.Secondary)
        check(seeks.isEmpty() && progress() == playback && labels() == restingLabels) {
            "A standalone secondary click changed the seek state"
        }

        event(PointerEventType.Press, 190f, true, false, PointerButton.Primary)
        event(PointerEventType.Move, 275f, true, false)
        check(seeks.isEmpty() && progress() > .8f && labels().size > restingLabels.size) {
            "Holding primary should preview the seek and show its timestamp"
        }
        val previewEnd = railEnd()
        event(PointerEventType.Press, 275f, true, true, PointerButton.Secondary)
        check(seeks.isEmpty() && progress() == playback && labels() == restingLabels) {
            "Secondary press should immediately clear the seek draft and its timestamp"
        }
        check(abs(railEnd() - previewEnd) <= 12) { "The rail jumped on the first frame after cancelling" }
        val returning = List(20) { railEnd() }
        check(returning.any { it in (restingEnd + 16)..(previewEnd - 16) } && returning.last() == restingEnd) {
            "The rail did not animate back to the playback position: $returning"
        }
        event(PointerEventType.Release, 275f, true, false, PointerButton.Secondary)
        event(PointerEventType.Move, 300f, true, false)
        event(PointerEventType.Release, 300f, false, false, PointerButton.Primary)
        check(seeks.isEmpty() && progress() == playback && labels() == restingLabels) {
            "Moving or releasing primary revived a cancelled seek"
        }

        event(PointerEventType.Press, 210f, true, false, PointerButton.Primary)
        event(PointerEventType.Press, 210f, true, true, PointerButton.Secondary)
        event(PointerEventType.Release, 210f, false, true, PointerButton.Primary)
        event(PointerEventType.Release, 210f, false, false, PointerButton.Secondary)
        check(seeks.isEmpty() && progress() == playback) { "Releasing primary first committed a cancelled seek" }

        event(PointerEventType.Press, 180f, true, false, PointerButton.Primary)
        event(PointerEventType.Move, 235f, true, false)
        check(seeks.isEmpty() && progress() in 0.68f..0.70f)
        event(PointerEventType.Release, 235f, false, false, PointerButton.Primary)
        check(seeks.single() in 41_400..41_500) { "The next primary drag did not seek on release" }

        event(PointerEventType.Press, 100f, true, false, PointerButton.Primary, volumeY)
        event(PointerEventType.Press, 100f, true, true, PointerButton.Secondary, volumeY)
        event(PointerEventType.Move, 240f, true, true, y = volumeY)
        check(volumes.size == 2 && volumes.last() in 0.73f..0.75f) { "The volume drag stopped reporting live values" }
        event(PointerEventType.Release, 240f, true, false, PointerButton.Secondary, volumeY)
        event(PointerEventType.Release, 240f, false, false, PointerButton.Primary, volumeY)
        check(volumes.size == 2 && seeks.size == 1)

        reducedMotion.value = true
        render()
        repeat(12) { render() }
        val committedEnd = railEnd()
        val committedLabels = labels()
        event(PointerEventType.Press, 300f, true, false, PointerButton.Primary)
        check(railEnd() > committedEnd + 30)
        event(PointerEventType.Press, 300f, true, true, PointerButton.Secondary)
        val reducedEnd = railEnd()
        check(reducedEnd == committedEnd && labels() == committedLabels) {
            "Reduced motion should restore the rail ($reducedEnd/$committedEnd) and clear the tooltip (${labels()}/$committedLabels)"
        }
        event(PointerEventType.Release, 300f, false, true, PointerButton.Primary)
        event(PointerEventType.Release, 300f, false, false, PointerButton.Secondary)
        check(seeks.size == 1)
    } finally {
        scene.close()
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyLiveVolumeDrag() {
    val changes = mutableListOf<Float>()
    val scene = ImageComposeScene(width = 340, height = 240) {
        PlayerControls(LyricsPresentation(trackKey = "volume", durationMs = 60_000L),
            AmllPlayerStyle(840f, 600f), RenderOptions(reducedMotion = true), Modifier.fillMaxSize(),
            onPlayback = { PlaybackClock.Sample(20_000L, false, 0L, 1f) },
            onSeek = { error("The volume drag must not seek") }, onTransport = {},
            readVolume = { .2f }, onVolume = { changes += it }, readMode = { null }, onMode = {}) {}
    }
    try {
        scene.render(0L).close()
        scene.sendPointerEvent(PointerEventType.Press, Offset(100f, 228f), type = PointerType.Touch)
        scene.render(16_666_667L).close()
        check(changes.single() in .24f..0.27f)
        scene.sendPointerEvent(PointerEventType.Move, Offset(240f, 228f), type = PointerType.Touch)
        scene.render(33_333_334L).close()
        check(changes.size == 2 && changes.last() in .73f..0.75f) {
            "The audio sink should receive changed volumes before pointer release: $changes"
        }
        scene.sendPointerEvent(PointerEventType.Release, Offset(240f, 228f), type = PointerType.Touch)
        scene.render(50_000_001L).close()
        check(changes.size == 2) { "Releasing an unchanged value sent a duplicate update" }
    } finally {
        scene.close()
    }
}
