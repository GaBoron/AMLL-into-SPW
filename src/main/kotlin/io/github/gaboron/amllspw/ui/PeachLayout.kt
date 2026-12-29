package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal class PeachLayout(style: AmllPlayerStyle, visible: Float) : StageDock(style) {
    private val edge = w * .02f
    private val diameter = minOf(h * .335f, w * .188f)
    private val cy = minOf(h * .704f, volume.top - diameter / 2 - 4f)
    override val cover = Rect(edge, cy - diameter / 2, edge + diameter, cy + diameter / 2)
    override val titleSize = diameter * .265f
    override val lyricSize = minOf(h * .046f, w * .031f).coerceAtLeast(14f)
    override val lyrics = Rect(w * .52f, h * .095f, w * .965f, keys.top - 8f)
    override val focus = .45f
    override val lyricAlpha = visible

    @Composable
    override fun Header(info: @Composable () -> Unit) {
        val top = minOf(keys.top, volume.top) - 6f
        val wash = Brush.verticalGradient(listOf(Color.Transparent, peachCream.copy(.96f), peachCream))
        Spacer(Rect(0f, top - h * .055f, w, h).frame().background(wash))
        Box(Rect(w * .4f, h * .025f, w * .49f, h * .15f).frame(), contentAlignment = Alignment.TopEnd) {
            info()
        }
    }

    @Composable
    fun Labels(title: String, artist: String, album: String, opacity: Float) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = opacity }) {
            val left = cover.right + diameter * .125f
            val right = if (lyricAlpha > 0f) w * .50f else w * .84f
            Column(Rect(left, cover.top, right, cover.bottom).frame(), verticalArrangement = Arrangement.Center) {
                OutlinedLabel(title, titleSize)
                Spacer(Modifier.height((titleSize * .28f).dp))
                OutlinedLabel(artist, titleSize * .67f)
            }
            if (album.isNotBlank()) {
                BasicText(album, Modifier.offset(edge.dp, (h * .032f).dp).width((w * .36f).dp),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = Color(0xffb65439), fontWeight = FontWeight.SemiBold,
                        fontSize = (h * .024f).coerceAtLeast(11f).sp))
            }
        }
    }
}

@Composable
private fun OutlinedLabel(text: String, em: Float) {
    val stroke = with(LocalDensity.current) { (em * .14f).dp.toPx() }
    val style = TextStyle(color = peachCoral, fontSize = em.sp, fontWeight = FontWeight.Medium)
    Box(Modifier.basicMarquee().padding(horizontal = (em * .09f).dp)) {
        BasicText(text, maxLines = 1, softWrap = false,
            style = style.copy(color = peachCream, drawStyle = Stroke(stroke, join = StrokeJoin.Round)))
        BasicText(text, maxLines = 1, softWrap = false, style = style)
    }
}
