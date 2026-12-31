package io.github.gaboron.amllspw.verify

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.text.intl.LocaleList
import io.github.gaboron.amllspw.host.LyricClipboard
import io.github.gaboron.amllspw.lyrics.*
import io.github.gaboron.amllspw.ui.LyricSharePopup
import io.github.gaboron.amllspw.ui.LyricsPresentation
import io.github.gaboron.amllspw.ui.layoutShareCard
import io.github.gaboron.amllspw.ui.ShareTemplate
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.DataFlavor
import java.awt.image.BufferedImage

internal fun verifyLyricShare() {
    fun line(text: String, group: Int, duet: Boolean = false, backing: Boolean = false) =
        LyricLine(group * 1000L, group * 1000L + 900, listOf(LyricWord(text, 0, 900)),
            group = group, duet = duet, background = backing)
    val lines = listOf(
        line("风吹过海岸", 0).copy(translationVariants = listOf(
            LyricTranslation("ja", "海辺の風"), LyricTranslation("en", "Coastal wind"))),
        line("回声", 0, backing = true),
        line("你听见了吗", 1, duet = true),
        line("回声", 1, duet = true, backing = true),
        line(" ", 2),
    )
    val song = LyricsPresentation(title = "海边来信", artist = "示例歌手",
        document = LyricDocument(lines, LyricDocument.Origin.TTML))
    val cover = BufferedImage(100, 80, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until cover.height) {
        for (x in 0 until cover.width) cover.setRGB(x, y, 0xff2626 + y * 256)
    }
    val withCover = song.copy(artwork = cover.toComposeImageBitmap(),
        palette = listOf(0xff901011.toInt(), 0xff91352a.toInt()))
    verifyShareSelection(withCover, false)
    verifyShareSelection(withCover, true)
    runBlocking {
        suspend fun render(rows: List<LyricLine>) = layoutShareCard(song, song.document.copy(lines = rows),
            false, "en", LocaleList("en")).bitmap()
        for (template in ShareTemplate.entries) {
            val sample = layoutShareCard(withCover, song.document.copy(lines = lines.take(2)),
                true, "en", LocaleList("en"), template).bitmap()
            val full = layoutShareCard(song, song.document.copy(lines = List(30) { lines[0].copy(group = it) }),
                true, "en", LocaleList("en"), template).bitmap()
            check(full.height > sample.height * 2 && full.width == 1080) { template }
        }
        val clipboard = Clipboard("share test")
        LyricClipboard.copyImage(render(lines.take(4)), clipboard)
        val image = clipboard.getData(DataFlavor.imageFlavor) as BufferedImage
        fun BufferedImage.ink(x: IntRange) = (240 until height - 140).filter { y ->
            x.any { (getRGB(it, y) and 255) > 200 }
        }
        val left = image.ink(40..340)
        val right = image.ink(740..1040)
        check(left.isNotEmpty() && right.isNotEmpty() && left.last() < right.first())
        val lead = render(listOf(lines[0])).toAwtImage().ink(40..340)
        val backing = render(listOf(lines[1])).toAwtImage().ink(40..340)
        check(backing.isNotEmpty() && backing.size < lead.size)
        val duet = render(listOf(lines[2])).toAwtImage()
        check(duet.ink(40..340).isEmpty() && duet.ink(740..1040).isNotEmpty())
    }
    println("Lyric sharing: checkbox selection, translations, vocal layout and image clipboard passed")
}

