package io.github.gaboron.amllspw.telemetry

import androidx.compose.runtime.mutableStateOf
import com.google.gson.JsonObject
import io.github.gaboron.amllspw.diagnostics.DiagnosticFiles
import java.awt.EventQueue
import java.net.URI
import java.net.http.*
import java.time.*
import java.util.concurrent.*

internal object Telemetry {
    @Volatile var service: TelemetryService? = null
    val session = mutableStateOf<Metrics?>(null)
    val active get() = service?.metrics?.takeIf { it.alive }

    fun fault(code: Fault, fallback: Fallback? = null) {
        runCatching { service?.fault(code, fallback) }
    }
}

internal class TelemetryService(pv: String, sv: String, channel: String,
    private val store: Storage = TelemetryStore(DiagnosticFiles.defaultRoot().resolve("telemetry")),
    private val transport: Transport = Transport()
) : AutoCloseable {
    private val protocol = Protocol(pv, sv, channel)
    private val worker = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "amll-telemetry").apply { isDaemon = true }
    }
    private val dialog by lazy { PrivacyDialog(::decide) }
    private var state: State? = null
    private var decision: Boolean? = null
    private var clearing = false
    private var sending = false
    private var startupDone = false
    private var severe: Fault? = null
    @Volatile private var closed = false
    @Volatile private var revoked = false
    @Volatile var metrics: Metrics? = null
        private set

    private fun submit(block: () -> Unit) {
        runCatching { worker.execute { runCatching(block) } }
    }

    internal fun checkpoint() = worker.submit { maintain() }

    fun start() {
        submit {
            decision = store.decision()
            if (decision == true) activate() else {
                clearing = decision == false
                store.purge()
                clearing = false
            }
        }
        worker.scheduleWithFixedDelay({ runCatching { maintain() } }, 30, 30, TimeUnit.SECONDS)
    }

    fun installed(elapsedMs: Long) = submit {
        if (closed) return@submit
        startupDone = true
        metrics?.let { m ->
            m.options(currentOptions())
            synchronized(m) {
                m.daily.run = minOf(1000, m.daily.run + 1)
                if (m.daily.init == 0) m.daily.init = elapsedMs.coerceIn(1,600000).toInt()
            }
        }
        if (decision == null) show()
        maintain()
    }

    fun show() = submit {
        val enabled = decision == true && !revoked
        val policy = PrivacySettings.readPolicy()
        EventQueue.invokeLater { if (!closed) runCatching { dialog.show(enabled, policy) } }
    }

    private fun currentOptions() = runCatching {
        io.github.gaboron.amllspw.host.AmllPlugin.current?.preferences?.options?.value?.let(Feature::enabled)
    }.getOrNull() ?: 0

    private fun activate() {
        if (closed || revoked) return
        val today = LocalDate.now(ZoneOffset.UTC)
        val value = try {
            store.load(today.toString())
        } catch (bad: com.google.gson.JsonParseException) {
            store.purge()
            State(today.toString())
        }
        state = value
        val session = Metrics(value.current.snapshot())
        metrics = session
        session.options(currentOptions())
        roll(value, session, today)
        store.save(value)
        if (!closed && !revoked) Telemetry.session.value = session
    }

    fun decide(enable: Boolean) {
        if (closed) return
        if (!enable) {
            revoked = true
            metrics?.alive = false
            Telemetry.session.value = null
            transport.cancel()
        }
        submit {
            if (!enable) {
                decision = false
                sending = false
                state = null
                metrics = null
                severe = null
                clearing = true
                clear()
            } else if (!closed && (decision != true || metrics == null)) {
                if (clearing) clear()
                store.purge()
                store.decide(true)
                decision = true
                revoked = false
                activate()
            }
        }
    }

    private fun clear() {
        try { store.decide(false) } finally { store.purge() }
        clearing = false
    }

    fun startupFailure(code: Fault) = submit {
        if (!revoked && store.decision() == true) {
            val s = state ?: store.load(LocalDate.now(ZoneOffset.UTC).toString())
            val m = metrics ?: Metrics(s.current.snapshot())
            roll(s,m,LocalDate.now(ZoneOffset.UTC))
            m.fault(code,null)
            s.current = m.snapshot()
            state = s
            metrics = m
            val attempt = s.faultDay != s.current.day && System.currentTimeMillis() >= s.backoff
            if (attempt) s.faultDay = s.current.day
            store.save(s)
            if (attempt) transport.post("fault",protocol.fault(s,code).toString(),{ !revoked }) { _,_ -> }
        }
    }

    fun fault(code: Fault, fallback: Fallback?) {
        val current = metrics?.takeIf { it.alive } ?: return
        current.fault(code, fallback)
        if (code.severe && (fallback == null || fallback == Fallback.page_host)) submit {
            if (metrics === current && current.alive) {
                severe = code
                maintain()
            }
        }
    }

    private fun roll(s: State, m: Metrics, today: LocalDate) {
        val now = System.nanoTime()
        if (s.current.day < today.toString()) {
            val midnight = now - LocalTime.now(ZoneOffset.UTC).toNanoOfDay()
            val old = m.rotate(Daily(today.toString()), midnight)
            s.queue.add(Pending(old.day, protocol.report(s,old)))
        }
        m.tick(now)
        s.current = m.snapshot()
        s.trim(today)
    }

    private fun maintain() {
        if (clearing) return clear()
        val s = state ?: return
        val m = metrics ?: return
        if (revoked) return
        roll(s,m,LocalDate.now(ZoneOffset.UTC))
        store.save(s)
        val now = System.currentTimeMillis()
        if (closed || revoked || now < s.backoff || sending || transport.busy()) return
        val fault = severe
        severe = null
        if (fault != null && s.faultDay != s.current.day) {
            s.faultDay = s.current.day
            store.save(s)
            send(s, null, protocol.fault(s,fault))
        } else if (startupDone) {
            val item = s.queue.firstOrNull { it.retry <= now } ?: return
            if (item.payload.get("id").asString != s.id) s.queue.remove(item)
            else send(s,item,item.payload)
        }
    }

    private fun send(s: State, item: Pending?, body: JsonObject) {
        val json = body.toString()
        if (json.toByteArray().size > 4096) {
            if (item != null) s.queue.remove(item)
            return
        }
        sending = true
        transport.post(if (item == null) "fault" else "report", json, { !closed && !revoked }) { status, wait ->
            submit {
                if (s !== state || revoked) return@submit
                sending = false
                val now = System.currentTimeMillis()
                if (status == 429 || status == 503) s.backoff = now + wait.coerceIn(1,86400) * 1000L
                if (item != null) {
                    val retryable = status == 0 || status == 408 || status == 429 || status >= 500
                    item.attempts++
                    if (!retryable || item.attempts >= 5) s.queue.remove(item)
                    else item.retry = maxOf(s.backoff, now + (60_000L shl (item.attempts - 1)) +
                        ThreadLocalRandom.current().nextLong(30_000))
                }
                store.save(s)
            }
        }
    }

    override fun close() {
        closed = true
        metrics?.alive = false
        if (Telemetry.session.value === metrics) Telemetry.session.value = null
        transport.cancel()
        EventQueue.invokeLater { dialog.close() }
        submit { maintain() }
        worker.shutdown()
    }
}

internal open class Transport {
    private val client by lazy { HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build() }
    private var request: CompletableFuture<*>? = null
    @Synchronized fun busy() = request != null
    @Synchronized fun cancel() { request?.cancel(true) }

    open fun post(path: String, json: String, permitted: () -> Boolean, done: (Int,Long) -> Unit) {
        runCatching {
            val http = client
            val message = HttpRequest.newBuilder(URI.create("https://spw-telemetry-ingest.spw-telemetry.workers.dev/v1/$path"))
                .timeout(Duration.ofSeconds(8)).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build()
            synchronized(this) {
                if (!permitted()) return
                val future = http.sendAsync(message,HttpResponse.BodyHandlers.discarding())
                request = future
                future.whenComplete { response, _ ->
                    done(response?.statusCode() ?: 0,
                        response?.headers()?.firstValue("Retry-After")?.orElse("")?.toLongOrNull() ?: 3600)
                    synchronized(this) { request = null }
                }
            }
        }.onFailure { done(0,0) }
    }
}
