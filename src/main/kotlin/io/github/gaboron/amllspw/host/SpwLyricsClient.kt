package io.github.gaboron.amllspw.host

import io.github.gaboron.amllspw.diagnostics.AmllLog
import io.github.gaboron.amllspw.interop.TrackIdentity
import io.github.gaboron.amllspw.lyrics.LyricDocument
import io.github.gaboron.amllspw.lyrics.LyricLine
import io.github.gaboron.amllspw.lyrics.LyricSource
import io.github.gaboron.amllspw.lyrics.LyricWord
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
    val background: Boolean = false,
    val agent: String = "",
)

internal data class SpwLyricsVersion(
    val sessionId: String,
    val trackRevision: Long,
    val revision: Long,
    val status: String,
    val updating: Boolean = false,
)

internal data class SpwLyricsSnapshot(
    val offsetMs: Long,
    val lines: List<SpwLyricsLine>,
    val sessionId: String = "",
    val revision: Long = 0L,
    val trackRevision: Long = 0L,
    val status: String = "ready",
    val updating: Boolean = false,
    val origin: String = "",
    val source: String = "",
    val sourceName: String = "",
    val format: String = "",
    val ttml: String = "",
    val spl: String = "",
) {
    val version: SpwLyricsVersion get() = SpwLyricsVersion(sessionId, trackRevision, revision, status, updating)
}

internal data class SpwLyricsResult(
    val document: LyricDocument,
    val offsetMs: Long,
)

/** Reads current lyrics and structured line metadata from SPW Lyrics via process-local JMX (JDK types only). */
internal class SpwLyricsClient(
    private val server: MBeanServer = ManagementFactory.getPlatformMBeanServer(),
) {
    fun read(expected: TrackIdentity): SpwLyricsSnapshot? = runCatching {
        val data = readMatchingData(expected) ?: return null
        val rawLines = data.get("lines") as? Array<*>
        val lines = rawLines?.mapNotNull { item ->
            val row = item as? CompositeData ?: return@mapNotNull null
            SpwLyricsLine(
                startMs = row.number("startMs"),
                endMs = row.number("endMs"),
                text = row.text("text"),
                translation = row.text("translation"),
                romanization = row.text("romanization"),
                background = row.flag("background"),
                agent = row.text("agent"),
            )
        }.orEmpty()
        SpwLyricsSnapshot(
            offsetMs = data.number("offsetMs"),
            lines = lines,
            sessionId = data.text("sessionId"),
            revision = data.number("revision"),
            trackRevision = data.number("trackRevision"),
            status = data.text("status"),
            updating = data.flag("updating"),
            origin = data.text("origin"),
            source = data.text("source"),
            sourceName = data.text("sourceName"),
            format = data.text("format"),
            ttml = data.text("ttml"),
            spl = data.text("spl"),
        )
    }.onFailure {
        AmllLog.debug { "SPW Lyrics 歌词读取失败 type=${it.javaClass.simpleName}" }
    }.getOrNull()

    fun readVersion(expected: TrackIdentity): SpwLyricsVersion? = runCatching {
        val data = readMatchingData(expected) ?: return null
        SpwLyricsVersion(
            sessionId = data.text("sessionId"),
            trackRevision = data.number("trackRevision"),
            revision = data.number("revision"),
            status = data.text("status"),
            updating = data.flag("updating"),
        )
    }.onFailure {
        AmllLog.debug { "SPW Lyrics 版本读取失败 type=${it.javaClass.simpleName}" }
    }.getOrNull()

    private fun readMatchingData(expected: TrackIdentity): CompositeData? {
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
        if (data.text("playbackProvider").isNotEmpty() && !expected.id.startsWith("external:")) return null
        val track = TrackIdentity(data.text("trackId"), data.text("path"))
        if (!track.matches(expected)) return null
        return data
    }

    internal companion object {
        val NAME = ObjectName("dev.gaboron.spw:type=Lyrics,version=1")
    }
}

/**
 * Resolves a full lyric document from SPW Lyrics when available (TTML, SPL/LRC/plain, or explicit empty).
 * Returns null for loading / following_host / unavailable / unparseable snapshots so callers fall back to SPW.
 */
