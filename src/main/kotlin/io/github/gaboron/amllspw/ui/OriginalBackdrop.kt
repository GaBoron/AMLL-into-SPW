// SPDX-License-Identifier: AGPL-3.0-only
// AMLL core/bg-render (4d8e027), SteveXMH and AMLL contributors.
package io.github.gaboron.amllspw.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.skiaCanvas
import io.github.gaboron.amllspw.cover.OklabColor
import io.github.gaboron.amllspw.diagnostics.AmllLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.random.Random

internal fun originalEffect(mode: OriginalBackground): RuntimeEffect {
    val path = "/player/" + mode.name.lowercase() + ".sksl"
    val stream = checkNotNull(OriginalMesh::class.java.getResourceAsStream(path))
    return RuntimeEffect.makeForShader(stream.bufferedReader().use { it.readText() })
}

private val effects = OriginalBackground.entries.associateWith { mode ->
    PlayerRenderResource {
        runCatching { originalEffect(mode) }.onFailure { AmllLog.warn("AMLL 背景不可用 $mode", it) }.getOrThrow()
    }
}

internal class OriginalScene(val mode: OriginalBackground, val seed: Int, palette: List<Int>, artwork: ImageBitmap?) {
    val mesh = if (mode == OriginalBackground.MESH) OriginalMesh(seed) else null
    val texture = if (artwork != null && (mesh != null || mode == OriginalBackground.PIXI)) originalTexture(artwork) else null
    val colors = FloatArray(12).also { out ->
        repeat(4) { index ->
            val color = OklabColor.fromRgb(palette.getOrElse(index) { 0xff404048.toInt() })
            out[index * 3] = color.lightness.toFloat()
            out[index * 3 + 1] = color.a.toFloat()
            out[index * 3 + 2] = color.b.toFloat()
        }
    }
}

internal class OriginalRenderer(private val scene: OriginalScene, effect: RuntimeEffect) : AutoCloseable {
    private val builder = RuntimeShaderBuilder(effect)
    private val paint = Paint()

    init {
        val random = Random(scene.seed)
        fun angle() = random.nextFloat() * (PI * 2).toFloat()
        scene.texture?.let { art ->
            Image.makeFromBitmap(art.asSkiaBitmap()).use { image ->
                image.makeShader(FilterTileMode.MIRROR, FilterTileMode.MIRROR, SamplingMode.LINEAR).use {
                    builder.child("art", it)
                }
            }
        }
        when (scene.mode) {
            OriginalBackground.ISOLATION -> {
                builder.uniform("u_colors", scene.colors)
                builder.uniform("u_random", angle(), angle(), angle())
                builder.uniform("u_flowParams", 4.5f + random.nextFloat(), 22f + random.nextFloat() * 7,
                    (.65f + random.nextFloat() * .2f) * if (random.nextBoolean()) 1 else -1,
                    (-11 + random.nextFloat() * 12) * .017453293f)
                builder.uniform("u_angleJitter", random.nextFloat() * .3f - .15f)
            }
            OriginalBackground.TITANIUM -> {
                builder.uniform("u_colors", scene.colors)
                builder.uniform("u_seed", angle(), angle(), angle())
                builder.uniform("u_crestMotion", angle(), angle(), random.nextFloat() * .3f - .15f)
                builder.uniform("u_grainOffset", random.nextFloat(), random.nextFloat())
                builder.uniform("u_flowSpeed", .01f)
                builder.uniform("u_lyricScrim", 0f)
            }
            OriginalBackground.PIXI -> builder.uniform("angles", angle(), angle(), angle(), angle())
            else -> Unit
        }
    }