@OptIn(ExperimentalComposeUiApi::class)
private fun verifyShareSelection(song: LyricsPresentation, narrow: Boolean) {
    val texts = mutableListOf<String>()
    var image: ImageBitmap? = null
    val scene = ImageComposeScene(width = if (narrow) 360 else 864, height = 624) {
        LyricSharePopup(song, "en", {}, { texts.add(it) }, { image = it })
    }
    try {
        var time = 0L
        val previews = mutableListOf<List<Int>>()
        val listFrames = mutableListOf<List<Int>>()
        val borders = mutableListOf<Int>()
        var sampling = false
        fun frame() {
            scene.render(time.also { time += 16_666_667L }).use { rendered ->
                if (sampling) Bitmap.makeFromImage(rendered).use { pixels ->
                    if (!narrow) listFrames.add((165..212).map { y -> pixels.getColor(42, y) })
                    val right = if (narrow) 332 else 836
                    val border = (70..310).firstOrNull { y ->
                        (right - 3..right).any { x ->
                            (y until y + 14).all { pixels.getColor(x, it) == java.awt.Color.WHITE.rgb }
                        }
                    }
                    if (border != null) borders.add(border)
                    val left = if (narrow) 70 else 490
                    previews.add((210..390 step 15).flatMap { y ->
                        (left..left + 140 step 10).map { x -> pixels.getColor(x, y) }
                    })
                }
            }
        }
        fun click(x: Int, y: Int, shift: Boolean = false, ctrl: Boolean = false) {
            val keys = PointerKeyboardModifiers(isShiftPressed = shift, isCtrlPressed = ctrl)
            val point = Offset(x + 12f, y + 12f)
            scene.sendPointerEvent(PointerEventType.Press, point, timeMillis = time / 1_000_000,
                buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary, keyboardModifiers = keys)
            frame()
            scene.sendPointerEvent(PointerEventType.Release, point, timeMillis = time / 1_000_000,
                buttons = PointerButtons(), button = PointerButton.Primary, keyboardModifiers = keys)
            frame()
            frame()
        }
        frame()
        click(80, 562)
        check(texts.isEmpty())
        click(42, 222)
        click(42, 140, shift = true)
        click(42, 180, ctrl = true)
        click(80, 562)
        check(texts.single() == "风吹过海岸\n你听见了吗") { texts }
        click(42, 222, shift = true, ctrl = true)
        click(80, 562)
        check(texts.last() == "风吹过海岸\n回声\n你听见了吗") { texts }
        click(50, 86)
        click(if (narrow) 260 else 365, 86)
        click(80, 562)
        check(texts.last() == "风吹过海岸\nCoastal wind\n回声\n你听见了吗\n回声") { texts }
        if (narrow) click(230, 34)
        fun copyCard(): BufferedImage {
            image = null
            val deadline = System.nanoTime() + 5_000_000_000L
            while (image == null && System.nanoTime() < deadline) {
                Thread.sleep(15)
                frame()
                if (image == null) click(if (narrow) 240 else 620, 562)
            }
            return checkNotNull(image).toAwtImage()
        }
        val card = copyCard()
        check(card.getRGB(120, 120) and 0xff0000 == 0xff0000) { "Missing cover in the copied card" }
        fun whiteInk(columns: IntRange) = (card.height - 110 until card.height - 60).sumOf { y ->
            columns.count { x -> card.getRGB(x, y) == java.awt.Color.WHITE.rgb }
        }
        check(whiteInk(64..95) > 300 && whiteInk(368..419) > 300) { "Missing monochrome footer marks" }
        if (!narrow) {
            fun verifyReflow(x: Int, y: Int) {
                previews.clear()
                sampling = true
                frame()
                click(x, y)
                repeat(32) {
                    Thread.sleep(5)
                    frame()
                }
                sampling = false
                check(previews.distinct().size >= 5 && previews.takeLast(3).distinct().size == 1) {
                    "Preview failed to reflow smoothly at $x, $y"
                }
            }
            verifyReflow(365, 86)
            check(listFrames.distinct().size >= 5) { "Translation collapsed without moving the next row" }
            verifyReflow(42, 180)
            verifyReflow(42, 180)
            verifyReflow(365, 86)
            previews.clear()
        }
        repeat(15) { frame() }
        borders.clear()
        val pickerX = if (narrow) 294 else 796
        sampling = true
        frame()
        click(pickerX, 162)
        check(previews.first() == previews[2]) { "Preview disappeared while switching templates" }
        click(pickerX, 230)
        image = null
        click(if (narrow) 240 else 620, 562)
        val ticket = image?.toAwtImage() ?: copyCard()
        repeat(23) { frame() }
        sampling = false
        check(previews.distinct().size >= 5 && previews.takeLast(3).distinct().size == 1) {
            "Expected intermediate preview frames followed by a stable image"
        }
        check(borders.distinct().size >= 5 && borders.last() - borders.first() > 110) {
            "Selection border did not travel across templates: $borders"
        }
        val expected = runBlocking {
            layoutShareCard(song, song.document.copy(lines = song.document.lines.take(4)),
                true, "en", LocaleList("en"), ShareTemplate.TICKET).bitmap().toAwtImage()
        }
        check(ticket.width == expected.width && ticket.height == expected.height)
        check((0 until ticket.height step 5).all { y ->
            (0 until ticket.width step 5).all { x -> ticket.getRGB(x, y) == expected.getRGB(x, y) }
        }) { "Template switch did not preserve selected lyrics and translations" }
        if (narrow) click(230, 34)
        click(50, 86)
        click(80, 562)
        check(texts.size == 3)
        image = null
        click(if (narrow) 240 else 620, 562)
        check(image == null) { "Copied stale preview after clearing the selection" }
    } finally {
        scene.close()
    }
}
