package io.github.gaboron.amllspw.host

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

internal class NativePlayerGlass(private val original: Modifier) {
    // Salt's glassSource appends a cutout, a default graphics layer and a Haze source.
    private val elements = original.foldIn(mutableListOf<Modifier.Element>()) { chain, element ->
        chain.apply { add(element) }
    }
    private val cutouts = elements.indices.filter { elements[it].javaClass.name == CUTOUT }
    private val glassIndex = cutouts.singleOrNull()?.takeIf { index ->
        elements.getOrNull(index + 1) == defaultLayer &&
            elements.getOrNull(index + 2)?.javaClass?.name == HAZE
    }
    private val withoutGlass = if (glassIndex == null) original else {
        elements.filterIndexed { index, _ -> index !in glassIndex..glassIndex + 2 }
            .fold<Modifier.Element, Modifier>(Modifier) { chain, element -> chain.then(element) }
    }

    fun modifier(bypass: Boolean): Modifier = if (bypass) withoutGlass else original

    fun status(bypass: Boolean): String = when {
        cutouts.isEmpty() -> "absent"
        glassIndex == null -> "unsupported"
        bypass -> "bypassed"
        else -> "present"
    }

    private companion object {
        const val CUTOUT = "com.moriafly.salt.ui.material.GlassSource\$SourceElement"
        const val HAZE = "dev.chrisbanes.haze.HazeSourceElement"
        val defaultLayer = Modifier.graphicsLayer()
    }
}
