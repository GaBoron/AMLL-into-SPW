package io.github.gaboron.amllspw.telemetry

import com.google.gson.JsonObject

internal class Protocol(pv: String, sv: String, channel: String = "") {
    private val version = Regex("[a-zA-Z0-9.+_-]{1,32}")
    private val plugin = pv.takeIf(version::matches) ?: "unknown"
    private val host = sv.takeIf(version::matches) ?: "unknown"
    private val distribution = when (channel) {
        "Steam" -> "steam"
        "MS" -> "ms_store"
        else -> "unknown"
    }
    private val os = when {
        System.getProperty("os.name").startsWith("Windows 11") -> "win11"
        System.getProperty("os.name").startsWith("Windows 10") -> "win10"
        System.getProperty("os.name") == "Linux" -> "linux"
        else -> "unknown"
    } + System.getProperty("os.version").takeWhile { it.isDigit() || it == '.' }.take(14)
        .let { if (it.isBlank()) "" else "-$it" }

    private fun common(state: State, data: Daily) = JsonObject().apply {
        addProperty("v", 2)
        addProperty("p", "amll-into-spw")
        addProperty("id", state.id)
        addProperty("d", data.day)
        addProperty("pv", plugin)
        addProperty("sv", host)
        addProperty("os", os)
        addProperty("ch", distribution)
        addProperty("gpu", data.gpu)
        addProperty("ren", data.backend)
    }

    fun fault(state: State, code: Fault) = common(state, state.current).apply { addProperty("code", code.name) }

    fun report(state: State, data: Daily) = common(state, data).apply {
        addProperty("seq", 1)
        addProperty("new", if (data.day == state.created) 1 else 0)
        addProperty("run", data.run)
        addProperty("up_s", data.up / 1_000_000_000)
        addProperty("vis_s", data.visible / 1_000_000_000)
        addProperty("ly_s", data.lyrics / 1_000_000_000)
        addProperty("f_on", data.enabled)
        addProperty("f_use", data.used)
        addProperty("styles", data.styles)
        if (data.init > 0) addProperty("init_ms", data.init)
        if (data.first > 0) addProperty("f1_ms", data.first)
        if (data.hz > 0) addProperty("hz", data.hz)
        if (data.dpi > 0) addProperty("dpi", data.dpi)
        addProperty("hv", 1)
        val groups = JsonObject()
        for (mode in Mode.entries) {
            val samples = data.perf[mode.ordinal]
            if (samples.n == 0) continue
            groups.add(mode.name, JsonObject().apply {
                addProperty("n", samples.n)
                addProperty("ms", maxOf(1L, samples.nanos / 1_000_000))
                addProperty("drop", samples.drop)
                addProperty("budget_n", samples.budget_n)
                add("h", com.google.gson.JsonArray().apply { samples.h.forEach { add(it) } })
            })
        }
        if (groups.size() > 0) add("perf", groups)
        counters("err", Fault.entries, data.errors)
        counters("fb", Fallback.entries, data.fallbacks)
    }

    private fun JsonObject.counters(key: String, entries: List<Enum<*>>, counts: IntArray) {
        val obj = JsonObject()
        entries.forEachIndexed { i, entry -> if (counts[i] > 0) obj.addProperty(entry.name, counts[i]) }
        if (obj.size() > 0) add(key, obj)
    }
}
