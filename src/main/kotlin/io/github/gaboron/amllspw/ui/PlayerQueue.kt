package io.github.gaboron.amllspw.ui

internal data class PlayerQueueEntry(val id: String, val title: String, val artist: String)

internal data class PlayerQueue(
    val original: List<PlayerQueueEntry>,
    val shuffled: List<PlayerQueueEntry>,
    val current: String?,
    val random: Boolean,
) {
    fun entries(actual: Boolean): List<PlayerQueueEntry> = if (actual && random) shuffled else original
}

internal data class PlayerQueueMove(val id: String, val before: String?)

/** [slot] is an insertion boundary in the visible order, before removing the dragged row. */
internal fun queueMoveAt(entries: List<PlayerQueueEntry>, id: String, slot: Int): PlayerQueueMove? {
    val from = entries.indexOfFirst { it.id == id }
    if (from < 0 || slot !in 0..entries.size || slot == from || slot == from + 1) return null
    return PlayerQueueMove(id, entries.getOrNull(slot)?.id)
}
