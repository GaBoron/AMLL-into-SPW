package io.github.gaboron.amllspw.verify

import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Rect as ComposeRect
import io.github.gaboron.amllspw.cover.blendImmersiveColors
import io.github.gaboron.amllspw.cover.COVER_SAMPLE_SIZE
import io.github.gaboron.amllspw.cover.CoverColorField
import io.github.gaboron.amllspw.cover.ImmersiveCoverRenderer
import io.github.gaboron.amllspw.cover.ImmersiveCover
import io.github.gaboron.amllspw.cover.ImmersiveBackdropPlate
import io.github.gaboron.amllspw.cover.ImmersiveBackdropSamples
import io.github.gaboron.amllspw.cover.ImmersiveBackdropTone
import io.github.gaboron.amllspw.cover.ImmersiveRevealMask
import io.github.gaboron.amllspw.cover.ImmersiveRevealInkTone
import io.github.gaboron.amllspw.cover.ImmersiveRevealRenderer
import io.github.gaboron.amllspw.cover.ImmersiveToneMask
import io.github.gaboron.amllspw.cover.MATERIAL_COLUMNS
import io.github.gaboron.amllspw.cover.MATERIAL_ROWS
import io.github.gaboron.amllspw.cover.MATERIAL_TILE
import io.github.gaboron.amllspw.cover.component
import io.github.gaboron.amllspw.cover.coverBackdropProfile
import io.github.gaboron.amllspw.cover.coverDetailMask
import io.github.gaboron.amllspw.cover.coverEdgeMatte
import io.github.gaboron.amllspw.cover.extractCoverMaterial
import io.github.gaboron.amllspw.cover.immersivePagePalette
import io.github.gaboron.amllspw.cover.immersiveRevealTextureShader
import io.github.gaboron.amllspw.cover.immersiveInkFamilies
import io.github.gaboron.amllspw.cover.inkContrast
import io.github.gaboron.amllspw.cover.inkLuminance
import io.github.gaboron.amllspw.cover.OklabColor
import io.github.gaboron.amllspw.cover.prepareImmersiveCover
import io.github.gaboron.amllspw.cover.rasterizeImmersiveReveal
import io.github.gaboron.amllspw.cover.trimCoverMatte
import io.github.gaboron.amllspw.ui.AmllPlayerStyle
import io.github.gaboron.amllspw.ui.ImmersiveArtwork
import io.github.gaboron.amllspw.ui.ImmersiveCoverButton
import io.github.gaboron.amllspw.ui.ImmersivePlayerBackground
import io.github.gaboron.amllspw.ui.ImmersivePlayerPalette
import io.github.gaboron.amllspw.ui.ImmersiveRevealReadiness
import io.github.gaboron.amllspw.ui.LyricsPresentation
import io.github.gaboron.amllspw.ui.MixArtwork
import io.github.gaboron.amllspw.ui.MixPhase
import io.github.gaboron.amllspw.ui.PlayerImmersiveArtwork
import io.github.gaboron.amllspw.ui.PlayerMix
import io.github.gaboron.amllspw.ui.immersivePlayerShader
import io.github.gaboron.amllspw.ui.rememberImmersiveArtworkLayers
import io.github.gaboron.amllspw.ui.rememberImmersiveMixProgress
import io.github.gaboron.amllspw.ui.rememberImmersivePlayerPalette
import io.github.gaboron.amllspw.ui.rememberPlayerImmersiveArtwork
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Shader
import org.jetbrains.skia.Surface
import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun verifyImmersiveCover() {
    val edge = COVER_SAMPLE_SIZE
    val dark = 0xff1f2731.toInt()
    val flat = IntArray(edge * edge) { dark }
    val field = CoverColorField(flat)
    check(field.pixels().all { it == dark }) { "Flat artwork developed gaps or visible seams" }
    val uniform = coverBackdropProfile(flat)
    check(uniform.groundWeight == 1f && uniform.ground == dark)
    val mask = coverDetailMask(flat, field, uniform)
    for (i in 0 until edge) {
        check((mask[i] and 255) == 0 && (mask[(edge - 1) * edge + i] and 255) == 0)
        check((mask[i * edge] and 255) == 0 && (mask[i * edge + edge - 1] and 255) == 0)
    }
    check(mask.count { (it and 255) == 255 } > edge * edge * .80)
    val crop = Rect.makeWH(128f, 128f)
    val framed = IntArray(edge * edge) { index ->
        if (index / edge < 4 || index / edge >= edge - 4) -1 else dark
    }
    check(trimCoverMatte(crop, framed) == Rect.makeLTRB(0f, 4f, 128f, 124f))
    framed.fill(dark, edge * (edge - 4))
    check(trimCoverMatte(crop, framed) == crop) { "A single light edge was mistaken for a matte" }
    verifyCoverMaterial()
    verifyCoverEdgeMatte()
    verifyImmersiveRendering()
    verifyCachedImmersiveBackdrop()
    verifyRectangularImmersiveCovers()
    verifyFullWidthImmersiveCover()
    verifyAdaptiveCoverExtension()
    verifyImmersiveInk()
    verifyImmersiveTransition()
    verifyCoverHoverDoesNotPaint()
    verifyImmersiveHandoffWhileLoading()
    verifyImmersiveMixReveal()
    verifyImmersiveMixTiming()
    println("Immersive cover: edge matting, contrast, cached backdrop, spatial mix reveal and loading handoff passed")
}

