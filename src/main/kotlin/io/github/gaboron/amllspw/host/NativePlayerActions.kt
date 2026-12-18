package io.github.gaboron.amllspw.host

import com.xuncorp.spw.workshop.api.WorkshopApi
import io.github.gaboron.amllspw.diagnostics.AmllLog
import io.github.gaboron.amllspw.spectrum.DynamicVolume
import kotlinx.coroutines.flow.StateFlow
import java.lang.reflect.ParameterizedType

/** Verified public host contracts; accessed lazily only while the rebuilt page is visible. */
internal class NativePlayerActions(loader: ClassLoader = WorkshopApi::class.java.classLoader) {
    private val controllerType = Class.forName("com.xuncorp.voxzen.service.PlaybackController", false, loader)
    private val configType = Class.forName("com.xuncorp.voxzen.util.AppConfig", false, loader)
    private val controller by lazy { controllerType.getField("INSTANCE").get(null) }
    private val config by lazy { configType.getField("INSTANCE").get(null) }
    private val getVolume = configType.getMethod("getVolume")
    private val getAutoHidePointer = runCatching {
        configType.getMethod("getAutoHideMousePointerOnPlaybackScreen")
    }.getOrNull()
    private val updateVolume = configType.getMethod("updateVolume", Float::class.javaPrimitiveType)
    private val changeVolume = controllerType.getMethod("changeVolume", Float::class.javaPrimitiveType)
    private val getSpeed = runCatching { controllerType.getMethod("getPlaybackSpeed") }.getOrNull()
    private val getQueue = controllerType.getMethod("getPlaybackQueueState")
    private val changeMode = controllerType.methods.single { it.name == "changePlaybackMode" && it.parameterCount == 1 }
    private val modeType = changeMode.parameterTypes.single()
    private val queueType = (getQueue.genericReturnType as ParameterizedType)
        .actualTypeArguments.single().let { (it as ParameterizedType).rawType as Class<*> }
    private val playerState = controllerType.getMethod("getPlayerState")
    private val modeGetter = queueType.methods
        .single { it.parameterCount == 0 && it.returnType == modeType }
    init {
        require(modeType.enumConstants.map { (it as Enum<*>).name }.toSet() == setOf("CircleEnd", "Circle", "RepeatOne", "Random")) {
            "宿主播放模式已改变"
        }
    }

    val dynamicVolume = DynamicVolume(::volume, { changeVolume.invoke(controller, it) },
        openMeter = if (System.getProperty("os.name").startsWith("Windows")) ::WindowsSessionMeter else null,
        openAudio = { trackKey -> NativePluginAudio.open(loader, trackKey) { getSpeed?.invoke(controller) as? Float ?: 1f } }) {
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
