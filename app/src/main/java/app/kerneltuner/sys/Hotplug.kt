package app.kerneltuner.sys

import app.kerneltuner.hw.SysFs

/**
 * Helpers for CPU cores the system has hotplugged off. A core that is offline has no cpufreq directory, so its
 * limits can neither be read nor written. The cpufreq policy of a cluster is shared by all its cores, so it is
 * enough to have one core of the cluster online while writing.
 */
object Hotplug {
    private const val CPU = "/sys/devices/system/cpu"

    /** Core groups that share a cpufreq policy, remembered from hardware detection. */
    @Volatile var groups: List<List<Int>> = emptyList()

    fun groupOf(cpu: Int): List<Int> = groups.firstOrNull { cpu in it } ?: listOf(cpu)

    fun dir(cpu: Int) = "$CPU/cpu$cpu/cpufreq"

    /** A core of [cpus] whose cpufreq directory exists right now, or null. */
    fun liveDir(fs: SysFs, cpus: List<Int>): String? = cpus.map { dir(it) }.firstOrNull { fs.exists(it) }

    /**
     * Makes sure at least one core of [cpus] is online (brings the first one up if the whole group is off).
     * The system may take it offline again a moment later; callers write straight away.
     */
    fun wake(fs: SysFs, cpus: List<Int>): String? {
        liveDir(fs, cpus)?.let { return it }
        if (!Root.available()) return null
        for (n in cpus) {
            if (n == 0) continue
            Root.run("echo 1 > '$CPU/cpu$n/online' 2>/dev/null")
            repeat(10) {
                if (fs.exists(dir(n))) return dir(n)
                Thread.sleep(50)
            }
            liveDir(fs, cpus)?.let { return it }
        }
        return null
    }
}
