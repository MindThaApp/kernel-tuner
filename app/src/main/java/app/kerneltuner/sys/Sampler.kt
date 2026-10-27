package app.kerneltuner.sys

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import app.kerneltuner.core.IconField
import app.kerneltuner.core.MonitorConfig
import app.kerneltuner.core.NotifField
import app.kerneltuner.core.Reading
import app.kerneltuner.core.Telemetry
import app.kerneltuner.hw.DiskFs
import app.kerneltuner.hw.GpuDetector
import app.kerneltuner.hw.GpuKind
import app.kerneltuner.hw.Hardware
import app.kerneltuner.hw.SysFs
import app.kerneltuner.hw.ThermalCategory
import app.kerneltuner.hw.ThermalDetector

/** Fixed path -> value map, so existing parsers can run on one batched read. */
private class MapFs(private val m: Map<String, String>) : SysFs {
    override fun read(path: String) = m[path]
    override fun list(path: String) = emptyList<String>()
    override fun exists(path: String) = m.containsKey(path)
}

/**
 * Reads only what the chosen fields need, all in ONE root shell call per sample (the app cannot read /proc/stat
 * on current Android without root). Keeps the previous CPU counters to compute load.
 */
class Sampler(private val ctx: Context, private val hw: Hardware) {
    companion object {
        const val BATT = "/sys/class/power_supply/battery"
        const val STAT = "/proc/stat"
        /** Just the battery temperature, for the heat guard. */
        fun battTempC(ctx: Context, fs: SysFs): Double? =
            Telemetry.battTempC(fs.read("$BATT/temp")) ?: sticky(ctx)?.let { i ->
                val t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                if (t == Int.MIN_VALUE) null else (t / 10.0).takeIf { it > -20 && it < 120 }
            }

        fun sticky(ctx: Context): Intent? = try { ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) } catch (_: Throwable) { null }
    }

    private var prevStat: LongArray? = null
    private val direct = DiskFs()

    private fun paths(cfg: MonitorConfig): List<String> {
        val ps = LinkedHashSet<String>()
        val icon = cfg.icon
        fun want(f: NotifField, i: IconField? = null) = cfg.has(f) || (i != null && icon == i)
        if (want(NotifField.CPU_LOAD, IconField.CPU_LOAD)) ps += STAT
        if (want(NotifField.CPU_FREQ)) hw.clusters.forEach { c -> c.cpus.forEach { ps += "/sys/devices/system/cpu/cpu$it/cpufreq/scaling_cur_freq" } }
        if (cfg.has(NotifField.GPU)) hw.gpu?.let { g ->
            if (g.kind == GpuKind.KGSL) ps += listOf("${g.path}/gpuclk", "${g.path}/devfreq/cur_freq", "${g.path}/gpu_busy_percentage")
            else ps += listOf("${g.path}/clock", "${g.path}/utilization")
        }
        if (want(NotifField.CPU_TEMP, IconField.CPU_TEMP)) hw.thermal.filter { it.category == ThermalCategory.CPU }.forEach { ps += "${it.path}/temp" }
        if (cfg.has(NotifField.GPU_TEMP)) hw.thermal.filter { it.category == ThermalCategory.GPU }.forEach { ps += "${it.path}/temp" }
        if (want(NotifField.BATT_TEMP, IconField.BATT_TEMP)) ps += "$BATT/temp"
        if (want(NotifField.POWER, IconField.POWER)) ps += listOf("$BATT/current_now", "$BATT/voltage_now")
        if (want(NotifField.CURRENT, IconField.CURRENT)) ps += "$BATT/current_now"
        return ps.toList()
    }

    private fun batch(ps: List<String>): Map<String, String> {
        if (ps.isEmpty()) return emptyMap()
        val out = HashMap<String, String>()
        // Files the app may read itself are read directly; only the rest goes through one su call.
        val rest = ArrayList<String>()
        for (p in ps) { val v = if (p == STAT) null else direct.read(p); if (v != null) out[p] = v else rest += p }
        if (rest.isNotEmpty() && Root.available()) {
            val cmd = "for p in ${rest.joinToString(" ") { "'$it'" }}; do printf '%s=' \"\$p\"; head -n1 \"\$p\" 2>/dev/null; echo; done"
            for (l in Root.run(cmd)) {
                val i = l.indexOf('=')
                if (i > 0 && i < l.length - 1) out[l.substring(0, i)] = l.substring(i + 1).trim()
            }
        }
        return out
    }

    fun sample(cfg: MonitorConfig): Reading {
        val m = batch(paths(cfg))
        val fs = MapFs(m)
        val stat = Telemetry.parseStat(m[STAT])
        val load = Telemetry.cpuLoadPct(prevStat, stat)
        if (stat != null) prevStat = stat

        val clusters = if (cfg.has(NotifField.CPU_FREQ)) hw.clusters.mapNotNull { c ->
            val top = c.cpus.mapNotNull { m["/sys/devices/system/cpu/cpu$it/cpufreq/scaling_cur_freq"]?.trim()?.toIntOrNull() }.maxOrNull()
            top?.let { c.label to Math.round(it / 1000.0).toInt() }
        } else emptyList()

        val gpu = if (cfg.has(NotifField.GPU)) hw.gpu?.let { GpuDetector.readState(fs, it) } else null
        fun hottest(cat: ThermalCategory) = hw.thermal.filter { it.category == cat }
            .mapNotNull { ThermalDetector.parseTempC(m["${it.path}/temp"]) }.maxOrNull()

        val st = sticky(ctx)
        val lvl = st?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = st?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = st?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val battT = Telemetry.battTempC(m["$BATT/temp"]) ?: st?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it != Int.MIN_VALUE }?.let { it / 10.0 }
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val curMa = Telemetry.currentMa(m["$BATT/current_now"]) ?: if (cfg.has(NotifField.POWER) || cfg.has(NotifField.CURRENT) || cfg.icon == IconField.POWER || cfg.icon == IconField.CURRENT)
            bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)?.takeIf { it != Int.MIN_VALUE && it != 0 }?.let { Telemetry.currentMa(it.toString()) } else null
        val mv = Telemetry.voltageMv(m["$BATT/voltage_now"]) ?: st?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)?.takeIf { it > 0 }

        return Reading(
            cpuLoadPct = load, clusterMhz = clusters,
            gpuMhz = gpu?.curMhz, gpuLoadPct = gpu?.loadPct,
            cpuTempC = hottest(ThermalCategory.CPU), gpuTempC = hottest(ThermalCategory.GPU),
            battTempC = battT,
            battPct = if (lvl >= 0 && scale > 0) lvl * 100 / scale else null,
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING,
            currentMa = curMa, voltageMv = mv,
        )
    }
}
