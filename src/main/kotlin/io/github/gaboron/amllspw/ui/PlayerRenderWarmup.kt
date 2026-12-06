package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.rememberCanvasBackdrop

internal val playerWindowWarmup = PlayerRenderResource(::warmPlayerWindow)
internal val playerGlassWarmup = PlayerRenderResource(::warmPlayerGlass)

@OptIn(ExperimentalComposeUiApi::class)
internal fun warmPlayerWindow() {
    val expanded = mutableStateOf(false)
    val scene = ImageComposeScene(width = 48, height = 48) {
        WindowPlayerAnimation(expanded.value, reducedMotion = false) {
            Box(Modifier.fillMaxSize().background(Color.White))
        }
    }
    try {
        scene.render(0L).close()
        expanded.value = true
        for (time in listOf(16L, 32L, 144L, 352L)) scene.render(time * 1_000_000).close()
        expanded.value = false
        for (time in listOf(368L, 384L, 480L, 624L)) scene.render(time * 1_000_000).close()
    } finally {
        scene.close()
    }
}

/** Exercise the real lens, rim, shadow and morph paths without opening a popup or capturing the live page. */
@OptIn(ExperimentalComposeUiApi::class)
internal fun warmPlayerGlass() {
    val anchor = Rect(4f, 4f, 34f, 34f)
    val card = Rect(30f, 24f, 126f, 110f)
    val source = PlayerGlassMotion.source(anchor)
    val settled = PlayerGlassMotion.open(source, card, 1f, 1f, anchor)
    val steps = listOf(
        PlayerGlassMotion.open(source, card, .23f, 1f, anchor),
        settled,
        PlayerGlassMotion.close(settled, anchor, .34f, returnToAnchor = true),
    )
    val step = mutableStateOf(steps.first())
    val dark = mutableStateOf(true)
    val scene = ImageComposeScene(width = 128, height = 112) {
        val backdrop = rememberCanvasBackdrop { drawRect(Brush.linearGradient(listOf(Color.Black, Color.White))) }
        val frame = step.value
        val outline = frame.outline
        Box(Modifier.size(outline.bounds.width.dp, outline.bounds.height.dp).playerGlassSurface(backdrop, dark.value,
            shape = { frame.surfaceShape(Density(1f)) }, optics = { frame.optics }, frost = { frame.frost }, opacity = { frame.opacity },
            merged = { outline.merged }, clipResult = { frame === steps.last() }))
    }
    try {
        for ((index, frame) in steps.withIndex()) {
            step.value = frame
            dark.value = index != 1
            scene.render(index * 16_666_667L).close()
        }
    } finally {
        scene.close()
    }
}
