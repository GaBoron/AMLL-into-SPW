package io.github.gaboron.amllspw.telemetry

import java.net.URI
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread

/** SPW's runtime includes HTTPS in java.base, but does not ship java.net.http. */
internal open class Transport {
    private val request = AtomicReference<HttpsURLConnection?>()

    fun busy() = request.get() != null

    fun cancel() {
        val active = request.getAndSet(null) ?: return
        // disconnect may wait on a socket lock. Revocation must not block AWT.
        runCatching {
            thread(isDaemon = true, name = "amll-telemetry-cancel") { runCatching { active.disconnect() } }
        }
    }

    open fun post(path: String, json: String, permitted: () -> Boolean, done: (Int, Long) -> Unit) {
        runCatching {
            val target = URI.create("https://spw-telemetry-ingest.spw-telemetry.workers.dev/v1/$path")
            val connection = target.toURL().openConnection() as HttpsURLConnection
            if (!request.compareAndSet(null, connection)) return done(0, 0)
            try {
                thread(isDaemon = true, name = "amll-telemetry-https") {
                    val result = try {
                        runCatching { send(connection, json, permitted) }.getOrNull()
                    } finally {
                        request.compareAndSet(connection, null)
                        runCatching { connection.disconnect() }
                    }
                    done(result?.first ?: 0, result?.second ?: 3600)
                }
            } catch (failure: Throwable) {
                request.compareAndSet(connection, null)
                throw failure
            }
        }.onFailure { done(0, 0) }
    }

    private fun send(connection: HttpsURLConnection, json: String, permitted: () -> Boolean): Pair<Int, Long>? {
        val bytes = json.toByteArray()
        with(connection) {
            connectTimeout = 4000
            readTimeout = 8000
            instanceFollowRedirects = false
            useCaches = false
            doOutput = true
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json")
            setFixedLengthStreamingMode(bytes.size)
            if (request.get() !== this || !permitted()) return null
            outputStream.use {
                if (request.get() !== connection || !permitted()) return null
                it.write(bytes)
            }
            return responseCode to getHeaderFieldLong("Retry-After", 3600)
        }
    }
}
