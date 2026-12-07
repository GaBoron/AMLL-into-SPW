package io.github.gaboron.amllspw.verify

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.toComposeImageBitmap
import io.github.gaboron.amllspw.cover.blurredCoverArtwork
import io.github.gaboron.amllspw.cover.component
import io.github.gaboron.amllspw.cover.inkContrast
import io.github.gaboron.amllspw.cover.inkLuminance
import io.github.gaboron.amllspw.ui.ArtworkFlowRenderer
import io.github.gaboron.amllspw.ui.LyricsPresentation
import io.github.gaboron.amllspw.ui.PlayerBackground
import org.jetbrains.skia.Bitmap
import java.awt.image.BufferedImage

@OptIn(ExperimentalComposeUiApi::class)
internal fun verifyArtworkFlow() {
    // A center crop sees only white. Only full-frame sampling can recover the colored sides.
    val source = BufferedImage(480, 160, BufferedImage.TYPE_INT_RGB).apply {
        setRGB(0, 0, width, height, IntArray(width * height) {
            when (it % width) {
                in 0..153 -> 0xffed2850.toInt()
                in 326..479 -> 0xff2372ec.toInt()
                else -> -1
            }
        }, 0, width)
    }.toComposeImageBitmap()
    val cover = LyricsPresentation(trackKey = "wide cover",
        backgroundArtwork = blurredCoverArtwork(source),
        enhancedBackgroundArtwork = blurredCoverArtwork(source, enhanced = true))
    val enhanced = mutableStateOf(false)
    val reducedMotion = mutableStateOf(true)
    ArtworkFlowRenderer.shader.preload()
    val scene = ImageComposeScene(width = 224, height = 144) {
        PlayerBackground(cover, reducedMotion.value, enhanced.value)
    }
    try {
        fun sample(ms: Long) = scene.render(ms * 1_000_000L).use { image ->
            Bitmap.makeFromImage(image).use { bitmap ->
                (4 until bitmap.height step 4).flatMap { y ->
                    (4 until bitmap.width step 4).map { x -> bitmap.getColor(x, y) }
                }
            }
        }
        val standard = sample(0)
        check(standard.all { component(it, 0) - component(it, 16) in -3..3 })

        enhanced.value = true
        val still = sample(16)
        check(still.any { component(it, 16) - component(it, 8) > 30 } &&
            still.any { component(it, 0) - component(it, 16) > 30 }) {
            "Enhanced flow lost one of the artwork's colored edges"
        }
        check(still.all { inkContrast(1.0, inkLuminance(it)) >= 4.5 }) {
            "Enhanced flow overwhelmed white text on a bright cover"
        }
        check(sample(1800) == still) { "Reduced motion did not freeze the enhanced colors" }

        reducedMotion.value = false
        sample(1816)
        sample(1832)
        check(sample(3400) != still) { "Enhanced colors did not resume flowing" }
    } finally {
        scene.close()
    }
}
