package io.github.gaboron.amllspw.host

import io.github.gaboron.spwhooks.queue.QueueCommands

import io.github.gaboron.amllspw.ui.PlayerQueue
import io.github.gaboron.amllspw.ui.PlayerQueueEntry
import io.github.gaboron.amllspw.ui.PlayerQueueMove
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

/** Reads dev24's two queue orders and sends mutations through its serialized playback commands. */
internal class NativePlayerQueue(loader: ClassLoader) : QueueCommands(loader) {
    fun observe() = states.map(::snapshot).flowOn(Dispatchers.Default)

    private fun snapshot(state: Any?): PlayerQueue {
        requireNotNull(state)
        val original = entries(state).map { entry ->
            val media = item.invoke(entry)
            PlayerQueueEntry(key(entry), title.invoke(media) as String, artist.invoke(media) as String)
        }
        val random = isRandom(state)
        val byId = if (random) original.associateBy(PlayerQueueEntry::id) else emptyMap()
        val actual = if (random) (layout.shuffled().invoke(state) as List<*>).map { byId.getValue(key(it)) } else original
        return PlayerQueue(original, actual, original.getOrNull(layout.index().invoke(state) as Int)?.id, random)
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

    private fun isRandom(state: Any) = (layout.mode().invoke(state) as Enum<*>).name == "Random"
    private fun entries(state: Any) = layout.original().invoke(state) as List<*>
    private fun key(entry: Any?) = entryId.invoke(null, entry) as String

    private suspend fun command(method: Method, receiver: Any, vararg arguments: Any?): Unit =
        suspendCoroutineUninterceptedOrReturn { continuation ->
            try {
                method.invoke(receiver, *arguments, continuation)
            } catch (failure: InvocationTargetException) {
                throw failure.targetException
            }
        }
}
