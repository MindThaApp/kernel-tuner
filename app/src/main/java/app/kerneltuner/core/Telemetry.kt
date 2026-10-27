package app.kerneltuner.core

import java.util.Locale

/** One reading of everything the status notification and heat guard can show. Null = not available on this phone. */
data class Reading(
    val cpuLoadPct: Int? = null,
    val clusterMhz: List<Pair<String, Int>> = emptyList(),
    val gpuMhz: Int? = null,
    val gpuLoadPct: Int? = null,
    val cpuTempC: Double? = null,
    val gpuTempC: Double? = null,
    val battTempC: Double? = null,
    val battPct: Int? = null,
    val charging: Boolean = false,
    /** Signed in the sense of "into the battery"; magnitude only is trusted, see [direction]. */
    val currentMa: Int? = null,
    val voltageMv: Int? = null,
) {
    /** Watts through the battery (always positive). An estimate: current times voltage. */
    val powerW: Double? get() = if (currentMa == null || voltageMv == null) null else Math.abs(currentMa) * voltageMv / 1_000_000.0
}

object Telemetry {
    /** Kernels report the battery temperature in tenths of a degree. Returns null for nonsense. */
    fun battTempC(raw: String?): Double? {
        val v = raw?.trim()?.toIntOrNull() ?: return null
        val c = v / 10.0
        return c.takeIf { it > -20 && it < 120 }
    }

    /** current_now is micro-amps on most phones and milli-amps on some Samsung kernels. Returns whole mA, always positive. */
    fun currentMa(raw: String?): Int? {
        val v = raw?.trim()?.toLongOrNull() ?: return null
        val a = Math.abs(v)
        return (if (a >= 20_000) a / 1000 else a).toInt()
    }

    /** voltage_now is micro-volts on most phones, milli-volts on a few. Returns mV. */
    fun voltageMv(raw: String?): Int? {
        val v = raw?.trim()?.toLongOrNull() ?: return null
        val a = Math.abs(v)
        val mv = if (a >= 100_000) a / 1000 else a
        return mv.toInt().takeIf { it in 2000..6000 }
    }

    /** Busy share between two reads of the first line of /proc/stat. Null until there are two reads. */
    fun cpuLoadPct(prev: LongArray?, cur: LongArray?): Int? {
        if (prev == null || cur == null) return null
        val dt = cur[0] - prev[0]
        val di = cur[1] - prev[1]
        if (dt <= 0) return null
        return (100 * (dt - di) / dt).toInt().coerceIn(0, 100)
    }

    /** "cpu  user nice system idle iowait irq softirq steal ..." -> [total, idle]. */
    fun parseStat(line: String?): LongArray? {
        val p = line?.trim()?.split(Regex("\\s+")) ?: return null
        if (p.size < 5 || p[0] != "cpu") return null
        val n = p.drop(1).mapNotNull { it.toLongOrNull() }
        if (n.size < 4) return null
        val idle = n[3] + (n.getOrNull(4) ?: 0)
        return longArrayOf(n.take(8).sum(), idle)
    }

    private fun f1(v: Double) = String.format(Locale.US, "%.1f", v)

    /** Compact text for the small status-bar icon, at most 3 characters. */
    fun iconText(f: IconField, r: Reading): String? = when (f) {
        IconField.NONE -> null
        IconField.CPU_LOAD -> r.cpuLoadPct?.toString()
        IconField.CPU_TEMP -> r.cpuTempC?.let { Math.round(it).toString() }
        IconField.BATT_TEMP -> r.battTempC?.let { Math.round(it).toString() }
        IconField.BATT_PCT -> r.battPct?.toString()
        IconField.POWER -> r.powerW?.let { if (it >= 10) Math.round(it).toString() else f1(it) }
        IconField.CURRENT -> r.currentMa?.let { if (it >= 1000) "${it / 1000}.${(it % 1000) / 100}A" else it.toString() }
    }?.take(4)

    /** One line per selected field, in a fixed order. */
    fun lines(fields: Set<String>, r: Reading): List<String> {
        val out = ArrayList<String>()
        fun on(f: NotifField) = f.name in fields
        if (on(NotifField.CPU_LOAD)) out += "Processor load: " + (r.cpuLoadPct?.let { "$it %" } ?: "-")
        if (on(NotifField.CPU_FREQ)) out += "Processor speed: " + (if (r.clusterMhz.isEmpty()) "-" else r.clusterMhz.joinToString("  ") { "${it.first} ${it.second} MHz" })
        if (on(NotifField.GPU)) out += "Graphics: " + listOfNotNull(r.gpuLoadPct?.let { "$it %" }, r.gpuMhz?.let { "$it MHz" }).ifEmpty { listOf("-") }.joinToString("  ")
        if (on(NotifField.CPU_TEMP)) out += "Processor temp: " + (r.cpuTempC?.let { f1(it) + " C" } ?: "-")
        if (on(NotifField.GPU_TEMP)) out += "Graphics temp: " + (r.gpuTempC?.let { f1(it) + " C" } ?: "-")
        if (on(NotifField.BATT_TEMP)) out += "Battery temp: " + (r.battTempC?.let { f1(it) + " C" } ?: "-")
        if (on(NotifField.BATT_PCT)) out += "Battery: " + (r.battPct?.let { "$it %" } ?: "-")
        if (on(NotifField.POWER)) out += (if (r.charging) "Charging (estimate): " else "Using (estimate): ") + (r.powerW?.let { f1(it) + " W" } ?: "-")
        if (on(NotifField.CURRENT)) out += (if (r.charging) "Charge current: " else "Discharge current: ") + (r.currentMa?.let { "$it mA" } ?: "-")
        return out
    }

    /** Short one-line summary for the collapsed notification. */
    fun title(fields: Set<String>, r: Reading): String {
        val p = ArrayList<String>()
        fun on(f: NotifField) = f.name in fields
        if (on(NotifField.CPU_LOAD)) r.cpuLoadPct?.let { p += "CPU $it%" }
        if (on(NotifField.CPU_FREQ)) r.clusterMhz.maxByOrNull { it.second }?.let { p += "${it.second} MHz" }
        if (on(NotifField.GPU)) r.gpuLoadPct?.let { p += "GPU $it%" }
        if (on(NotifField.CPU_TEMP)) r.cpuTempC?.let { p += "CPU ${Math.round(it)} C" }
        if (on(NotifField.GPU_TEMP)) r.gpuTempC?.let { p += "GPU ${Math.round(it)} C" }
        if (on(NotifField.BATT_TEMP)) r.battTempC?.let { p += "Batt ${f1(it)} C" }
        if (on(NotifField.BATT_PCT)) r.battPct?.let { p += "$it%" }
        if (on(NotifField.POWER)) r.powerW?.let { p += (if (r.charging) "+" else "-") + f1(it) + " W" }
        if (on(NotifField.CURRENT)) r.currentMa?.let { p += (if (r.charging) "+" else "-") + "$it mA" }
        return p.joinToString("  |  ").ifEmpty { "Kernel Tuner status" }
    }
}
