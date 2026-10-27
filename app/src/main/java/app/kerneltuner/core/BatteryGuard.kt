package app.kerneltuner.core

import app.kerneltuner.hw.CpuCluster
import app.kerneltuner.hw.Hardware

/**
 * Battery heat guard, pure logic. Level 0 = off, 1 = mild cap, 2 = strong cap, 3 = minimum speed.
 * It only ever LOWERS CPU speed, through the same limits the rest of the app writes (see Reconciler.effective).
 */
object BatteryGuard {
    const val MILD_PCT = 75
    const val STRONG_PCT = 50

    /** Next level for [tempC]. Goes up as soon as a threshold is reached, down only after dropping [MonitorConfig.hystC] below it. */
    fun level(tempC: Double, prev: Int, c: MonitorConfig): Int {
        val t = intArrayOf(0, c.mildC, c.strongC, c.maxC)
        var l = prev.coerceIn(0, 3)
        while (l < 3 && tempC >= t[l + 1]) l++
        while (l > 0 && tempC < t[l] - c.hystC) l--
        return l
    }

    /** Highest allowed speed (kHz) for a cluster at [level], or null when not capped. Always a real table step. */
    fun capKhz(c: CpuCluster, level: Int): Int? {
        val pct = when (level) {
            1 -> MILD_PCT
            2 -> STRONG_PCT
            3 -> return c.hwMinKhz
            else -> return null
        }
        val want = c.hwMaxKhz.toLong() * pct / 100
        return c.freqs.lastOrNull { it <= want } ?: c.hwMinKhz
    }

    fun describe(level: Int, c: MonitorConfig) = when (level) {
        1 -> "Mild cap: processor held to ${MILD_PCT}% speed (battery at ${c.mildC} C or more)"
        2 -> "Strong cap: processor held to ${STRONG_PCT}% speed (battery at ${c.strongC} C or more)"
        3 -> "Minimum speed (battery at ${c.maxC} C or more)"
        else -> "Off: battery is cool enough"
    }
}
