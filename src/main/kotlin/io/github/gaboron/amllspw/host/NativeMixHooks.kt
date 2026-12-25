package io.github.gaboron.amllspw.host

import io.github.gaboron.amllspw.diagnostics.AmllLog
import com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.MethodHookParam
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import java.io.File
import java.lang.reflect.Method
import java.util.jar.JarFile

/** Pisces uses separate mixer callbacks for starting, presenting and completing an overlap. */
@OptIn(UnstableSpwWorkshopApi::class)
internal class NativeMixHooks(
    loader: ClassLoader = WorkshopApi::class.java.classLoader,
    host: File = NativeLyricsTarget.hostArchive(Class.forName("com.xuncorp.pisces.PiscesPlayer", false, loader)),
) : AutoCloseable {
    private val handles = mutableListOf<AutoCloseable>()

    private val player = Class.forName("com.xuncorp.pisces.PiscesPlayer", false, loader)
    private val media = Class.forName("com.xuncorp.pisces.PiscesMediaItem", false, loader)
    private val resolved = discover(host, loader, player, media)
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

    private data class ResolvedMix(
        val controller: Class<*>,
        val preparedOutgoing: Method,
        val preparedIncoming: Method,
        val incomingStream: Method,
        val duration: Method,
        val id: Method,
        val position: Method,
        val playing: Method,
        val playerField: java.lang.reflect.Field,
        val preparedField: java.lang.reflect.Field,
        val activeField: java.lang.reflect.Field,
        val start: Method,
        val handoff: Method,
        val finish: Method,
        val cancel: Method,
    )

    companion object {
        private const val CONTROLLER_DESC = "Lcom/xuncorp/pisces/automix/AutomixController;"
        private const val ENGINE_DESC = "Lcom/xuncorp/pisces/automix/AutomixExecutionEngine;"
        private const val PREPARED_DESC = "Lcom/xuncorp/pisces/automix/PreparedAutomix;"
        private const val ACTIVE_DESC = "Lcom/xuncorp/pisces/automix/ActiveAutomix;"
        private const val PLAYBACK_SERVICE = "com/xuncorp/voxzen/service/PlaybackService"
        private const val PISCES_PLAYER = "com/xuncorp/pisces/PiscesPlayer"
        private val markers = listOf("AutomixController", "AutomixExecutionEngine", "PreparedAutomix", "ActiveAutomix")

        private fun discover(host: File, loader: ClassLoader, player: Class<*>, media: Class<*>): ResolvedMix {
            require(host.isFile) { "宿主代码不是可读取的 JAR，无法定位混音入口" }
            return JarFile(host).use { jar ->
                val controllers = mutableListOf<Pair<String, ByteArray>>()
                val engines = mutableListOf<String>()
                val prepareds = mutableListOf<Pair<String, ByteArray>>()
                val actives = mutableListOf<Pair<String, ByteArray>>()
                for (entry in jar.entries()) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException("Mix hook discovery interrupted")
                    if (!entry.name.endsWith(".class")) continue
                    val bytes = jar.getInputStream(entry).use { it.readBytes() }
                    val pool = String(bytes, Charsets.ISO_8859_1)
                    if (markers.none { it in pool }) continue
                    val metadata = readKotlinMetadata(bytes)
                    when (metadata.firstOrNull()) {
                        CONTROLLER_DESC -> if (listOf("notifyAutomixLoaded", "finishActiveAutomix", "cancelAutomix").all(metadata::contains))
                            controllers += entry.name.removeSuffix(".class") to bytes
                        ENGINE_DESC -> if ("onPresentationHandoff" in metadata)
                            engines += entry.name.removeSuffix(".class")
                        PREPARED_DESC -> if (listOf("outgoingItem", "incomingItem", "transitionDurationMs").all(metadata::contains))
                            prepareds += entry.name.removeSuffix(".class") to bytes
                        ACTIVE_DESC -> if (listOf("incomingStream", "loadedNotified").all(metadata::contains))
                            actives += entry.name.removeSuffix(".class") to bytes
                    }
                }
                val (controllerInternal, controllerBytes) = controllers.singleOrNull()
                    ?: error("无法唯一确认宿主 AutomixController（找到 ${controllers.size} 个）")
                val engineInternal = engines.singleOrNull()
                    ?: error("无法唯一确认宿主 AutomixExecutionEngine（找到 ${engines.size} 个）")
                val (preparedInternal, preparedBytes) = prepareds.singleOrNull()
                    ?: error("无法唯一确认宿主 PreparedAutomix（找到 ${prepareds.size} 个）")
                val (activeInternal, activeBytes) = actives.singleOrNull()
                    ?: error("无法唯一确认宿主 ActiveAutomix（找到 ${actives.size} 个）")

                val controller = Class.forName(controllerInternal.replace('/', '.'), false, loader)
                val engine = Class.forName(engineInternal.replace('/', '.'), false, loader)
                val prepared = Class.forName(preparedInternal.replace('/', '.'), false, loader)
                val active = Class.forName(activeInternal.replace('/', '.'), false, loader)

                val mediaGetters = constructorFieldGetters(prepared, preparedBytes, Type.getDescriptor(media))
                require(mediaGetters.size == 2) { "PreparedAutomix 曲目字段数量异常：${mediaGetters.size}" }
                val handoffInterface = active.interfaces.single()
                val handoffLongNames = handoffInterface.methods
                    .filter { it.parameterCount == 0 && it.returnType == Long::class.javaPrimitiveType }
                    .map { it.name }.toSet()
                val durationGetters = constructorFieldGetters(prepared, preparedBytes, "J")
                    .filter { it.name !in handoffLongNames }
                require(durationGetters.size == 1) { "PreparedAutomix 时长字段数量异常：${durationGetters.size}" }

                val streamType = handoffInterface.methods
                    .map { it.returnType }.filter { !it.isPrimitive }.distinct().single()
                val streamGetters = constructorFieldGetters(active, activeBytes, Type.getDescriptor(streamType))
                require(streamGetters.size == 2) { "ActiveAutomix 音频流字段数量异常：${streamGetters.size}" }
                val incomingStream = handoffInterface.getMethod(streamGetters[1].name)

                val playerField = controller.declaredFields.single { player.isAssignableFrom(it.type) }
                    .apply { check(trySetAccessible()) }
                val preparedField = controller.declaredFields.single { it.type == prepared }
                    .apply { check(trySetAccessible()) }
                val activeField = controller.declaredFields.single { it.type == active }
                    .apply { check(trySetAccessible()) }

                val start = engine.declaredMethods.single { method ->
                    method.returnType == Void.TYPE && method.parameterCount == 5 &&
                        method.parameterTypes[0] == prepared && !method.parameterTypes[1].isPrimitive &&
                        method.parameterTypes[2] == Float::class.javaPrimitiveType &&
                        method.parameterTypes[3] == Function0::class.java &&
                        method.parameterTypes[4] == Function0::class.java
                }
                val (handoff, finish, cancel) = resolveControllerMethods(
                    controller, controllerInternal, controllerBytes, activeInternal, active,
                    preparedField.name, activeField.name,
                )
                val id = constructorFieldGetters(media, "Ljava/lang/String;").first()
                    .also { require(it.returnType == String::class.java) }
                val (position, playing) = resolvePlayerMethods(jar, player)

                ResolvedMix(
                    controller, mediaGetters[0], mediaGetters[1], incomingStream, durationGetters.single(),
                    id, position, playing, playerField, preparedField, activeField, start, handoff, finish, cancel,
                )
            }
        }

        private fun readKotlinMetadata(bytes: ByteArray): List<String> {
            val values = mutableListOf<String>()
            ClassReader(bytes).accept(object : ClassVisitor(Opcodes.ASM9) {
                override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? =
                    if (descriptor != "Lkotlin/Metadata;") null else object : AnnotationVisitor(Opcodes.ASM9) {
                        override fun visitArray(name: String): AnnotationVisitor? =
                            if (name != "d2") null else object : AnnotationVisitor(Opcodes.ASM9) {
                                override fun visit(name: String?, value: Any?) {
                                    if (value is String) values += value
                                }
                            }
                    }
            }, ClassReader.SKIP_CODE)
            return values
        }

        private fun resolveControllerMethods(
            controller: Class<*>,
            controllerInternal: String,
            controllerBytes: ByteArray,
            activeInternal: String,
            active: Class<*>,
            preparedFieldName: String,
            activeFieldName: String,
        ): Triple<Method, Method, Method> {
            val activeDesc = "(L$activeInternal;)V"
            val handoffs = mutableListOf<String>()
            val finishes = mutableListOf<String>()
            val cancels = mutableListOf<String>()
            ClassReader(controllerBytes).accept(object : ClassVisitor(Opcodes.ASM9) {
                override fun visitMethod(
                    access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?,
                ): MethodVisitor? {
                    if (access and Opcodes.ACC_STATIC != 0) return null
                    if (descriptor == activeDesc) {
                        var callsCompareAndSet = false
                        var writesActive = false
                        return object : MethodVisitor(Opcodes.ASM9) {
                            override fun visitMethodInsn(op: Int, owner: String, m: String, d: String, itf: Boolean) {
                                if (owner == "java/util/concurrent/atomic/AtomicBoolean" && m == "compareAndSet") {
                                    callsCompareAndSet = true
                                }
                            }
                            override fun visitFieldInsn(op: Int, owner: String, f: String, d: String) {
                                if (op == Opcodes.PUTFIELD && owner == controllerInternal && f == activeFieldName) {
                                    writesActive = true
                                }
                            }
                            override fun visitEnd() {
                                if (callsCompareAndSet) handoffs += name
                                else if (writesActive) finishes += name
                            }
                        }
                    }
                    if (descriptor.startsWith("(Z)")) {
                        var writesPrepared = false
                        var writesActive = false
                        return object : MethodVisitor(Opcodes.ASM9) {
                            override fun visitFieldInsn(op: Int, owner: String, f: String, d: String) {
                                if (op == Opcodes.PUTFIELD && owner == controllerInternal) {
                                    if (f == preparedFieldName) writesPrepared = true
                                    if (f == activeFieldName) writesActive = true
                                }
                            }
                            override fun visitEnd() {
                                if (writesPrepared && writesActive) cancels += name
                            }
                        }
                    }
                    return null
                }
            }, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
            val handoff = controller.getDeclaredMethod(handoffs.single(), active)
            val finish = controller.getDeclaredMethod(finishes.single(), active)
            val cancel = controller.getDeclaredMethod(cancels.single(), Boolean::class.javaPrimitiveType)
            return Triple(handoff, finish, cancel)
        }

        private fun resolvePlayerMethods(jar: JarFile, player: Class<*>): Pair<Method, Method> {
            val entry = requireNotNull(jar.getJarEntry("$PLAYBACK_SERVICE.class")) { "缺少 PlaybackService" }
            val bytes = jar.getInputStream(entry).use { it.readBytes() }
            val positions = mutableSetOf<String>()
            val playings = mutableSetOf<String>()
            ClassReader(bytes).accept(object : ClassVisitor(Opcodes.ASM9) {
                override fun visitMethod(
                    access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?,
                ): MethodVisitor? {
                    val isClock = name.startsWith("lyricsClock")
                    val isApplyPlaying = name == "applyPlaying"
                    if (!isClock && !isApplyPlaying) return null
                    return object : MethodVisitor(Opcodes.ASM9) {
                        override fun visitMethodInsn(op: Int, owner: String, m: String, d: String, itf: Boolean) {
                            if (owner != PISCES_PLAYER) return
                            if (isClock && d == "()J") positions += m
                            if (isApplyPlaying && d == "()Z") playings += m
                        }
                    }
                }
            }, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
            return player.getMethod(positions.single()) to player.getMethod(playings.single())
        }
    }
}

/** Resolves public zero-arg getters in the exact order their fields are assigned by the primary constructor. */
internal fun constructorFieldGetters(type: Class<*>, fieldDescriptor: String): List<Method> {
    val path = "/${Type.getInternalName(type)}.class"
    val bytes = checkNotNull(type.getResourceAsStream(path)) { "无法读取类字节码：${type.name}" }.use { it.readBytes() }
    return constructorFieldGetters(type, bytes, fieldDescriptor)
}

internal fun constructorFieldGetters(type: Class<*>, bytes: ByteArray, fieldDescriptor: String): List<Method> {
    val owner = Type.getInternalName(type)
    val ctorFields = mutableListOf<List<String>>()
    val getters = mutableMapOf<String, String>()
    val getterDesc = "()$fieldDescriptor"
    ClassReader(bytes).accept(object : ClassVisitor(Opcodes.ASM9) {
        override fun visitMethod(
            access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?,
        ): MethodVisitor? = when {
            name == "<init>" -> {
                val fields = mutableListOf<String>()
                object : MethodVisitor(Opcodes.ASM9) {
                    override fun visitFieldInsn(op: Int, o: String, f: String, d: String) {
                        if (op == Opcodes.PUTFIELD && o == owner && d == fieldDescriptor && f !in fields) fields += f
                    }
                    override fun visitEnd() {
                        if (fields.isNotEmpty()) ctorFields += fields
                    }
                }
            }
            access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC) == Opcodes.ACC_PUBLIC && descriptor == getterDesc -> {
                var field: String? = null
                var count = 0
                object : MethodVisitor(Opcodes.ASM9) {
                    override fun visitFieldInsn(op: Int, o: String, f: String, d: String) {
                        if (op == Opcodes.GETFIELD && o == owner && d == fieldDescriptor) {
                            field = f
                            count++
                        }
                    }
                    override fun visitEnd() {
                        if (count == 1) field?.let { getters.putIfAbsent(it, name) }
                    }
                }
            }
            else -> null
        }
    }, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
    val ordered = ctorFields.maxByOrNull { it.size } ?: emptyList()
    return ordered.map { field -> type.getMethod(getters.getValue(field)) }
}

internal data class NativeMixStart(val token: Any, val outgoingId: String, val incomingId: String, val durationMs: Long)
