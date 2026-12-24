package io.github.gaboron.amllspw.host

import io.github.gaboron.amllspw.diagnostics.AmllLog
import io.github.gaboron.amllspw.interop.TrackIdentity
import io.github.gaboron.amllspw.lyrics.LyricDocument
import java.lang.management.ManagementFactory
import javax.management.MBeanServer
import javax.management.ObjectName
import javax.management.openmbean.CompositeData
import kotlin.math.abs

internal data class SpwLyricsLine(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val translation: String,
    val romanization: String,
)

internal data class SpwLyricsSnapshot(
    val offsetMs: Long,
    val lines: List<SpwLyricsLine>,
)

/** Reads optional structured lyric line types from SPW Lyrics via process-local JMX (JDK types only). */
internal class SpwLyricsClient(
    private val server: MBeanServer = ManagementFactory.getPlatformMBeanServer(),
) {
    fun read(expected: TrackIdentity): SpwLyricsSnapshot? = runCatching {
        if (!server.isRegistered(NAME) ||
            server.getAttribute(NAME, "ProtocolVersion") != 1 ||
            server.getAttribute(NAME, "Active") != true
        ) return null
        val data = server.getAttribute(NAME, "Snapshot") as? CompositeData ?: return null
        val sessionId = data.text("sessionId")
        if (sessionId.isEmpty() ||
            sessionId != server.getAttribute(NAME, "SessionId") ||
            server.getAttribute(NAME, "Active") != true
        ) return null
        if (data.text("status") != "ready") return null
        val track = TrackIdentity(data.text("trackId"), data.text("path"))
        if (!track.matches(expected)) return null
        val rawLines = data.get("lines") as? Array<*> ?: return null
        val lines = rawLines.mapNotNull { item ->
            val row = item as? CompositeData ?: return@mapNotNull null
            SpwLyricsLine(
                startMs = row.number("startMs"),
                endMs = row.number("endMs"),
                text = row.text("text"),
                translation = row.text("translation"),
                romanization = row.text("romanization"),
            )
        }
        if (lines.isEmpty()) return null
        SpwLyricsSnapshot(offsetMs = data.number("offsetMs"), lines = lines)
    }.onFailure {
        AmllLog.debug { "SPW Lyrics 行类型读取失败 type=${it.javaClass.simpleName}" }
    }.getOrNull()

    private companion object {
        val NAME = ObjectName("dev.gaboron.spw:type=Lyrics,version=1")
    }
}

internal data class SpwLyricsLineMatchResult(
    val document: LyricDocument,
    val matchedIndices: Set<Int>,
)

/**
 * Applies authoritative translation/romanization roles from SPW Lyrics BEFORE any heuristic
 * secondary splitting. Matched lines always trust the API, even when romanization is blank.
 */
internal fun applySpwLyricsLineTypes(document: LyricDocument, snapshot: SpwLyricsSnapshot): SpwLyricsLineMatchResult {
    val apiLines = snapshot.lines
    if (apiLines.isEmpty()) return SpwLyricsLineMatchResult(document, emptySet())
    val used = BooleanArray(apiLines.size)
    val matched = mutableSetOf<Int>()
    var changed = false
    val updated = document.lines.mapIndexed { index, line ->
        val key = normalizedText(line.text)
        if (key.isEmpty()) return@mapIndexed line
        var bestIndex = -1
        var bestDelta = Long.MAX_VALUE
        for (i in apiLines.indices) {
            if (used[i]) continue
            val candidate = apiLines[i]
            if (normalizedText(candidate.text) != key) continue
            val delta = if (candidate.startMs < 0L) {
                0L
            } else {
                minOf(
                    abs(line.startMs - (candidate.startMs + snapshot.offsetMs)),
                    abs(line.startMs - candidate.startMs),
                )
            }
            if (delta <= 1_500L && delta < bestDelta) {
                bestDelta = delta
                bestIndex = i
            }
        }
        if (bestIndex < 0) return@mapIndexed line
        used[bestIndex] = true
        matched += index
        val match = apiLines[bestIndex]
        if (line.translation == match.translation && line.romanization == match.romanization) {
            line
        } else {
            changed = true
            line.copy(translation = match.translation, romanization = match.romanization)
        }
    }
    return SpwLyricsLineMatchResult(if (changed) document.copy(lines = updated) else document, matched)
}

private fun normalizedText(value: String): String =
    value.trim().replace(WHITESPACE, " ")

private fun CompositeData.text(key: String): String =
    if (containsKey(key)) get(key) as? String ?: "" else ""

private fun CompositeData.number(key: String): Long =
    if (containsKey(key)) (get(key) as? Number)?.toLong() ?: 0L else 0L

private val WHITESPACE = Regex("\\s+")
