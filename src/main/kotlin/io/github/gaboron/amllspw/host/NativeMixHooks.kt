package io.github.gaboron.amllspw.host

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

    // Symbol layout verified against SPW 1.19.3. Validate the Kotlin metadata markers before using it.
    private val player = Class.forName("com.xuncorp.pisces.Ԩ", false, loader)
    private val engine = Class.forName("androidx.compose.ui.Р", false, loader)
    private val prepared = Class.forName("androidx.compose.ui.ѷ", false, loader)
    private val active = Class.forName("androidx.compose.ui.Ρ", false, loader)
    private val media = Class.forName("com.xuncorp.pisces.PiscesMediaItem", false, loader)
    private val mixer = Class.forName("androidx.compose.ui.ʃ", false, loader)
    private val preparedOutgoing = prepared.getMethod("Ϳ")
    private val preparedIncoming = prepared.getMethod("Ԩ")
    private val preparedStream = prepared.getMethod("Ԫ")
    private val activeStream = active.getMethod("Ԩ")
    private val duration = prepared.getMethod("ՠ")
    private val id = media.getMethod("Ϳ")
    private val position = player.getMethod("֏")
    private val playing = player.getMethod("ՠ")
    private val preparedField = player.getDeclaredField("ބ").apply { check(trySetAccessible()) }
    private val activeField = player.getDeclaredField("ޅ").apply { check(trySetAccessible()) }
    private val start = engine.getDeclaredMethod("Ϳ", prepared, mixer, Float::class.javaPrimitiveType,
        Function0::class.java, Function0::class.java)
    private val handoff = player.getDeclaredMethod("Ϳ", active)
    private val finish = player.getDeclaredMethod("Ԩ", active)
    private val cancel = player.getDeclaredMethod("Ԭ", Boolean::class.javaPrimitiveType)

    fun install(runtime: AmllRuntime) {
        JarFile(NativeLyricsTarget.hostArchive(player)).use { jar ->
            checkMarkers(jar, player, "BassPiscesPlayer", "notifyAutomixLoaded", "finishActiveAutomix", "cancelAutomix")
            checkMarkers(jar, engine, "AutomixExecutionEngine", "onPresentationHandoff", "musical_handoff")
            checkMarkers(jar, prepared, "PreparedAutomix", "outgoingItem", "incomingItem", "transitionDurationMs")
            checkMarkers(jar, active, "ActiveAutomix", "incomingStream", "loadedNotified")
        }
        // This callback can run on the mixer thread. Only submit work there.
        after(start) { call ->
            val snapshot = call.args[0]
            runtime.onMixStart {
                NativeMixStart(preparedStream.invoke(snapshot), trackId(preparedOutgoing.invoke(snapshot)),
                    trackId(preparedIncoming.invoke(snapshot)), duration.invoke(snapshot) as Long)
            }
        }
        after(handoff) { call ->
            val source = call.thisObject
            val token = activeStream.invoke(call.args[0])
            val positionMs = runCatching { position.invoke(source) as Long }.getOrDefault(-1L)
            val isPlaying = runCatching { playing.invoke(source) as Boolean }.getOrNull()
            runtime.onMixHandoff(token, positionMs, isPlaying)
        }
        after(finish) { call -> runtime.onMixFinish(activeStream.invoke(call.args[0])) }
        handles += WorkshopApi.hookRegistrar.hookMethod(player.name, cancel.name, listOf("boolean")) {
            before { call ->
                safely {
                    val source = call.thisObject
                    val token = activeField.get(source)?.let(activeStream::invoke)
                        ?: preparedField.get(source)?.let(preparedStream::invoke) ?: return@safely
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
        runCatching(action).onFailure { System.err.println("AMLL: 读取宿主混音状态失败：${it.message}") }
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