internal fun resolveSpwLyricsDocument(
    snapshot: SpwLyricsSnapshot,
    durationMs: Long,
    parseTtml: (String) -> LyricDocument?,
    parseSpl: (String, Long) -> LyricDocument,
): SpwLyricsResult? {
    if (snapshot.status == "empty") {
        return SpwLyricsResult(LyricDocument.EMPTY.copy(source = LyricSource.SPW_LYRICS), 0L)
    }
    if (snapshot.status != "ready") return null

    if (snapshot.ttml.isNotBlank()) {
        parseTtml(snapshot.ttml)?.let { parsed ->
            return SpwLyricsResult(parsed.copy(source = LyricSource.SPW_LYRICS), snapshot.offsetMs)
        }
    }

    if (snapshot.spl.isNotBlank()) {
        val parsed = parseSpl(snapshot.spl, durationMs)
        if (parsed.lines.isNotEmpty()) {
            val enriched = applySpwLyricsLineTypes(parsed, snapshot).document.copy(source = LyricSource.SPW_LYRICS)
            return SpwLyricsResult(enriched, snapshot.offsetMs)
        }
    }

    if (snapshot.lines.isNotEmpty()) {
        val fallbackDuration = durationMs.coerceAtLeast(1L)
        val built = snapshot.lines.mapIndexedNotNull { index, row ->
            if (row.text.isBlank()) return@mapIndexedNotNull null
            val start = row.startMs.coerceAtLeast(0L)
            val end = if (row.endMs > start) row.endMs else maxOf(start, fallbackDuration)
            LyricLine(
                startMs = start,
                endMs = end,
                words = listOf(LyricWord(row.text, start, end, timed = false)),
                translation = row.translation,
                romanization = row.romanization,
                agent = row.agent,
                background = row.background,
                group = index,
            )
        }
        if (built.isNotEmpty()) {
            return SpwLyricsResult(
                LyricDocument(built, LyricDocument.Origin.LRC, source = LyricSource.SPW_LYRICS),
                snapshot.offsetMs,
            )
        }
    }

    return null
}

internal data class SpwLyricsLineMatchResult(
    val document: LyricDocument,
    val matchedIndices: Set<Int>,
)

/**
 * Applies authoritative translation/romanization/vocal roles from SPW Lyrics BEFORE any heuristic
 * secondary splitting. Matched lines always trust the API, even when romanization is blank.
 */
internal fun applySpwLyricsLineTypes(document: LyricDocument, snapshot: SpwLyricsSnapshot): SpwLyricsLineMatchResult {
    val apiLines = snapshot.lines
    if (apiLines.isEmpty()) return SpwLyricsLineMatchResult(document, emptySet())
    val byKey = HashMap<String, MutableList<Int>>(apiLines.size * 2)
    for (i in apiLines.indices) {
        val k = normalizedText(apiLines[i].text)
        if (k.isNotEmpty()) byKey.getOrPut(k) { ArrayList(2) }.add(i)
    }
    val used = BooleanArray(apiLines.size)
    val matched = mutableSetOf<Int>()
    var changed = false
    val updated = document.lines.mapIndexed { index, line ->
        val key = normalizedText(line.text)
        if (key.isEmpty()) return@mapIndexed line
        val candidates = byKey[key] ?: return@mapIndexed line
        var bestIndex = -1
        var bestDelta = Long.MAX_VALUE
        for (i in candidates) {
            if (used[i]) continue
            val candidate = apiLines[i]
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
        val nextBackground = line.background || match.background
        val nextAgent = if (line.agent.isNotBlank()) line.agent else match.agent
        if (line.translation == match.translation &&
            line.romanization == match.romanization &&
            line.background == nextBackground &&
            line.agent == nextAgent
        ) {
            line
        } else {
            changed = true
            line.copy(
                translation = match.translation,
                romanization = match.romanization,
                background = nextBackground,
                agent = nextAgent,
            )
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

private fun CompositeData.flag(key: String): Boolean =
    if (containsKey(key)) get(key) as? Boolean ?: false else false

private val WHITESPACE = Regex("\\s+")
