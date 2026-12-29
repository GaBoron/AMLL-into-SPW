package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil

internal val collectionRose = Color(0xffb15588)
private val wine = Color(0xff872958)
private val petal = Color(0xffcd4d95)

internal val collectionMascot = PlayerRenderResource {
    val bytes = checkNotNull(PlayerStage::class.java.getResourceAsStream("/player/collection.webp"))
        .use { it.readBytes() }
    org.jetbrains.skia.Image.makeFromEncoded(bytes).use { it.toComposeImageBitmap() }
}

@Composable
internal fun CollectionPaper() {
    Canvas(Modifier.fillMaxSize()) {
        drawRect(Color.White)
        val step = (size.height * .094f).coerceAtLeast(32f)
        val pitch = step * 1.1547f
        val grid = Color(0xffeef0f1)
        for (row in -1..ceil(size.height / step).toInt()) {
            val y = step * (row + .42f)
            for (column in -1..ceil(size.width / pitch).toInt()) {
                val x = (column + (row and 1) * .5f) * pitch
                val origin = Offset(x, y)
                for (direction in -1..1) {
                    val edge = if (direction == 0) Offset(pitch, 0f) else Offset(direction * pitch / 2, step)
                    drawLine(grid, origin + edge * .04f, origin + edge * .96f, step * .032f)
                }
            }
        }
        drawRect(Brush.radialGradient(listOf(Color.Transparent, Color.White.copy(.85f)), radius = size.maxDimension * .62f))
    }
}

// Vertices use fractions of the spread so the cutout and the type stay registered on resize.
private fun DrawScope.facet(vararg points: Float) = Path().apply {
    moveTo(points[0] * size.width, points[1] * size.height)
    for (i in 2 until points.size step 2) lineTo(points[i] * size.width, points[i + 1] * size.height)
    close()
}

internal fun DrawScope.drawCollectionArt(art: ImageBitmap?) {
    val w = size.width
    val h = size.height
    val silhouette = facet(.56f, 0f, 1f, 0f, 1f, 1f, .48f, 1f,
        .39f, .69f, .4f, .59f, .466f, .315f)
    clipPath(silhouette) {
        drawRect(Brush.linearGradient(listOf(wine, Color(0xff281728), petal)))
        if (art != null) {
            val scale = maxOf(w * .61f / art.width, h / art.height)
            val width = ceil(art.width * scale).toInt()
            val height = ceil(art.height * scale).toInt()
            drawImage(art, dstOffset = androidx.compose.ui.unit.IntOffset(
                (w * .39f - (width - w * .61f) * .24f).toInt(), ((h - height) * .46f).toInt()),
                dstSize = IntSize(width, height), filterQuality = FilterQuality.Medium)
            drawRect(wine.copy(.10f))
        } else {
            for (i in 0..11) {
                drawCircle(Color.White.copy(.12f), h * (.15f + i * .033f), Offset(w * .69f, h * .49f),
                    style = Stroke(h * .003f))
            }
        }
    }
}

@Composable
internal fun CollectionTrim(spectrum: PlayerSpectrumMotion?) {
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        fun satin(top: Float, bottom: Float) = Brush.verticalGradient(
            listOf(petal, Color(0xffdaa9c6)), h * top, h * bottom)
        drawPath(facet(.37f, 0f, .574f, 0f, .487f, .266f, .457f, .266f), satin(0f, .27f))
        drawPath(facet(.386f, .314f, .47f, .314f, .422f, .46f, .38f, .334f), satin(.31f, .46f))
        drawPath(facet(.392f, .506f, .412f, .444f, .421f, .474f, .41f, .506f), petal)
        drawPath(facet(.4f, 1f, .47f, .8f, .56f, 1f),
            Brush.verticalGradient(listOf(Color(0x00ffbbdd), petal), h * .8f, h))
        drawPath(facet(.765f, 0f, 1f, 0f, .91f, .286f, .86f, .286f),
            Brush.verticalGradient(listOf(Color(0xcc52203d), Color(0xee983168), Color(0xffe6c9df)), 0f, h * .29f))
        drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.White), w * .63f, w * .81f),
            Offset(w * .63f, h * .436f), Size(w * .37f, h * .163f))
        drawPath(facet(.668f, 1f, .73f, .838f, 1f, .838f, 1f, 1f),
            Brush.linearGradient(listOf(Color(0xffd891b6), Color(0xffa11464), Color(0xff44142e)),
                Offset(w * .68f, h), Offset(w, h * .82f)))
        drawPath(facet(.73f, .838f, .774f, .838f, .83f, 1f, .67f, 1f), Color.White.copy(.15f))
        drawPath(facet(.705f, .81f, .727f, .858f, .711f, .865f), Color.White)
        drawPath(facet(.73f, .87f, .751f, .848f, .736f, .88f), Color.White)
        drawPath(facet(.792f, .87f, .805f, .85f, .812f, .87f), Color.White.copy(.6f))
        repeat(3) { i ->
            val end = w * (.25f - i * .032f)
            drawRect(Brush.horizontalGradient(0f to Color(0xffffdfef), .55f to Color(0xfff4a7d0),
                .56f to wine, 1f to wine, endX = end), Offset(0f, h * (.805f + .018f * i)), Size(end, h * .013f))
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val count = spectrum?.bands ?: 48
        val y = size.height * .933f
        val dx = size.width * .28f / count
        val wave = Path()
        for (sign in listOf(1, -1)) {
            for (i in 0..count) {
                val band = if (sign == 1) i else count - i
                val level = if (band == count) 0f else spectrum?.level(band) ?: 0f
                val x = size.width * .72f + band * dx
                val edge = y + sign * size.height * (.002f + .048f * level.coerceIn(0f, 1f))
                if (sign == 1 && i == 0) wave.moveTo(x, edge) else wave.lineTo(x, edge)
            }
        }
        wave.close()
        drawPath(wave, Color.White)
    }
}
