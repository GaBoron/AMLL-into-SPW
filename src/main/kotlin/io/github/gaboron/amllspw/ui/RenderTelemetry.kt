@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
package io.github.gaboron.amllspw.ui

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalDensity
import io.github.gaboron.amllspw.telemetry.*
import org.jetbrains.skiko.SkiaLayer
import java.awt.Container
import kotlin.math.roundToInt

internal val LocalExpanded = compositionLocalOf { true }
internal val LocalSampling = compositionLocalOf { true }

@Composable
internal fun visibleMetrics(): Metrics? =
    if (LocalPlayerVisible.current && LocalExpanded.current) Telemetry.session.value else null

private fun Container.layers(): List<SkiaLayer> = components.flatMap {
    when (it) {
        is SkiaLayer -> listOf(it)
        is Container -> it.layers()
        else -> emptyList()
    }
}

private val gpuName = Regex("(?:NVIDIA |AMD |Intel\\(R\\) |Intel |Radeon |GeForce )[A-Za-z0-9 ()+.-]{2,65}")
private val hardwareId = Regex("(?i)PCI|VEN_|DEV_|SUBSYS|GUID|LUID|0x|[0-9]{7,}")

@Composable
private fun observeDisplay(m: Metrics) {
    val window = LocalAwtWindow.current ?: return
    val dpi = (LocalDensity.current.density * 100).roundToInt()
    DisposableEffect(window,m,dpi) {
        fun update() {
            runCatching {
                val hz = window.graphicsConfiguration?.device?.displayMode?.refreshRate ?: 0
                val layer = window.layers().singleOrNull()
                val backend = when (layer?.renderApi?.name) {
                    "DIRECT3D" -> "d3d"
                    "OPENGL", "ANGLE" -> "gl"
                    "SOFTWARE", "DIRECT_SOFTWARE" -> "sw"
                    else -> "unknown"
                }
                // OpenGL queries require the renderer's current context. Only D3D caches the adapter name.
                val gpu = if (backend == "d3d") layer?.renderInfo?.lineSequence()
                    ?.firstOrNull { it.startsWith("Video card: ") }?.removePrefix("Video card: ")
                    ?.takeIf { gpuName.matches(it) && !hardwareId.containsMatchIn(it) } else null
                synchronized(m) {
                    m.daily.hz = if (hz in 24..1000) hz else 0
                    m.daily.dpi = if (dpi in 50..600) dpi else 0
                    m.daily.backend = backend
                    m.daily.gpu = gpu ?: "unknown"
                }
            }
        }
        val listener = java.beans.PropertyChangeListener { update() }
        window.addPropertyChangeListener("graphicsConfiguration",listener)
        update()
        onDispose { window.removePropertyChangeListener("graphicsConfiguration",listener) }
    }
}

internal class VisibleSurface(private val m: Metrics, private val page: Boolean) {
    private val start = System.nanoTime()
    private var drawn = false
    fun draw(bits: Int, style: Int = 0) {
        if (!m.alive) return
        if (!drawn) {
            drawn = true
            m.visible(page,1)
            if (page) synchronized(m) {
                if (m.daily.first == 0) m.daily.first = ((System.nanoTime()-start)/1_000_000).coerceIn(1,600000).toInt()
            }
        }
        m.use(bits,style)
    }
    fun close() { if (drawn) m.visible(page,-1) }
}

@Composable
internal fun rememberSurface(page: Boolean): VisibleSurface? {
    val session = visibleMetrics() ?: return null
    observeDisplay(session)
    val surface = remember(session,page) { VisibleSurface(session,page) }
    DisposableEffect(surface) { onDispose { surface.close() } }
    return surface
}

@Composable
internal fun Modifier.observePage(o: RenderOptions, expanded: Boolean): Modifier {
    if (!expanded) return this
    val surface = rememberSurface(true) ?: return this
    var bits = Feature.PAGE
    if (o.original != null) bits = bits or Feature.ORIGINAL
    else if (o.stage != PlayerStage.DEFAULT) bits = bits or Feature.STAGE
    if (o.reducedMotion) bits = bits or Feature.REDUCED
    val style = if (o.original == null) 1 shl o.stage.ordinal else 0
    return drawWithContent {
        drawContent()
        surface.draw(bits,style)
    }
}

@Composable
internal fun rememberProbe(reduced: Boolean = false): FrameProbe? {
    val m = visibleMetrics() ?: return null
    if (reduced || !LocalSampling.current) return null
    return remember(m) { FrameProbe(m) }
}

internal fun LineLayout.observedFeatures(active: Boolean): Int {
    var bits = 0
    if (active && line.hasWordTiming && words.isNotEmpty()) bits = bits or Feature.WORDS
    if (line.duet || line.background) bits = bits or Feature.VOICES
    if (upperRomanization != null) bits = bits or Feature.ROMANIZATION
    if (rubyRuns.isNotEmpty()) bits = bits or Feature.RUBY
    for (i in auxiliary.indices) bits = bits or if (auxiliary[i].translation) Feature.TRANSLATION else Feature.ROMANIZATION
    return bits
}
