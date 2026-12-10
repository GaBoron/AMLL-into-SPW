package io.github.gaboron.amllspw.host

import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.Frame
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowStateListener

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun rememberPlayerWindowVisible(): Boolean {
    val window = LocalAwtWindow.current ?: return true
    var showing by remember(window) { mutableStateOf(window.canShowPlayer()) }
    DisposableEffect(window) {
        val componentListener = object : ComponentAdapter() {
            override fun componentShown(event: ComponentEvent) { showing = window.canShowPlayer() }
            override fun componentHidden(event: ComponentEvent) { showing = false }
        }
        val stateListener = WindowStateListener { showing = window.canShowPlayer() }
        window.addComponentListener(componentListener)
        window.addWindowStateListener(stateListener)
        showing = window.canShowPlayer()
        onDispose {
            window.removeWindowStateListener(stateListener)
            window.removeComponentListener(componentListener)
        }
    }
    if (!showing || !System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) return showing

    var covered by remember(window) { mutableStateOf(false) }
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(window, focused) {
        val occlusion = withContext(Dispatchers.Default) { WindowsPlayerOcclusion.open(window) }
        if (occlusion == null) {
            covered = false
            return@LaunchedEffect
        }
        // A foreground change prompts a sample immediately. Polling also catches moves and
        // resizes of other windows while this window stays unfocused.
        while (true) {
            covered = withContext(Dispatchers.Default) { occlusion.isCovered() }
            delay(250)
        }
    }
    return !covered
}

private fun Window.canShowPlayer(): Boolean =
    isShowing && (this !is Frame || extendedState and Frame.ICONIFIED == 0)