private fun verifyFullWidthImmersiveCover() {
    val stripe = 0xffec5925.toInt()
    val image = BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB).apply {
        for (y in 0 until height) for (x in 0 until width) {
            setRGB(x, y, if (y in 60..68) stripe else 0xff184568.toInt())
        }
    }.toComposeImageBitmap()
    val cover = prepareImmersiveCover(image) {}
    val style = AmllPlayerStyle(420f, 550f, immersive = true, hasCornerControls = true)
    val anchor = style.cover(true)
    check(anchor.left == 0f && anchor.right == style.width && style.cover(false).left > 0f)
    check(anchor.top >= 0f && anchor.height < anchor.width && anchor.bottom < style.controls(anchor).top)
    ImmersiveCoverRenderer.makeEffect().use { effect ->
        ImmersiveCoverRenderer(effect, cover).use { renderer ->
            Surface.makeRasterN32Premul(420, 550).use { surface ->
                renderer.draw(surface.canvas, style.width, style.height,
                    Rect.makeLTRB(anchor.left, anchor.top, anchor.right, anchor.bottom))
                surface.makeImageSnapshot().use { frame ->
                    Bitmap.makeFromImage(frame).use { bitmap ->
                        val y = anchor.center.y.roundToInt()
                        check(bitmap.getColor(0, y) == stripe && bitmap.getColor(419, y) == stripe) {
                            "The immersive image faded into the background before the window edge"
                        }
                    }
                }
            }
        }
    }
}

