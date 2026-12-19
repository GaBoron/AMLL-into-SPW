// SPDX-License-Identifier: AGPL-3.0-only
// Native adaptation of react-full/AudioQualityTag (4d8e027), SteveXMH and AMLL contributors.
package io.github.gaboron.amllspw.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.gaboron.amllspw.core.NativeCore
import java.nio.file.Path

private object NativeQuality {
    init { NativeCore.load() }
    external fun read(path: String): IntArray
}

internal data class OriginalAudioQuality(val lossless: Boolean, val bits: Int, val hz: Int, val kbps: Long) {
    val label = when {
        lossless && (bits > 16 || hz > 48000) -> "高解析度无损"
        lossless -> "无损"
        kbps > 0 -> "$kbps kbps"
        else -> null
    }
    val detail = listOfNotNull(
        if (lossless && bits > 0) "$bits 位" else null,
        if (hz > 0) "${(hz / 1000.0).toString().removeSuffix(".0")} kHz" else null,
    ).joinToString(" / ")
}

@Composable
internal fun rememberOriginalQuality(audio: Path?): OriginalAudioQuality? {
    var quality by remember(audio) { mutableStateOf<OriginalAudioQuality?>(null) }
    if (audio != null) VisiblePlayerEffect(audio) {
        quality = withContext(Dispatchers.IO) {
            runCatching {
                val header = NativeQuality.read(audio.toAbsolutePath().toString())
                OriginalAudioQuality(header[0] != 0, header[1], header[2], header[3].toLong())
            }.getOrNull()
        }
    }
    return quality
}

@Composable
internal fun OriginalQualityTag(quality: OriginalAudioQuality?, large: Boolean) {
    val label = quality?.label ?: return
    var detailed by remember(quality) { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    AnimatedVisibility(shown, enter = fadeIn() + scaleIn(initialScale = .8f)) {
        Row(Modifier.graphicsLayer {
            alpha = .5f
            scaleX = if (large) 1.4f else 1f
            scaleY = scaleX
        }.background(Color.White.copy(alpha = .2f), RoundedCornerShape(5.dp))
            .clickable(enabled = quality.detail.isNotBlank()) { detailed = !detailed }
            .padding(horizontal = 5.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            if (quality.lossless && !detailed) PlayerIcon("lossless", null, Modifier.size(21.dp, 14.dp))
            BasicText(if (detailed) quality.detail else label, maxLines = 1, softWrap = false,
                style = TextStyle(color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = .01809.em))
        }
    }
}
