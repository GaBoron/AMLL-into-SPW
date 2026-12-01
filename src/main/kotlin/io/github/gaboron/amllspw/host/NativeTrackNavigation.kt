@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)
package io.github.gaboron.amllspw.host

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.popup.PopupMenuScope
import io.github.gaboron.amllspw.ui.LocalPlayerGlassDark
import java.lang.reflect.Method

/** Adds library destinations to the rebuilt player's instance of the native more menu. */
internal class NativeTrackNavigation(
    private val builder: Method,
    private val artistNames: Method?,
) {
    private val track = builder.parameterTypes.first()
    private val routePrefix = "com.xuncorp.voxzen.ui.navigation.ScreenRoute"
    private val loader = builder.declaringClass.classLoader
    private val navigator = builder.parameterTypes.single { it.name == "com.xuncorp.voxzen.ui.navigation.Navigator" }
    private val collapse = navigator.getMethod("collapsePlayer")
    private val navigate = navigator.getMethod("navigate", load(routePrefix))
    private val artistRoute = load("$routePrefix\$ArtistContent").getConstructor(String::class.java)
    private val albumRoute = load("$routePrefix\$AlbumContent").getConstructor(String::class.java, String::class.java)
    private val album = track.getMethod("getAlbum")
    private val albumArtist = track.getMethod("getAlbumArtist")

    private fun load(name: String) = Class.forName(name, false, loader)

    fun append(menu: PopupMenuScope, current: Any, controller: Any) {
        val artists = (artistNames?.invoke(null, current) as? List<*>).orEmpty()
            .filterIsInstance<String>().filter(String::isNotBlank).distinct()
        val albumTitle = album.invoke(current) as String
        if (artists.size == 1) {
            menu.item(text = { Text("转到歌手页") }, leadingIcon = { TrackDestinationIcon(album = false) },
                onClick = { open(controller, artistRoute.newInstance(artists.single())) })
        } else if (artists.isNotEmpty()) {
            menu.submenu(text = { Text("转到歌手页") }, leadingIcon = { TrackDestinationIcon(album = false) }) {
                for (name in artists) item(text = { Text(name) }, onClick = { open(controller, artistRoute.newInstance(name)) })
            }
        }
        if (albumTitle.isNotBlank()) {
            val performer = albumArtist.invoke(current) as String
            menu.item(text = { Text("转到专辑页") }, leadingIcon = { TrackDestinationIcon(album = true) },
                onClick = { open(controller, albumRoute.newInstance(albumTitle, performer)) })
        }
        if (artists.isNotEmpty() || albumTitle.isNotBlank()) menu.divider()
    }

    private fun open(controller: Any, target: Any) {
        collapse.invoke(controller)
        navigate.invoke(controller, target)
    }
}

@Composable
private fun TrackDestinationIcon(album: Boolean) {
    val color = if (LocalPlayerGlassDark.current) Color.White else Color(0xff202020)
    Canvas(Modifier.size(18.dp)) {
        val unit = size.width
        val stroke = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round)
        if (album) {
            drawCircle(color, unit * .43f, style = stroke)
            drawCircle(color, unit * .10f, style = stroke)
        } else {
            drawCircle(color, unit * .17f, Offset(unit * .5f, unit * .28f), style = stroke)
            drawArc(color, 180f, 180f, false, Offset(unit * .13f, unit * .58f),
                Size(unit * .74f, unit * .59f), style = stroke)
        }
    }
}