private fun verifyCachedImmersiveBackdrop() {
    check(ImmersiveBackdropPlate.rasterSize(0, 100) == IntSize.Zero)
    check(ImmersiveBackdropPlate.rasterSize(3840, 2160) == IntSize(3840, 2160))
    check(ImmersiveBackdropPlate.rasterSize(4320, 7680) == IntSize(2160, 3840))
    val above = ImmersiveBackdropPlate.rasterSize(3841, 2160)
    check(above.width >= 3839 && above.height >= 2159 && above.width * above.height <= 3840 * 2160)
    val poster = BufferedImage(42, 70, BufferedImage.TYPE_INT_ARGB).apply {
        for (y in 0 until height) for (x in 0 until width)
            setRGB(x, y, if ((x + y) % 5 == 0) 0xffdf9140.toInt() else 0xff66492f.toInt())
    }.toComposeImageBitmap()
    val video = BufferedImage(poster.width, poster.height, BufferedImage.TYPE_INT_ARGB).apply {
        for (y in 0 until height) for (x in 0 until width) setRGB(x, y, 0xff183ee8.toInt())
    }.toComposeImageBitmap()
    val width = 192
    val height = 137
    val tone = ImmersiveBackdropTone(darken = false, knee = .10, compression = .86)
    val mask = ImmersiveToneMask(listOf(ComposeRect(101f, 11f, 172f, 109f)))
    val cover = prepareImmersiveCover(poster, moving = true) {}
    fun compare(anchor: Rect, fullWidth: Boolean) = ImmersiveCoverRenderer.makeEffect().use { effect ->
        checkNotNull(ImmersiveBackdropPlate.rasterize(effect, cover, width, height, anchor, tone, mask) {}).use { plate ->
            ImmersiveCoverRenderer(effect, cover).use { renderer ->
                for (frame in listOf(null, video)) for (opacity in listOf(1f, .53f)) {
                    val actual = Surface.makeRasterN32Premul(width, height)
                    val expected = Surface.makeRasterN32Premul(width, height)
                    actual.use {
                        expected.use {
                            val underlay = 0xff173549.toInt()
                            actual.canvas.clear(underlay)
                            expected.canvas.clear(underlay)
                            plate.draw(actual.canvas, opacity, moving = frame != null) { patch ->
                                check(frame != null && patch.height < height &&
                                    (if (fullWidth) patch.width == width.toFloat() else patch.width < anchor.width)) {
                                    "The live patch must match the visible video area"
                                }
                                renderer.draw(actual.canvas, width.toFloat(), height.toFloat(), anchor, tone,
                                    opacity = opacity, regionBlend = mask, video = frame, drawBounds = patch)
                            }
                            renderer.draw(expected.canvas, width.toFloat(), height.toFloat(), anchor, tone,
                                opacity = opacity, regionBlend = mask, video = frame)
                            actual.makeImageSnapshot().use { current ->
                                expected.makeImageSnapshot().use { reference ->
                                    Bitmap.makeFromImage(current).use { cached ->
                                        Bitmap.makeFromImage(reference).use { live ->
                                            for (y in 0 until height) for (x in 0 until width) {
                                                val a = cached.getColor(x, y)
                                                val b = live.getColor(x, y)
                                                check(listOf(16, 8, 0).all { abs(component(a, it) - component(b, it)) <= 1 }) {
                                                    "Cached immersive backdrop changed pixel ($x, $y) at opacity $opacity"
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    compare(Rect.makeXYWH(15.25f, 28.5f, 78f, 78f), fullWidth = false)
    compare(Rect.makeWH(width.toFloat(), 90f), fullWidth = true)
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyCoverHoverDoesNotPaint() {
    var toggles = 0
    val scene = ImageComposeScene(width = 96, height = 96) {
        Box(Modifier.fillMaxSize().background(Color(0xff304460))) {
            ImmersiveCoverButton(Modifier.size(76.dp), "隐藏歌词") { toggles++ }
        }
    }
    try {
        fun pixel(ms: Long) = scene.render(ms * 1_000_000L).use { image ->
            Bitmap.makeFromImage(image).use { it.getColor(35, 35) }
        }
        val before = pixel(0)
        val point = Offset(35f, 35f)
        scene.sendPointerEvent(PointerEventType.Move, point, type = PointerType.Mouse)
        pixel(16)
        check(pixel(180) == before) { "Hovering the cover painted over its blended background" }
        scene.sendPointerEvent(PointerEventType.Press, point, type = PointerType.Touch)
        scene.sendPointerEvent(PointerEventType.Release, point, type = PointerType.Touch)
        pixel(200)
        check(toggles == 1) { "The cover stopped toggling lyrics after removing its indication" }
    } finally { scene.close() }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyImmersiveHandoffWhileLoading() {
    fun cover(color: Int) = BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB).apply {
        setRGB(0, 0, width, height, IntArray(width * height) { color }, 0, width)
    }.toComposeImageBitmap()
    val outgoing = cover(0xff36204a.toInt())
    val incoming = cover(0xffc7ab62.toInt())
    val presentation = mutableStateOf(LyricsPresentation(trackKey = "old|path", artwork = outgoing))
    val mix = mutableStateOf<PlayerMix?>(null)
    var visible = PlayerImmersiveArtwork()
    immersivePlayerShader.preload()
    val scene = ImageComposeScene(width = 16, height = 16) {
        val artwork = rememberPlayerImmersiveArtwork(presentation.value, mix.value, reducedMotion = false)
        SideEffect { visible = artwork }
    }
    try {
        var time = 0L
        fun draw() { scene.render(time.also { time += 16_666_667L }).close() }
        fun await(condition: () -> Boolean) {
            val deadline = System.nanoTime() + 4_000_000_000L
            do {
                draw()
                if (condition()) return
                Thread.sleep(5)
            } while (System.nanoTime() < deadline)
            error("Cover preparation did not reach the expected state")
        }
        await { visible.layers.isNotEmpty() }
        val shown = visible.layers.single().artwork
        val handoff = PlayerMix(1, "old|path", "new", MixArtwork(null, null), 4_000, phase = MixPhase.Handoff)
        presentation.value = LyricsPresentation(trackKey = "new|path", artworkLoading = true)
        mix.value = handoff
        repeat(4) {
            draw()
            check(visible.layers.singleOrNull()?.artwork === shown && visible.reveal == null) {
                "A playback handoff replaced the visible cover before the incoming artwork was ready"
            }
        }
        mix.value = handoff.copy(incomingArtwork = MixArtwork(incoming, null))
        await { visible.reveal?.incoming != null }
        check(visible.reveal?.outgoing === shown)
        mix.value = mix.value?.copy(phase = MixPhase.Finished)
        draw()
        mix.value = null
        repeat(5) {
            draw()
            check(visible.reveal?.outgoing === shown && visible.reveal?.progress == 0f) {
                "Finishing or expiring a host mix discarded the outgoing cover while the texture was still late"
            }
        }
        checkNotNull(visible.reveal).textures.prepared()
        await { visible.reveal?.progress?.let { it in .25f..0.9f } == true }
        await { visible.reveal == null }
        check(visible.layers.single().artwork.cover.original === incoming)
    } finally { scene.close() }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyImmersiveMixTiming() {
    val mix = mutableStateOf(PlayerMix(1, "old", "new", MixArtwork(null, null), 4_000))
    val textures = ImmersiveRevealReadiness()
    var displayed = 0f
    val scene = ImageComposeScene(width = 32, height = 32) {
        val progress = rememberImmersiveMixProgress(mix.value, ready = textures.ready).value
        SideEffect { displayed = progress }
    }
    try {
        fun frame(ms: Long): Float {
            scene.render(ms * 1_000_000).close()
            return displayed
        }
        frame(0)
        frame(16)
        check(frame(650) == 0f) { "The preview ran while its textures were still loading" }
        textures.prepared()
        check(frame(666) == 0f) { "The ready frame should start from the outgoing cover" }
        frame(682)
        check(frame(858) in .10f..0.18f) { "The immersive preview moves too abruptly at the start" }
        val preview = frame(1_900)
        check(preview == .34f)
        mix.value = mix.value.copy(phase = MixPhase.Handoff)
        check(frame(1_916) == preview)
        frame(1_932)
        check(frame(2_200) in preview..0.65f)
        check(frame(3_050) == .66f) { "The cover should begin changing by the audio handoff" }
        mix.value = mix.value.copy(phase = MixPhase.Finished)
        check(frame(3_066) == .66f)
        frame(3_082)
        check(frame(3_300) in .67f..0.99f) { "The reveal should finish its sweep after the mix ends" }
        check(frame(4_300) == 1f)
    } finally {
        scene.close()
    }
}

private fun verifyImmersiveMixReveal() {
    val width = 320f
    val height = 200f
    withRevealRenderer { renderer ->
        val sources = listOf(255, 208, 18, 60).map { level ->
            Shader.makeColor(0xff000000.toInt() or (level shl 16) or (level shl 8) or level)
        }
        try {
            Surface.makeRasterN32Premul(width.toInt(), height.toInt()).use { surface ->
                fun inspect(progress: Float, materialOnly: Boolean = false,
                    ink: ImmersiveRevealInkTone? = null, verify: (Bitmap) -> Unit) {
                    val old = if (materialOnly) sources[1] else sources[0]
                    val new = if (materialOnly) sources[3] else sources[2]
                    renderer.draw(surface.canvas, width, height, progress, old, new, ink)
                    surface.makeImageSnapshot().use { image -> Bitmap.makeFromImage(image).use(verify) }
                }
                val preview = .34f
                inspect(preview) { pixels ->
                    check((pixels.getColor(81, 95) and 255) == 255) { "The cover detail left before handoff" }
                    check((pixels.getColor(12, 12) and 255) == 255 && (pixels.getColor(310, 187) and 255) < 115) {
                        "The next material should enter from the right before reaching the opposite side"
                    }
                }
                inspect(.55f, materialOnly = true) { pixels ->
                    val rows = listOf(12, 24, 162, 187).map { y ->
                        (0 until width.toInt()).map { x -> pixels.getColor(x, y) and 255 }
                    }
                    val bend = rows.map { row -> row.indexOfFirst { it < 134 } }
                    check(bend.all { it >= 0 } && bend.max() - bend.min() >= 20) {
                        "The material front should bend across the viewport"
                    }
                    check(rows.all { row -> row.zipWithNext().all { (a, b) -> abs(a - b) <= 3 } }) {
                        "The material front should not create a sharp edge"
                    }
                }
                for (progress in listOf(.25f, .55f, .72f, .87f)) {
                    val mask = ImmersiveRevealMask(width, height, progress)
                    inspect(progress) { pixels ->
                        // The background can be on a different part of the sweep here. Crossing
                        // the album's bottom edge must still leave a continuous color ramp.
                        for (x in 32..130) {
                            val above = pixels.getColor(x, 149) and 255
                            val below = pixels.getColor(x, 150) and 255
                            check(abs(above - below) <= 4) { "Color jumps at the bottom album edge at x=$x" }
                        }
                        for (y in 0 until height.toInt() step 5) {
                            for (x in 0 until width.toInt() step 3) {
                                val expected = (255f - 237f * mask.incomingWeight(x + .5f, y + .5f)).roundToInt()
                                check(abs((pixels.getColor(x, y) and 255) - expected) <= 2) {
                                    "Foreground contrast sampling disagrees with the cover at $x,$y"
                                }
                            }
                        }
                    }
                }
                val handoff = ImmersiveRevealMask(width, height, .66f)
                check(handoff.incomingWeight(54f, 95f) in .1f..0.6f && handoff.incomingWeight(111f, 95f) > .65f) {
                    "The sweep should visibly cross the left artwork during handoff"
                }
                val light = 0xffd0d0d0.toInt()
                val dark = 0xff3c3c3c.toInt()
                val families = immersiveInkFamilies(0xffd96f4a.toInt(), intArrayOf(light, dark))
                val palette = immersivePagePalette(listOf(intArrayOf(light, dark)), families)
                val tone = checkNotNull(palette.backdropTone)
                check(OklabColor.fromRgb(palette.ink.primary).chroma >= .024)
                val inkTone = ImmersiveRevealInkTone(tone, listOf(ComposeRect(0f, 8f, width, 32f)))
                inspect(.55f, materialOnly = true, ink = inkTone) { pixels ->
                    val inkLevel = inkLuminance(palette.ink.primary)
                    for (x in listOf(8, 309)) {
                        check(inkContrast(inkLevel, inkLuminance(pixels.getColor(x, 20))) >= 4.48) {
                            "The mixed artwork lost legible colored ink under the title and lyrics"
                        }
                    }
                    check(pixels.getColor(309, 190) == dark) { "Contrast correction spread beyond the text region" }
                }
                inspect(1f) { frame ->
                    check(listOf(0 to 0, 54 to 95, 111 to 95, 319 to 199).all { (x, y) ->
                        frame.getColor(x, y) == 0xff121212.toInt()
                    }) { "The reveal left outgoing pixels on screen" }
                }
            }
        } finally {
            sources.forEach(Shader::close)
        }
    }
}

private fun verifyCoverEdgeMatte() {
    val size = COVER_SAMPLE_SIZE
    val background = 0xff9bbcd6.toInt()
    val subject = 0xff842e3c.toInt()
    val source = IntArray(size * size) { index ->
        val x = index % size
        val y = index / size
        if ((x < 32 && y in 45..61) || (x in 2..4 && y in 75..78)) subject else background
    }
    val field = CoverColorField(source)
    val profile = coverBackdropProfile(source)
    val feather = coverDetailMask(source, field, profile)
    val matte = coverEdgeMatte(source, field, profile)
    fun pixel(x: Int, y: Int) = matte.mask[y * size + x]
    fun alpha(x: Int, y: Int) = (pixel(x, y) ushr 16) and 255
    val subjectFeather = feather[50 * size + 3] and 255
    check(alpha(0, 50) == 0 && alpha(3, 50) in (subjectFeather + 8)..(subjectFeather + 34)) {
        "A connected subject must gain opacity while keeping the broad feather"
    }
    val fleckFeather = feather[76 * size + 3] and 255
    check(alpha(3, 76) - fleckFeather < alpha(3, 50) - subjectFeather) {
        "An isolated edge fleck was treated as part of the subject"
    }
    check(alpha(3, 67) < (feather[67 * size + 3] and 255) && alpha(20, 67) == 255) {
        "The matte removed more than the perimeter backdrop"
    }
    check(matte.mask.indices.all { index ->
        val baseline = feather[index] and 255
        if (baseline == 0 || baseline == 255) (matte.mask[index] ushr 16 and 255) == baseline else true
    }) { "Matting replaced part of the stable artwork or revealed pixels outside the feather" }
    check(((pixel(1, 65) ushr 8) and 255) <= 8) { "A clean matte edge gained artificial material" }

    val strongGround = 0xffb1cfe0.toInt()
    val peppered = IntArray(size * size) { index ->
        if (index % size < 8 && index / size % 8 < 4) subject else strongGround
    }
    val groundMask = BooleanArray(peppered.size) { peppered[it] == strongGround }
    val before = CoverColorField(peppered).color(size - 1, size + 64)
    val after = CoverColorField(peppered, groundMask).color(size - 1, size + 64)
    check(abs((after and 255) - (strongGround and 255)) < abs((before and 255) - (strongGround and 255))) {
        "Cover artwork polluted the background boundary despite reliable backdrop samples"
    }
}

private fun verifyCoverMaterial() {
    val neutral = 0xff808080.toInt()
    val size = COVER_SAMPLE_SIZE
    val colors = IntArray(size * size) { index ->
        val x = index % size
        val y = index / size
        if (x in 34..93 && y in 34..93 && (x / 6) % 2 == 0) -1 else neutral
    }
    check(extractCoverMaterial(colors).all { it == neutral }) {
        "The material tile contains lettering from the center of the artwork"
    }
    val background = IntArray(size * size) { index ->
        val grain = 113 + ((index % size * 73 xor index / size * 151) % 29)
        (0xff shl 24) or (grain shl 16) or (grain shl 8) or grain
    }
    val detail = extractCoverMaterial(background).map { it and 255 }
    check(detail.count { it <= 122 } > 200 && detail.count { it >= 134 } > 200) {
        "Background texture extraction flattened the source material"
    }
    val upperGrain = IntArray(size * size) { index -> if (index / size < 32) background[index] else neutral }
    val swatches = extractCoverMaterial(upperGrain)
    fun containsGrain(direction: Int) = (0 until MATERIAL_ROWS * MATERIAL_TILE).any { y ->
        (0 until MATERIAL_TILE).any { x ->
            swatches[y * MATERIAL_COLUMNS * MATERIAL_TILE + direction * MATERIAL_TILE + x] != neutral
        }
    }
    check(containsGrain(6) && containsGrain(5) && !containsGrain(2) && !containsGrain(1)) {
        "Background above the cover was copied to the opposite direction"
    }
    val scene = IntArray(size * size) { index ->
        (0xff shl 24) or (index % size * 2 shl 16) or (index / size * 2 shl 8) or 60
    }
    val material = IntArray(size * size) { index ->
        val delta = ((index % size * 13 xor index / size * 37) % 48)
        (0xff shl 24) or ((80 + delta * 2) shl 16) or ((90 + delta) shl 8) or (40 + delta)
    }
    val sceneProfile = coverBackdropProfile(scene)
    check(sceneProfile.groundWeight == 0f && sceneProfile.textureGain < .2f)
    check(coverBackdropProfile(material).textureGain > .75f)
}

private fun verifyImmersiveInk() {
    val white = -1
    val black = 0xff000000.toInt()
    val light = 0xffbdd7e6.toInt()
    val dark = 0xff4b302a.toInt()
    val accent = 0xffda8150.toInt()
    val lightColors = IntArray(80) { if (it == 0) white else light }
    val darkColors = IntArray(80) { dark }
    val families = immersiveInkFamilies(accent, darkColors)
    fun contrast(a: Int, b: Int) = inkContrast(inkLuminance(a), inkLuminance(b))
    check(immersivePagePalette(listOf(lightColors, intArrayOf(0xffd3e2ee.toInt()))).let {
        it.ink.primary == black && it.backdropTone == null
    })
    check(immersivePagePalette(listOf(darkColors, intArrayOf(0xff43332d.toInt()))).let {
        it.ink.primary == white && it.backdropTone == null
    })
    for ((colors, base) in listOf(lightColors to light, darkColors to dark)) {
        val palette = immersivePagePalette(listOf(colors), families)
        val ink = palette.ink
        check(palette.backdropTone == null && contrast(ink.primary, base) >= 4.5 && contrast(ink.secondary, base) >= 4.5)
        check(OklabColor.fromRgb(ink.primary).chroma > .02)
        check(contrast(ink.bubbleText, ink.bubble) >= 7.0)
        check(contrast(ink.primary, ink.rail) >= 2.7 && contrast(ink.rail, base) >= 1.44)
        check(contrast(ink.spectrumRail, base) >= 1.63)
    }
    val grayFamilies = immersiveInkFamilies(white, intArrayOf(white, 0xffcccccc.toInt()))
    val grayCover = immersivePagePalette(listOf(intArrayOf(white, 0xffcccccc.toInt())), grayFamilies)
    check(OklabColor.fromRgb(grayCover.ink.primary).chroma >= .024 && grayCover.backdropTone == null)
    check(contrast(grayCover.ink.primary, 0xffcccccc.toInt()) >= 4.5)
    val middle = intArrayOf(0xff777777.toInt())
    val middleInk = immersivePagePalette(listOf(middle)).ink
    check(middleInk.primary == black && contrast(middleInk.primary, middleInk.rail) >= 2.7 &&
        contrast(middleInk.rail, middle.single()) >= 1.44)
    val smokyLilac = 0xff88899f.toInt()
    val icyBlue = 0xffc9e7ef.toInt()
    val rails = immersivePagePalette(listOf(intArrayOf(smokyLilac), intArrayOf(icyBlue)), grayFamilies,
        railBackdrop = intArrayOf(icyBlue)).ink
    check(contrast(rails.rail, icyBlue) >= 1.44 && contrast(rails.primary, rails.rail) >= 3.4) {
        "The empty rail should use the limits of its local backdrop rather than the darker lyric pane"
    }
    val medium = immersivePagePalette(listOf(middle), families)
    val mediumInk = medium.ink
    check(contrast(mediumInk.primary, middle.single()) >= 4.5 && medium.backdropTone == null)
    check(mediumInk.primary != black && mediumInk.primary != white) { "An eligible chromatic ink was ignored" }

    val orange = 0xffb8753e.toInt()
    val warm = immersivePagePalette(listOf(intArrayOf(orange), darkColors), families)
    val shade = checkNotNull(warm.backdropTone)
    check(OklabColor.fromRgb(warm.ink.primary).chroma >= .024 && shade.darken && shade.color(dark) == dark) {
        "Warm mixed backdrop selected ${OklabColor.fromRgb(warm.ink.primary)} with $shade"
    }
    check(contrast(warm.ink.primary, shade.color(orange)) >= 4.5 && contrast(warm.ink.primary, dark) >= 4.5)
    val bright = immersivePagePalette(listOf(intArrayOf(white), darkColors))
    val lift = checkNotNull(bright.backdropTone)
    check(bright.ink.primary == black && !lift.darken && lift.color(white) == white)
    check(contrast(bright.ink.primary, lift.color(dark)) >= 4.5)
    val wood = 0xff503026.toInt()
    val liftedWood = lift.color(wood)
    check(abs(inkLuminance(liftedWood) - lift.luminance(inkLuminance(wood))) < .003)
    check(component(liftedWood, 16) - component(liftedWood, 0) >= component(wood, 16) - component(wood, 0)) {
        "Lifting a warm shadow to support text washed out the brown hue"
    }
    val mixedGrays = listOf(intArrayOf(0xff282828.toInt()), intArrayOf(0xff707070.toInt()))
    val alternatives = immersiveInkFamilies(0xff4553ae.toInt(), intArrayOf(0xffaaaaaa.toInt()))
    val coverHueOnly = immersivePagePalette(mixedGrays, alternatives.take(1), adjustBackdrop = false)
    val coordinated = immersivePagePalette(mixedGrays, alternatives, adjustBackdrop = false)
    check(OklabColor.fromRgb(coverHueOnly.ink.primary).chroma < .024)
    check(OklabColor.fromRgb(coordinated.ink.primary).chroma >= .024 && coordinated.backdropTone == null)
    check(mixedGrays.all { contrast(coordinated.ink.primary, it.single()) >= 4.5 })
    check(blendImmersiveColors(listOf(intArrayOf(black), intArrayOf(white)), listOf(.75f, .25f)).single() ==
        0xff404040.toInt())

    val image = BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB)
    for (y in 0..127) for (x in 0..127) image.setRGB(x, y, if (x < 64) black else white)
    val cover = prepareImmersiveCover(image.toComposeImageBitmap()) {}
    ImmersiveCoverRenderer.makeEffect().use { effect ->
        val sample = ImmersiveBackdropSamples.render(effect, cover, 960f, 560f, ComposeRect(220f, 56f, 650f, 486f))
        val left = sample.colors(ComposeRect(270f, 170f, 380f, 400f))
        val right = sample.colors(ComposeRect(485f, 170f, 590f, 400f))
        check(immersivePagePalette(listOf(left)).ink.primary == white)
        check(immersivePagePalette(listOf(right)).ink.primary == black)
        val tone = checkNotNull(immersivePagePalette(listOf(left, right)).backdropTone)
        ImmersiveCoverRenderer(effect, cover).use { renderer ->
            Surface.makeRasterN32Premul(960, 560).use { surface ->
                renderer.draw(surface.canvas, 960f, 560f, Rect.makeXYWH(220f, 56f, 430f, 430f), tone)
                val result = Bitmap()
                result.use {
                    check(it.allocPixels(surface.imageInfo) && surface.readPixels(it, 0, 0))
                    check(it.getColor(330, 250) == black && it.getColor(540, 250) == white) {
                        "Background correction modified opaque artwork pixels"
                    }
                    val foreground = if (tone.darken) white else black
                    check(contrast(foreground, it.getColor(20, 250)) >= 4.5 &&
                        contrast(foreground, it.getColor(930, 250)) >= 4.5)
                }
            }
        }
    }

    ImmersiveCoverRenderer.makeEffect().use { effect ->
        val flat = BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB).apply {
            setRGB(0, 0, 128, 128, IntArray(128 * 128) { wood }, 0, 128)
        }
        val backdrop = prepareImmersiveCover(flat.toComposeImageBitmap()) {}
        val rendered = ImmersiveBackdropSamples.render(effect, backdrop, 640f, 400f,
            ComposeRect(80f, 60f, 240f, 220f), lift).colors(ComposeRect(400f, 200f, 560f, 300f))
        check(rendered.all { contrast(black, it) >= 4.5 && abs(inkLuminance(it) - lift.luminance(inkLuminance(wood))) < .003 &&
            colorDifferenceForTone(it, liftedWood) <= 1 }) {
            "The rasterized shadow lift disagreed with the sampled contrast"
        }
        val text = ComposeRect(390f, 242f, 560f, 335f)
        val localized = ImmersiveBackdropSamples.render(effect, backdrop, 640f, 400f,
            ComposeRect(80f, 60f, 240f, 220f), lift, textRegions = listOf(text))
        check(localized.colors(text).all { contrast(black, it) >= 4.48 }) {
            "Restricting the correction left the text region without contrast"
        }
        val empty = ComposeRect(400f, 12f, 560f, 64f)
        check(localized.colors(empty).all { colorDifferenceForTone(it, wood) <= 1 }) {
            "The text correction replaced the cover's shadow in an empty part of the page"
        }
        ImmersiveCoverRenderer(effect, backdrop).use { renderer ->
            Surface.makeRasterN32Premul(640, 400).use { surface ->
                fun sample(mask: ImmersiveToneMask): Double {
                    renderer.draw(surface.canvas, 640f, 400f, Rect.makeXYWH(80f, 60f, 160f, 160f), lift,
                        regionBlend = mask)
                    return surface.makeImageSnapshot().use { image ->
                        Bitmap.makeFromImage(image).use { inkLuminance(it.getColor(480, 285)) }
                    }
                }
                val shown = listOf(text)
                val hidden = emptyList<ComposeRect>()
                val start = sample(ImmersiveToneMask(shown))
                val middle = sample(ImmersiveToneMask(shown, hidden, .5f))
                val end = sample(ImmersiveToneMask(hidden))
                check(start > middle && middle > end && abs(middle - (start + end) / 2) < .003) {
                    "The lyric correction should fade smoothly from its current strength"
                }
                check(abs(middle - sample(ImmersiveToneMask(hidden, shown, .5f))) < .003) {
                    "Reversing the lyric toggle changed the correction mid-transition"
                }
            }
        }
    }
}

private fun colorDifferenceForTone(a: Int, b: Int): Int =
    (0..16 step 8).maxOf { abs(component(a, it) - component(b, it)) }

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyImmersiveTransition() {
    fun flat(color: Int) = BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB).apply {
        setRGB(0, 0, 128, 128, IntArray(128 * 128) { color }, 0, 128)
    }.toComposeImageBitmap()

    ImmersiveCoverRenderer.makeEffect().use { effect ->
        fun artwork(color: Int) = ImmersiveArtwork(effect, prepareImmersiveCover(flat(color)) {}, color)
        val black = artwork(0xff000000.toInt())
        val white = artwork(-1)
        val gray = artwork(0xff585858.toInt())
        val target = mutableStateOf(black)
        val style = AmllPlayerStyle(320f, 240f)
        val hiddenLyrics = mutableStateOf(false)
        val split = BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB).apply {
            setRGB(0, 0, 128, 128, IntArray(128 * 128) { if (it / 128 < 64) -1 else 0xff302317.toInt() }, 0, 128)
        }
        val mixedBackdrop = ImmersiveArtwork(effect, prepareImmersiveCover(split.toComposeImageBitmap()) {}, -1)
        var paletteNow: ImmersivePlayerPalette? = null
        var maxLayers = 0
        val scene = ImageComposeScene(width = 320, height = 240) {
            val layers = rememberImmersiveArtworkLayers(target.value, false)
            val palette = rememberImmersivePlayerPalette(layers, style, 42f, false)
            SideEffect {
                paletteNow = palette
                maxLayers = maxOf(maxLayers, layers.size)
            }
            ImmersivePlayerBackground(layers, style.cover(hiddenLyrics.value), palette.tones,
                palette.toneMask(if (hiddenLyrics.value) 0f else 1f))
        }
        try {
            fun channel(ms: Long): Int = scene.render(1_000_000L * ms).use { image ->
                Bitmap.makeFromImage(image).use { it.getColor(300, 70) and 255 }
            }
            check(channel(0) == 0)
            target.value = white
            channel(16)
            channel(32)
            val intermediate = channel(260)
            check(intermediate in 15..240) { "Opposite-polarity artwork switched without a crossfade ($intermediate)" }
            val inBetween = checkNotNull(paletteNow)
            val background = 0xff000000.toInt() or (intermediate shl 16) or (intermediate shl 8) or intermediate
            check(inBetween.tones.all { it == null } && inkContrast(inkLuminance(inBetween.ink.primary),
                inkLuminance(background)) >= 4.5)
            target.value = gray
            val retargeted = channel(276)
            check(abs(intermediate - retargeted) <= 32) { "Rapid track change discarded the displayed mix" }
            for (time in 292L..884L step 16) channel(time)
            check(channel(900) == 88)
            check(maxLayers == 2) { "An interrupted crossfade stacked $maxLayers full-page cover shaders" }

            target.value = mixedBackdrop
            channel(932)
            channel(948)
            val mixedFade = channel(1160)
            val fadeTone = checkNotNull(checkNotNull(paletteNow).tones.last())
            channel(1450)
            val mixedFinal = channel(1480)
            check(checkNotNull(paletteNow).tones.single() == fadeTone) { "Backdrop tone shifted mid-crossfade" }
            check(mixedFade in minOf(88, mixedFinal)..maxOf(88, mixedFinal)) { "Backdrop flashed during the crossfade" }
            val withLyrics = paletteNow
            hiddenLyrics.value = true
            channel(1500)
            check(paletteNow == withLyrics) { "Moving the cover to hide lyrics changed the page ink or its tone" }
        } finally {
            scene.close()
        }
    }
}

private fun verifyImmersiveRendering() {
    // Features narrower than a synthesis sample should still use the original image.
    val source = BufferedImage(384, 384, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until source.height) for (x in 0 until source.width) {
        val color = when {
            x in 77..306 && y in 80..303 -> if (x % 2 == 1) 0xff101010.toInt() else 0xfff0f0f0.toInt()
            else -> 0xff8f8f8f.toInt()
        }
        source.setRGB(x, y, color)
    }
    val cover = prepareImmersiveCover(source.toComposeImageBitmap()) {}
    verifyImmersiveRevealTextures(cover)
    ImmersiveCoverRenderer.makeEffect().use { effect ->
        ImmersiveCoverRenderer(effect, cover).use { renderer ->
            for ((width, height) in listOf(960 to 560, 560 to 960)) {
                Surface.makeRasterN32Premul(width, height).use { surface ->
                    val x = if (width > height) 40 else 60
                    val y = if (width > height) 67 else 100
                    val anchor = Rect.makeXYWH(x.toFloat(), y.toFloat(), 384f, 384f)
                    renderer.draw(surface.canvas, width.toFloat(), height.toFloat(), anchor)
                    Bitmap().use { result ->
                        check(result.allocPixels(surface.imageInfo))
                        check(surface.readPixels(result, 0, 0))
                        val core = result.getColor(x + 191, y + 192)
                        val next = result.getColor(x + 192, y + 192)
                        check(core == 0xff101010.toInt() && next == 0xfff0f0f0.toInt()) {
                            "The original crop lost high-resolution detail"
                        }
                        val inside = result.getColor(x + 383, y + 192)
                        val outside = result.getColor(x + 384, y + 192)
                        check(abs((inside and 255) - (outside and 255)) <= 3)
                        val toneRow = y + 40
                        for (column in x + 370..x + 400) {
                            val a = result.getColor(column - 1, toneRow) and 255
                            val b = result.getColor(column, toneRow) and 255
                            check(abs(a - b) <= 3) { "Brightness jumps at the artwork boundary" }
                        }
                        val corner = result.getColor(width - 1, height - 1)
                        check(corner == 0xff8f8f8f.toInt()) { "The distant field changed uniform edge brightness" }
                    }
                }
            }
        }
    }
}

private fun verifyRectangularImmersiveCovers() {
    val orange = 0xffe56a24.toInt()
    val teal = 0xff2d91aa.toInt()
    fun prepare(portrait: Boolean): ImmersiveCover {
        val image = BufferedImage(if (portrait) 120 else 240, if (portrait) 240 else 120, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until image.height) for (x in 0 until image.width) {
            val along = if (portrait) y else x
            val across = if (portrait) x else y
            val color = when {
                across in 40..79 && along in 37..53 -> orange
                across in 40..79 && along in 186..202 -> teal
                else -> 0xff282433.toInt()
            }
            image.setRGB(x, y, color)
        }
        return prepareImmersiveCover(image.toComposeImageBitmap()) {}
    }
    val portrait = prepare(true)
    val landscape = prepare(false)
    val viewport = 320f
    val anchor = Rect.makeXYWH(40f, 40f, 240f, 240f)
    ImmersiveCoverRenderer.makeEffect().use { effect ->
        val (outgoing, incoming) = rasterizeImmersiveReveal(effect, portrait, landscape,
            viewport, viewport, anchor, null, null) {}
        for ((cover, texture, isPortrait) in listOf(Triple(portrait, outgoing, true), Triple(landscape, incoming, false))) {
            val first = if (isPortrait) 160 to 85 else 85 to 160
            val last = if (isPortrait) 160 to 235 else 235 to 160
            val beside = if (isPortrait) 189 to 85 else 85 to 189
            fun verify(bitmap: Bitmap) {
                check(bitmap.getColor(first.first, first.second) == orange)
                check(bitmap.getColor(last.first, last.second) == teal)
                check(bitmap.getColor(beside.first, beside.second) != orange) {
                    "The artwork was stretched along the short side"
                }
            }
            ImmersiveCoverRenderer(effect, cover).use { renderer ->
                Surface.makeRasterN32Premul(viewport.toInt(), viewport.toInt()).use { surface ->
                    renderer.draw(surface.canvas, viewport, viewport, anchor)
                    surface.makeImageSnapshot().use { image -> Bitmap.makeFromImage(image).use(::verify) }
                }
            }
            checkNotNull(texture).asSkiaBitmap().let(::verify)
        }
    }
}

private fun verifyImmersiveRevealTextures(cover: ImmersiveCover) {
    val width = 3840f
    val height = 2160f
    val anchor = Rect.makeXYWH(180f, 240f, 1200f, 1200f)
    var rasterPasses = 0
    val (first, second) = ImmersiveCoverRenderer.makeEffect().use { effect ->
        rasterizeImmersiveReveal(effect, cover, null, width, height, anchor, null, null) { rasterPasses++ }
    }
    val plate = checkNotNull(first)
    check(second == null && rasterPasses == 1)
    check(plate.width == 960 && plate.height == 540) { "A 4K mix exceeded the bounded texture size" }
    withRevealRenderer { renderer ->
        immersiveRevealTextureShader(plate, width, height).use { artwork ->
            Surface.makeRasterN32Premul(960, 540).use { surface ->
                surface.canvas.scale(.25f, .25f)
                for (step in 0..12) {
                    val amount = step / 12f
                    renderer.draw(surface.canvas, width, height, amount,
                        artwork, artwork)
                }
                surface.makeImageSnapshot().use { image ->
                    Bitmap.makeFromImage(image).use { bitmap ->
                        check(bitmap.getColor(959, 539) == 0xff8f8f8f.toInt()) {
                            "The cached texture did not map to the full viewport"
                        }
                    }
                }
            }
        }
    }
    check(rasterPasses == 1) { "Drawing the mix should reuse the prepared texture" }
}

private inline fun withRevealRenderer(verify: (ImmersiveRevealRenderer) -> Unit) {
    ImmersiveRevealRenderer.makeEffect().use { effect -> ImmersiveRevealRenderer(effect).use(verify) }
}
