package io.github.gaboron.amllspw.telemetry

import com.google.gson.Gson
import com.google.gson.JsonObject
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.*
import java.nio.file.StandardOpenOption.*
import java.time.LocalDate
import java.util.UUID

internal class Pending(val day: String, val payload: JsonObject, var attempts: Int = 0, var retry: Long = 0)
internal class State(val created: String, val id: String = UUID.randomUUID().toString()) {
    var current = Daily(created)
    val queue = mutableListOf<Pending>()
    var faultDay = ""
    var backoff = 0L

    fun trim(today: LocalDate) {
        queue.removeIf { LocalDate.parse(it.day) < today.minusDays(13) || it.attempts >= 5 }
        while (queue.size > 14 || queue.sumOf { gson.toJson(it).toByteArray().size + 1 } >= 65536)
            queue.removeAt(0)
    }
}

private val gson = Gson()

// Only the background worker touches these files. A declined decision is also a durable purge marker.
internal interface Storage {
    fun decision(): Boolean?
    fun load(today: String): State
    fun save(value: State)
    fun decide(enabled: Boolean)
    fun purge()
}

internal class TelemetryStore(private val root: Path) : Storage {
    private val consent = root.resolve("consent")
    private val state = root.resolve("state.json")
    private val pending = root.resolve("state.tmp")

    private fun checkRoot() {
        check(!Files.isSymbolicLink(root.parent) && !Files.isSymbolicLink(root))
    }

    override fun decision(): Boolean? {
        checkRoot()
        return when {
            Files.notExists(consent, NOFOLLOW_LINKS) -> null
            !Files.isRegularFile(consent, NOFOLLOW_LINKS) -> false
            else -> Files.readString(consent) == "enabled"
        }
    }

    override fun load(today: String): State {
        checkRoot()
        if (Files.notExists(state, NOFOLLOW_LINKS)) return State(today)
        check(Files.isRegularFile(state, NOFOLLOW_LINKS) && Files.size(state) <= 131072)
        return gson.fromJson(Files.readString(state), State::class.java).also {
            check(UUID.fromString(it.id).version() == 4)
            LocalDate.parse(it.current.day)
        }
    }

    override fun save(value: State) = write(state, pending, gson.toJson(value))
    override fun decide(enabled: Boolean) = write(consent, root.resolve("consent.tmp"), if (enabled) "enabled" else "declined")

    private fun write(path: Path, tmp: Path, value: String) {
        checkRoot()
        Files.createDirectories(root)
        Files.writeString(tmp, value, CREATE, WRITE, TRUNCATE_EXISTING, NOFOLLOW_LINKS)
        Files.move(tmp, path, ATOMIC_MOVE, REPLACE_EXISTING)
    }

    override fun purge() {
        checkRoot()
        Files.deleteIfExists(pending)
        Files.deleteIfExists(state)
    }
}