    fun draw(canvas: Canvas, width: Float, height: Float, time: Float, bass: Float,
        effects: OriginalEffects = OriginalEffects(), flowTime: Float = time) {
        if (width <= 0 || height <= 0) return
        builder.uniform("u_resolution", width, height)
        when (scene.mode) {
            OriginalBackground.MESH -> {
                builder.uniform("angle", time * .2f + bass * .2f)
                builder.uniform("volume", bass * .1f)
            }
            OriginalBackground.ISOLATION -> {
                builder.uniform("u_time", time)
                builder.uniform("u_enableLightWave", if (effects.lightWave) 1 else 0)
                builder.uniform("u_enableDithering", if (effects.isolationDither) 1 else 0)
            }
            OriginalBackground.TITANIUM -> {
                builder.uniform("u_metal", effects.grain / 100f, effects.sparkle / 100f,
                    effects.sheen / 100f, effects.metalness / 100f)
                builder.uniform("u_enableDithering", if (effects.titaniumDither) 1 else 0)
                builder.uniform("u_colorTime", time / 8f % 1f)
                builder.uniform("u_flowTime", flowTime)
                builder.uniform("u_lowFreq", bass)
                builder.uniform("u_aspect", width / height)
            }
            OriginalBackground.PIXI -> builder.uniform("time", time)
            else -> return
        }
        builder.makeShader().use { shader ->
            paint.shader = shader
            try {
                scene.mesh?.draw(canvas, width, height, paint) ?: canvas.drawRect(Rect.makeWH(width, height), paint)
            } finally { paint.shader = null }
        }
    }

    override fun close() {
        paint.close()
        builder.close()
    }
}

@Composable
internal fun OriginalBackdrop(song: LyricsPresentation, poster: ImageBitmap?, settings: OriginalSettings,
    spectrum: PlayerSpectrumMotion) {
    val mode = settings.background
    if (mode == OriginalBackground.SOLID) return
    val art = poster ?: song.artwork
    var scene by remember { mutableStateOf<OriginalScene?>(null) }
    VisiblePlayerEffect(song.trackKey, mode, art, song.artworkLoading, song.palette) {
        if (song.artworkLoading && art == null) return@VisiblePlayerEffect
        scene = if (art == null && (mode == OriginalBackground.MESH || mode == OriginalBackground.PIXI)) null
        else withContext(Dispatchers.Default) { OriginalScene(mode, song.trackKey.hashCode(), song.palette, art) }
    }
    var seconds by remember { mutableFloatStateOf(0f) }
    var flowSeconds by remember { mutableFloatStateOf(0f) }
    var bass by remember { mutableFloatStateOf(0f) }
    val probe = rememberProbe(settings.staticBackground)
    val fps = settings.effects.frameRate
    VisiblePlayerEffect(settings.staticBackground, scene != null, fps, spectrum) {
        if (settings.staticBackground || scene == null) return@VisiblePlayerEffect
        val interval = 1_000_000_000L / fps
        var previous = 0L
        var next = 0L
        while (true) withFrameNanos { now ->
            if (now >= next) {
                val dt = if (previous == 0L) 0f else (now - previous).coerceAtMost(100_000_000L) / 1e9f
                bass = spectrum.bassExpansion()
                seconds += dt
                flowSeconds += dt * (1f + .35f * bass)
                previous = now
                next = if (now - next >= interval) now + interval else next + interval
            }
        }
    }
    val fade = if (mode == OriginalBackground.TITANIUM) settings.effects.crestShiftMs else 500
    Crossfade(scene, Modifier.fillMaxSize(), animationSpec = tween(fade, easing = Easing {
        ((1 - cos(PI * it)) / 2).toFloat()
    })) { layer ->
        if (layer == null) return@Crossfade
        val effect = effects.getValue(layer.mode).rememberValue() ?: return@Crossfade
        val renderer = remember(layer, effect) { OriginalRenderer(layer, effect) }
        DisposableEffect(renderer) { onDispose { renderer.close() } }
        val factor = settings.effects.scale
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize(factor).graphicsLayer {
                if (factor < 1f) {
                    compositingStrategy = CompositingStrategy.Offscreen
                    scaleX = 1f / factor
                    scaleY = scaleX
                }
            }) {
                probe?.background(io.github.gaboron.amllspw.telemetry.Mode.orig, fps.toInt())
                renderer.draw(drawContext.canvas.skiaCanvas, size.width, size.height, seconds,
                    if (settings.staticBackground) 0f else bass, settings.effects, flowSeconds)
            }
        }
    }
}
