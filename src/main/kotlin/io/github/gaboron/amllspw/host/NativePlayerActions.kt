package io.github.gaboron.amllspw.host

import io.github.gaboron.spwhooks.playback.PlayerControls

import com.xuncorp.spw.workshop.api.WorkshopApi
import io.github.gaboron.amllspw.diagnostics.AmllLog
import io.github.gaboron.amllspw.spectrum.DynamicVolume
import kotlinx.coroutines.flow.StateFlow

/** Verified public host contracts; accessed lazily only while the rebuilt page is visible. */
internal class NativePlayerActions(loader: ClassLoader = WorkshopApi::class.java.classLoader) : PlayerControls(loader) {
    val dynamicVolume = DynamicVolume(::volume, { changeVolume.invoke(controller, it) },
        openAudio = { trackKey -> NativePluginAudio.open(loader, trackKey) { getSpeed?.invoke(controller) as? Float ?: 1f } },
        detectBeats = { track, position -> NativePluginAudio.detectBeats(loader, track, position) }) {
        AmllLog.warn("动态音量调节失败", it)
    }

    fun volume(): Float = (getVolume.invoke(config) as Float).coerceIn(0f, 1f)
    fun autoHidePointer(): Boolean = getAutoHidePointer?.invoke(config) == true
    fun buffering(): Boolean = (playerState.invoke(controller) as? Enum<*>)?.name == "Buffering"
    fun volume(value: Float) {
        val bounded = value.coerceIn(0f, 1f)
        updateVolume.invoke(config, bounded)
        changeVolume.invoke(controller, bounded)
    }

    fun mode(): String {
        val state = (getQueue.invoke(controller) as StateFlow<*>).value ?: return ""
        return (modeGetter.invoke(state) as Enum<*>).name
    }

    fun mode(value: String) {
        val mode = modeType.enumConstants.single { (it as Enum<*>).name == value }
        changeMode.invoke(controller, mode)
    }
}
