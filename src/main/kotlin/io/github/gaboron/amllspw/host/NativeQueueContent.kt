package io.github.gaboron.amllspw.host

import io.github.gaboron.amllspw.diagnostics.AmllLog
import androidx.compose.runtime.*
import io.github.gaboron.amllspw.ui.CollectionQueueContent
import io.github.gaboron.amllspw.ui.PlayerQueue
import io.github.gaboron.amllspw.ui.PlayerQueuePanel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun NativeQueueContent(host: NativePlayerQueue, runtime: AmllRuntime, reducedMotion: Boolean,
    inline: CollectionQueueContent? = null) {
    var queue by remember(host) { mutableStateOf<PlayerQueue?>(null) }
    var loadFailed by remember(host) { mutableStateOf(false) }
    var error by remember(host) { mutableStateOf<String?>(null) }
    var busy by remember(host) { mutableStateOf(false) }
    val showActual by runtime.preferences.queueActualOrder.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(host) {
        try {
            host.observe().collect { queue = it }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            loadFailed = true
            AmllLog.error("播放列表读取失败", failure)
        }
    }

    fun run(action: suspend () -> Unit) {
        if (busy || loadFailed) return
        busy = true
        error = null
        scope.launch {
            try {
                check(runtime.localPlaybackAvailable())
                action()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                error = "播放列表操作未完成，请重试"
                AmllLog.error("播放列表操作失败", failure)
            } finally {
                busy = false
            }
        }
    }

    if (inline != null) {
        inline(queue?.takeUnless { loadFailed }, showActual) { id -> run { host.play(id) } }
        return
    }
    PlayerQueuePanel(queue, busy || loadFailed, if (loadFailed) "无法读取播放列表" else error, reducedMotion, showActual,
        onOrderChange = { actual ->
            try {
                runtime.preferences.setQueueActualOrder(actual)
                error = null
            } catch (failure: Exception) {
                error = "无法保存播放列表顺序，请重试"
                AmllLog.error("播放列表顺序保存失败", failure)
            }
        },
        onPlay = { id -> run { host.play(id) } },
        onRemove = { id -> run { host.remove(id) } },
        onMove = { original, request -> run { host.move(original, request) } },
        onClear = { original -> run { host.clear(original) } })
}

@Composable
internal fun ExternalQueueContent(runtime: AmllRuntime, trackKey: String, reducedMotion: Boolean,
    inline: CollectionQueueContent? = null) {
    var queue by remember(trackKey) { mutableStateOf<PlayerQueue?>(null) }
    var failed by remember(trackKey) { mutableStateOf(false) }
    LaunchedEffect(trackKey) {
        while (true) {
            queue = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runtime.externalQueue(trackKey) }
            failed = queue == null
            kotlinx.coroutines.delay(800)
        }
    }
    if (inline != null) {
        inline(queue, false) { runtime.playExternalEntry(trackKey, it) }
        return
    }
    PlayerQueuePanel(queue, false, if (failed) "音源暂未返回队列" else null, reducedMotion, false,
        onOrderChange = {}, onPlay = { runtime.playExternalEntry(trackKey, it) },
        onRemove = null, onMove = { _, _ -> }, onClear = {})
}
