package io.github.gaboron.amllspw.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal typealias CollectionQueueContent = @Composable (PlayerQueue?, Boolean, (String) -> Unit) -> Unit
internal typealias CollectionQueueSource = @Composable (CollectionQueueContent) -> Unit

internal class CollectionLayout(style: AmllPlayerStyle, visible: Float) : StageDock(style) {
    override val titleSize = minOf(h * .044f, w * .026f).coerceAtLeast(14f)
    override val lyricSize = minOf(h * .046f, w * .031f).coerceAtLeast(14f)
    override val lyrics = Rect(w * .035f - style.lyricDrawingPadding, h * .335f, w * .39f,
        minOf(h * .79f, keys.top - 6f))
    override val focus = .46f
    override val lyricAlpha = visible
    override val cover = Rect(w * .4f, 0f, w, keys.top.coerceAtLeast(1f))
    private val header = Rect(w * .68f, h * .436f, w * .99f, h * .599f)

    @Composable
    override fun Header(info: @Composable () -> Unit) {
        Box(header.frame(), contentAlignment = Alignment.CenterEnd) { info() }
    }

    @Composable
    fun NowPlaying(title: String, artist: String, menu: @Composable () -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 6.dp), horizontalAlignment = Alignment.End) {
                Label(title, titleSize, collectionRose, Modifier.basicMarquee(), FontWeight.Medium)
                Label(artist, maxOf(11f, titleSize * .46f), Color.DarkGray)
            }
            menu()
        }
    }

    @Composable
    fun Index(song: LyricsPresentation, source: CollectionQueueSource?, opacity: Float) {
        val content: CollectionQueueContent = { queue, actual, play ->
            val entries = queue?.entries(actual).orEmpty()
            val current = remember(entries, queue?.current) {
                entries.indexOfFirst { it.id == queue?.current }
            }
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = opacity }) {
                Spacer(Modifier.offset(y = (keys.top - 7f).dp).fillMaxWidth()
                    .height((h - keys.top + 7f).dp).drawBehind {
                        val plate = Path().apply {
                            lineTo(size.width * .665f, 0f)
                            lineTo(size.width * .717f, size.height)
                            lineTo(0f, size.height)
                            close()
                        }
                        drawPath(plate, Brush.horizontalGradient(
                            .29f to Color.Transparent, .38f to Color(0xfaffffff)))
                    })
                Masthead(song, current)
                if (lyricAlpha < 1f) {
                    val tracks = entries.ifEmpty { listOf(PlayerQueueEntry("", song.title.ifBlank { "尚未播放" }, song.artist)) }
                    val panel = Rect(w * .03f, lyrics.top + h * .012f, w * .37f, lyrics.bottom)
                    Box(panel.frame().graphicsLayer { alpha = 1f - lyricAlpha }) {
                        TrackList(tracks, if (entries.isEmpty()) 0 else current, panel, play)
                    }
                }
            }
        }
        if (source == null) content(null, false) {} else source(content)
    }

    @Composable
    private fun Masthead(song: LyricsPresentation, current: Int) {
        val number = if (current < 0) "—" else (current + 1).toString().padStart(2, '0')
        val em = minOf(w * .045f, h * .077f)
        val numeralSize = em * (2f / number.length).coerceAtMost(1f)
        val outline = TextStyle(fontFamily = FontFamily.Serif, fontSize = (numeralSize * 4.7f).sp,
            color = collectionRose.copy(.55f), drawStyle = Stroke(width = 1.1f))
        BasicText(number, Modifier.offset((-numeralSize * .53f).dp, (-numeralSize * 1.24f).dp), style = outline, maxLines = 1)
        Box(Rect(w * .77f, 0f, w, h * .28f).frame(), contentAlignment = Alignment.TopCenter) {
            BasicText(number, Modifier.offset(y = (-numeralSize * 1.13f).dp),
                style = outline.copy(fontFamily = FontFamily.SansSerif, color = Color.White.copy(.35f),
                    fontSize = (numeralSize * 4f).sp), maxLines = 1)
        }
        Column(Rect(w * .036f, h * .12f, w * .366f, h * .318f).frame(), verticalArrangement = Arrangement.Center) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                repeat(4) { i ->
                    Label(if (i % 2 == 0) "▲" else "▼", em * .29f,
                        if (i == 2) collectionRose else Color(0xffdad6db))
                }
            }
            val album = song.album.ifBlank { "AMLL" }
            val stretch = if (album.all { it.code < 128 }) (16f / album.length).coerceIn(1f, 1.8f) else 1f
            BasicText(album, Modifier.fillMaxWidth(1f / stretch).graphicsLayer {
                transformOrigin = TransformOrigin(0f, .5f)
                scaleX = stretch
            }.basicMarquee(), maxLines = 1, softWrap = false,
                style = TextStyle(color = collectionRose, fontSize = (em * .76f).sp, fontWeight = FontWeight.Bold))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label("SOUND COLLECTION", maxOf(9f, em * .22f), collectionRose, weight = FontWeight.Bold)
                Spacer(Modifier.padding(horizontal = 6.dp).weight(1f).height(2.dp).background(collectionRose))
                Label(" SIDE A ", maxOf(9f, em * .22f), Color.White, Modifier.background(collectionRose))
            }
        }
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun TrackList(entries: List<PlayerQueueEntry>, current: Int, panel: Rect, play: (String) -> Unit) {
    val columns = if (panel.width >= 370f && entries.size > 1) 2 else 1
    val rows = minOf((panel.height / 31f).toInt().coerceIn(1, 11), (entries.size + columns - 1) / columns)
    val capacity = columns * rows
    val last = (entries.size - capacity).coerceAtLeast(0)
    var start by remember(current, capacity, last) { mutableIntStateOf((current / capacity * capacity).coerceIn(0, last)) }
    val height = (panel.height / rows).coerceIn(1f, 64f)
    val font = (height * .36f).coerceIn(11f, 22f)
    Row(Modifier.fillMaxSize().clipToBounds().onPointerEvent(PointerEventType.Scroll) { event ->
        val delta = event.changes.first().scrollDelta.y
        if (delta != 0f && last > 0) {
            start = (start + if (delta > 0) 1 else -1).coerceIn(0, last)
            event.changes.forEach { it.consume() }
        }
    }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(columns) { column ->
            Column(Modifier.weight(1f)) {
                repeat(rows) row@ { row ->
                    val index = start + column * rows + row
                    val entry = entries.getOrNull(index) ?: return@row
                    val active = index == current
                    val stripe = if (active) Modifier.background(Brush.horizontalGradient(
                        0f to collectionRose, .82f to collectionRose, 1f to Color.Transparent)) else Modifier
                    Row(Modifier.fillMaxWidth().height(height.dp).padding(vertical = 1.dp).then(stripe)
                        .clickable(enabled = entry.id.isNotEmpty()) { play(entry.id) }
                        .padding(start = 5.dp, end = if (active) (panel.width / columns * .11f).dp else 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Label((index + 1).toString().padStart(2, '0'), font * .95f,
                            if (active) Color.White else collectionRose)
                        Column(Modifier.padding(start = (font * .8f).dp)) {
                            Label(entry.title, font, if (active) Color.White else Color(0xff211a21), weight = FontWeight.Medium)
                            Label(entry.artist, font * .82f, if (active) Color.White else Color.DarkGray)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Label(text: String, size: Float, color: Color, modifier: Modifier = Modifier,
    weight: FontWeight = FontWeight.Normal) {
    BasicText(text, modifier, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
        style = TextStyle(color = color, fontSize = size.sp, fontWeight = weight))
}
