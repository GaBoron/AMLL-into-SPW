package io.github.gaboron.amllspw.host

import io.github.gaboron.amllspw.diagnostics.AmllLog
import com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.MethodHookParam
import org.objectweb.asm.ClassReader
import java.lang.reflect.Method
import java.util.jar.JarFile

/** Pisces uses separate mixer callbacks for starting, presenting and completing an overlap. */
@OptIn(UnstableSpwWorkshopApi::class)
internal class NativeMixHooks(loader: ClassLoader = WorkshopApi::class.java.classLoader) : AutoCloseable {
    private val handles = mutableListOf<AutoCloseable>()

    // SPW 1.20's AutomixController owns the two transition stages and their lifetime.
    private val controller = Class.forName("androidx.compose.ui.\u03c4", false, loader)
    private val player = Class.forName("com.xuncorp.pisces.PiscesPlayer", false, loader)
    private val engine = Class.forName("androidx.compose.ui.\u0f47", false, loader)
    private val prepared = Class.forName("androidx.compose.ui.\u0688", false, loader)
    private val active = Class.forName("androidx.compose.ui.\u07d4", false, loader)
    private val mixer = Class.forName("androidx.compose.ui.\u05df", false, loader)
    private val media = Class.forName("com.xuncorp.pisces.PiscesMediaItem", false, loader)
    private val preparedOutgoing = prepared.getMethod("\u0529").also { require(it.returnType == media) }
    private val preparedIncoming = prepared.getMethod("\u052a")
    private val incomingStream = active.interfaces.single().getMethod("\u0528")
    private val duration = prepared.getMethod("\u0588")
    private val id = media.getMethod("\u037f")
    private val position = player.getMethod("\u0787")
    private val playing = player.getMethod("\u0786")
    private val playerField = controller.declaredFields.single { player.isAssignableFrom(it.type) }
        .apply { check(trySetAccessible()) }
    private val preparedField = controller.declaredFields.single { it.type == prepared }.apply { check(trySetAccessible()) }
    private val activeField = controller.declaredFields.single { it.type == active }.apply { check(trySetAccessible()) }
    private val start = engine.getDeclaredMethod("\u037f", prepared, mixer, Float::class.javaPrimitiveType,
        Function0::class.java, Function0::class.java)
    private val handoff = controller.getDeclaredMethod("\u037f", active)
    private val finish = controller.getDeclaredMethod("\u0528", active)
    private val cancel = controller.getDeclaredMethod("\u0528", Boolean::class.javaPrimitiveType)

    init {
        JarFile(NativeLyricsTarget.hostArchive(controller)).use { jar ->
            checkMarkers(jar, controller, "AutomixController", "notifyAutomixLoaded", "finishActiveAutomix", "cancelAutomix")
            checkMarkers(jar, engine, "AutomixExecutionEngine", "onPresentationHandoff")
            checkMarkers(jar, prepared, "PreparedAutomix", "outgoingItem", "incomingItem", "transitionDurationMs")
            checkMarkers(jar, active, "ActiveAutomix", "incomingStream", "loadedNotified")
        }
    }

    fun install(runtime: AmllRuntime) {
        // This callback can run on the mixer thread. Only submit work there.
        after(start) { call ->
            val snapshot = call.args[0]
            runtime.onMixStart {
                NativeMixStart(incomingStream.invoke(snapshot), trackId(preparedOutgoing.invoke(snapshot)),
                    trackId(preparedIncoming.invoke(snapshot)), duration.invoke(snapshot) as Long)
            }
        }
        after(handoff) { call ->
            val source = playerField.get(call.thisObject)
            val token = incomingStream.invoke(call.args[0])
            val positionMs = runCatching { position.invoke(source) as Long }.getOrDefault(-1L)
            val isPlaying = runCatching { playing.invoke(source) as Boolean }.getOrNull()
            runtime.onMixHandoff(token, positionMs, isPlaying)
        }
        after(finish) { call -> runtime.onMixFinish(incomingStream.invoke(call.args[0])) }
        handles += WorkshopApi.hookRegistrar.hookMethod(controller.name, cancel.name, listOf("boolean")) {
            before { call ->
                safely {
                    val source = call.thisObject
                    val token = activeField.get(source)?.let(incomingStream::invoke)
                        ?: preparedField.get(source)?.let(incomingStream::invoke) ?: return@safely
                    runtime.onMixCancel(token)
                }
            }
        }
    }

    private fun trackId(item: Any) = id.invoke(item) as String

    private fun after(method: Method, observe: (MethodHookParam) -> Unit) {
        handles += WorkshopApi.hookRegistrar.hookMethod(method.declaringClass.name, method.name,
            method.parameterTypes.map { it.name }) {
            after { call -> if (call.throwable == null && !call.isOriginalSkipped) safely { observe(call) } }
        }
    }

    private fun safely(action: () -> Unit) {
        runCatching(action).onFailure { AmllLog.warn("读取宿主混音状态失败", it) }
    }

    override fun close() = closePluginResources(*handles.reversed().toTypedArray())

    private fun checkMarkers(jar: JarFile, type: Class<*>, vararg markers: String) {
        val name = type.name.replace('.', '/')
        val entry = checkNotNull(jar.getJarEntry("$name.class"))
        val bytes = jar.getInputStream(entry).use { it.readAllBytes() }
        val reader = ClassReader(bytes)
        val markerText = bytes.toString(Charsets.ISO_8859_1)
        check(reader.className == name && markers.all { it in markerText }) {
            "宿主混音结构已变化：$name"
        }
    }
}

internal data class NativeMixStart(val token: Any, val outgoingId: String, val incomingId: String, val durationMs: Long)
