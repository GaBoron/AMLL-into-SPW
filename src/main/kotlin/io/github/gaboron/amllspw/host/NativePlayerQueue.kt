package io.github.gaboron.amllspw.host

import io.github.gaboron.amllspw.ui.PlayerQueue
import io.github.gaboron.amllspw.ui.PlayerQueueEntry
import io.github.gaboron.amllspw.ui.PlayerQueueMove
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

/** Reads dev24's two queue orders and sends mutations through its serialized playback commands. */
internal class NativePlayerQueue(loader: ClassLoader) {
    private val controllerType = Class.forName("com.xuncorp.voxzen.service.PlaybackController", false, loader)
    private val controller by lazy { controllerType.getField("INSTANCE").get(null) }
    private val queueState = controllerType.getMethod("getPlaybackQueueState")
    private val states by lazy { queueState.invoke(controller) as StateFlow<*> }
    private val stateType = (queueState.genericReturnType as ParameterizedType).argument().rawType as Class<*>
    private val modeType = controllerType.methods.single { it.name == "changePlaybackMode" && it.parameterCount == 1 }
        .parameterTypes.single()
    private val getters = snapshotGetters(stateType, modeType)
    private val entryType = (getters[1].genericReturnType as ParameterizedType).argument().rawType as Class<*>
    private val item = entryType.methods.single { it.parameterCount == 0 && it.returnType == Any::class.java }
    private val mediaType = Class.forName("com.xuncorp.pisces.PiscesMediaItem", false, loader)
    private val entryId = Class.forName("com.xuncorp.voxzen.service.PlaybackCommand\$MoveBefore", false, loader)
        .declaredMethods.single {
            Modifier.isStatic(it.modifiers) && it.parameterTypes.toList() == listOf(entryType) &&
                it.returnType == String::class.java
        }.also { check(it.trySetAccessible()) }
    private val formatter = Class.forName("com.xuncorp.voxzen.util.PiscesUtilKt", false, loader)
    private val title = mediaGetter("getUiTitle")
    private val artist = mediaGetter("getUiArtist")
    private val serviceGetter = controllerType.getMethod("getService\$Voxzen_composeApp")
    private val remove = serviceGetter.returnType.getMethod("removeQueueEntries\$Voxzen_composeApp",
        List::class.java, Continuation::class.java)
    private val select = controllerType.getMethod("selectQueueEntry\$Voxzen_composeApp",
        String::class.java, Continuation::class.java)
    private val move = controllerType.getMethod("moveQueueEntryBefore\$Voxzen_composeApp",
        String::class.java, String::class.java, Continuation::class.java)
    private val clear = controllerType.getMethod("clearPlaybackQueueAndAwait\$Voxzen_composeApp", Continuation::class.java)

    fun observe() = states.map(::snapshot).flowOn(Dispatchers.Default)

    private fun snapshot(state: Any?): PlayerQueue {
        requireNotNull(state)
        val original = entries(state).map { entry ->
            val media = item.invoke(entry)
            PlayerQueueEntry(key(entry), title.invoke(media) as String, artist.invoke(media) as String)
        }
        val random = isRandom(state)
        val byId = if (random) original.associateBy(PlayerQueueEntry::id) else emptyMap()
        val actual = if (random) (getters[3].invoke(state) as List<*>).map { byId.getValue(key(it)) } else original
        return PlayerQueue(original, actual, original.getOrNull(getters[2].invoke(state) as Int)?.id, random)
    }

    suspend fun play(id: String) = command(select, controller, id)
    suspend fun remove(id: String) = command(remove, serviceGetter.invoke(controller), listOf(id))

    suspend fun move(expected: List<PlayerQueueEntry>, request: PlayerQueueMove) {
        check(!isRandom(requireCurrentOrder(expected))) { "随机播放时无法调序" }
        command(move, controller, request.id, request.before)
    }

    suspend fun clear(expected: List<PlayerQueueEntry>) {
        requireCurrentOrder(expected)
        command(clear, controller)
    }

    private fun requireCurrentOrder(expected: List<PlayerQueueEntry>): Any {
        val state = checkNotNull(states.value)
        check(entries(state).map(::key) == expected.map(PlayerQueueEntry::id)) {
            "播放列表已变化"
        }
        return state
    }

    private fun isRandom(state: Any) = (getters[0].invoke(state) as Enum<*>).name == "Random"
    private fun entries(state: Any) = getters[1].invoke(state) as List<*>
    private fun key(entry: Any?) = entryId.invoke(null, entry) as String

    private suspend fun command(method: Method, receiver: Any, vararg arguments: Any?): Unit =
        suspendCoroutineUninterceptedOrReturn { continuation ->
            try {
                method.invoke(receiver, *arguments, continuation)
            } catch (failure: InvocationTargetException) {
                throw failure.targetException
            }
        }

    /** Bind the same raw title and artist getters used by the host's localized formatters. */
    private fun mediaGetter(format: String): Method {
        val descriptor = "()Ljava/lang/String;"
        val owner = Type.getInternalName(mediaType)
        val names = mutableSetOf<String>()
        inspect(formatter) { name, _ ->
            if (name != format) return@inspect null
            object : MethodVisitor(Opcodes.ASM9) {
                override fun visitMethodInsn(opcode: Int, ownerName: String, name: String, signature: String, itf: Boolean) {
                    if (opcode == Opcodes.INVOKEVIRTUAL && ownerName == owner && signature == descriptor) names += name
                }
            }
        }
        return mediaType.getMethod(names.single())
    }

    /**
     * The immutable host snapshot constructor takes mode, original order/index, then shuffled
     * order/index and a flag. Resolve its public getters by the fields that constructor writes.
     */
    private fun snapshotGetters(type: Class<*>, mode: Class<*>): List<Method> {
        val owner = Type.getInternalName(type)
        val constructor = Type.getMethodDescriptor(Type.VOID_TYPE, Type.getType(mode), Type.getType(List::class.java),
            Type.INT_TYPE, Type.getType(List::class.java), Type.INT_TYPE, Type.BOOLEAN_TYPE)
        val fields = mutableListOf<String>()
        val getters = mutableMapOf<String, String>()
        inspect(type) { name, signature ->
            when {
                name == "<init>" && signature == constructor -> object : MethodVisitor(Opcodes.ASM9) {
                    override fun visitFieldInsn(opcode: Int, ownerName: String, field: String, signature: String) {
                        if (opcode == Opcodes.PUTFIELD && ownerName == owner) fields += field
                    }
                }
                signature.startsWith("()") && name !in setOf("toString", "hashCode") -> object : MethodVisitor(Opcodes.ASM9) {
                    override fun visitFieldInsn(opcode: Int, ownerName: String, field: String, signature: String) {
                        if (opcode == Opcodes.GETFIELD && ownerName == owner) getters[field] = name
                    }
                }
                else -> null
            }
        }
        require(fields.size == 6)
        return fields.map { type.getMethod(getters.getValue(it)) }
    }

    private fun ParameterizedType.argument() = actualTypeArguments.single() as ParameterizedType

    private fun inspect(type: Class<*>, visitor: (String, String) -> MethodVisitor?) {
        val path = "/${Type.getInternalName(type)}.class"
        checkNotNull(type.getResourceAsStream(path)).use {
            ClassReader(it).accept(object : ClassVisitor(Opcodes.ASM9) {
                override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?,
                    exceptions: Array<out String>?): MethodVisitor? = visitor(name, descriptor)
            }, ClassReader.SKIP_FRAMES or ClassReader.SKIP_DEBUG)
        }
    }
}
