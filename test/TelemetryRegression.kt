package io.github.gaboron.amllspw.verify

import io.github.gaboron.amllspw.telemetry.*
import java.time.LocalDate

internal fun verifyTelemetry() {
    val policy = PrivacySettings.readPolicy().joinToString()
    check(listOf("播放与歌词","插件互通","剪贴板","诊断日志","匿名遥测").all { it in policy })
    for (decision in listOf(null, false, true)) {
        val prompt = ConsentPrompt()
        check(!prompt.claim(true, decision))
        prompt.uiReady = true
        check(!prompt.claim(false, decision))
        check(prompt.claim(true, decision) == (decision == null))
        check(!prompt.claim(true, decision))
    }
    verifyConsentAndRetries()
    val day = LocalDate.of(2026,12,22)
    val state = State(day.toString())
    val m = Metrics(state.current, 0)
    val probe = FrameProbe(m)
    m.visible(true,1,0)
    m.visible(true,1,1_000_000_000)
    m.visible(false,1,2_000_000_000)
    m.visible(true,-1,3_000_000_000)
    m.options(Feature.PAGE or Feature.VIDEO)
    m.use(Feature.PAGE, 1)
    probe.draw(Mode.flow,1,true,144,60)
    probe.draw(Mode.flow,16_666_668,true,144,60)
    probe.draw(Mode.flow,20_000_000,false,144,60)
    probe.draw(Mode.flow,8_000_000_000,true,144,60)
    probe.draw(Mode.flow,8_040_000_000,true,144,60)
    probe.draw(Mode.ly,8_080_000_000,true,0)
    probe.draw(Mode.ly,8_100_000_000,true,0)
    val old = m.rotate(Daily(day.plusDays(1).toString()),10_000_000_000)
    m.tick(12_000_000_000)
    check(m.daily.visible == 2_000_000_000L && m.daily.lyrics == 2_000_000_000L)
    val protocol = Protocol("1.3.2","unsafe/path")
    val report = protocol.report(state,old)
    check(report["vis_s"].asInt == 10 && report["ly_s"].asInt == 8)
    check(report["f_on"].asInt == 17 && report["f_use"].asInt == 1)
    val groups = report.getAsJsonObject("perf")
    val flow = groups.getAsJsonObject("flow")
    check(flow["drop"].asInt == 1 && flow["n"].asInt == 2)
    check(flow.getAsJsonArray("h")[8].asInt == 1)
    check(groups.getAsJsonObject("ly")["budget_n"].asInt == 0)
    check(report["sv"].asString == "unknown" && !report.has("cap") && !report.has("pn"))
    check(report.toString().toByteArray().size < 1024)
    check(state.id != State(state.created).id)
    for (i in 0..20) state.queue.add(Pending(day.minusDays(i.toLong()).toString(),report))
    state.trim(day)
    check(state.queue.size == 14)
    state.queue.first().attempts = 5
    state.trim(day)
    check(state.queue.size == 13)
    check(protocol.fault(state,Fault.core_load_fail)["code"].asString == "core_load_fail")
}

private class MemoryStore : Storage {
    var enabled: Boolean? = null
    var data: String? = null
    var blocked = false
    private val gson = com.google.gson.Gson()
    override fun decision() = enabled
    override fun load(today: String) = data?.let { gson.fromJson(it,State::class.java) } ?: State(today)
    override fun save(value: State) { data = gson.toJson(value) }
    override fun decide(enabled: Boolean) { this.enabled = enabled }
    override fun purge() {
        check(!blocked)
        data = null
    }
}

private fun verifyConsentAndRetries() {
    val store = MemoryStore()
    val paths = mutableListOf<String>()
    val offline = object : Transport() {
        override fun post(path: String, json: String, permitted: () -> Boolean, done: (Int,Long) -> Unit) {
            check(permitted())
            paths.add(path)
            done(0,0)
        }
    }
    fun TelemetryService.flush() = checkpoint().get(4,java.util.concurrent.TimeUnit.SECONDS)
    val day = LocalDate.now(java.time.ZoneOffset.UTC)
    val today = day.toString()
    TelemetryService("1.3.3","unknown","Steam",store,offline).use { client ->
        client.start()
        client.flush()
        check(store.data == null && store.enabled == null && client.metrics == null)
        client.decide(false)
        client.flush()
        check(store.enabled == false && store.data == null)
        client.decide(true)
        client.flush()
        val old = store.load(today)
        check(Protocol("1","2","Steam").report(old,old.current)["ch"].asString == "steam")
        repeat(3) { client.fault(Fault.page_mount_fail,Fallback.page_host) }
        client.flush()
        check(paths == listOf("fault") && store.load(today).faultDay == today)
        store.blocked = true
        client.decide(false)
        check(client.metrics?.alive != true)
        check(runCatching { client.flush() }.isFailure && store.enabled == false)
        store.blocked = false
        client.flush()
        check(store.data == null)
        client.decide(true)
        client.flush()
        check(store.load(today).id != old.id)
    }
    val second = MemoryStore()
    second.enabled = true
    second.save(State(day.minusDays(1).toString()))
    TelemetryService("1.3.3","unknown","MS",second,offline).use { client ->
        client.start()
        client.installed(10)
        client.flush()
        client.flush()
        val s = second.load(today)
        check(s.current.day == today && s.current.run == 1)
        check(s.queue.single().attempts == 1 && s.queue.single().retry > System.currentTimeMillis())
        check(paths == listOf("fault","report"))
    }
}
