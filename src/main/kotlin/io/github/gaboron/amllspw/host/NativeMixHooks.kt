package io.github.gaboron.amllspw.host

import io.github.gaboron.spwhooks.audio.MixTargets

import io.github.gaboron.amllspw.diagnostics.AmllLog
import com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.MethodHookParam
import java.io.File
import java.lang.reflect.Method

/** Pisces uses separate mixer callbacks for starting, presenting and completing an overlap. */
@OptIn(UnstableSpwWorkshopApi::class)
internal class NativeMixHooks private constructor(
    resolved: MixTargets.ResolvedMix,
) : AutoCloseable {
    constructor(
        loader: ClassLoader = WorkshopApi::class.java.classLoader,
        host: File = MixTargets.archive(loader),
    ) : this(MixTargets.resolve(host, loader))

    companion object {
        fun fromResolved(resolved: MixTargets.ResolvedMix): NativeMixHooks = NativeMixHooks(resolved)
    }

    private val handles = mutableListOf<AutoCloseable>()

    private val controller = resolved.controller
    private val preparedOutgoing = resolved.preparedOutgoing
    private val preparedIncoming = resolved.preparedIncoming
    private val incomingStream = resolved.incomingStream
    private val duration = resolved.duration
    private val id = resolved.id
    private val position = resolved.position
    private val playing = resolved.playing
    private val playerField = resolved.playerField
    private val preparedField = resolved.preparedField
    private val activeField = resolved.activeField
    private val start = resolved.start
    private val handoff = resolved.handoff
    private val finish = resolved.finish
    private val cancel = resolved.cancel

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
        handles += WorkshopApi.hookRegistrar.hookMethod(controller.name, cancel.name, cancel.parameterTypes.map { it.name }) {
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

}

internal data class NativeMixStart(val token: Any, val outgoingId: String, val incomingId: String, val durationMs: Long)
