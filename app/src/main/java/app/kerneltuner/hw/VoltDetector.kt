package app.kerneltuner.hw

/**
 * Finds the runtime voltage-offset nodes of the experimental kernels. A control exists only if its node does,
 * so older kernels show nothing.
 *  - Samsung: cluster0/1_volt_offset_uv (CPU, -100..+25 mV) and volt_offset_uv beside the Mali volt_table (GPU, -50..0 mV), 6.25 mV steps.
 *  - Moto: the CPR4 controller's volt_offset_mv (all steps, -75..+50 mV) and volt_offset_corner_mv (one value per speed step).
 */
object VoltDetector {
    const val SAMSUNG_DIR = "/sys/devices/system/cpu/cpufreq/mp-cpufreq"
    const val SOC = "/sys/devices/platform/soc"
    const val STEP_UV = 6250
    const val CPU_MIN_UV = -100000
    const val CPU_MAX_UV = 25000
    const val GPU_MIN_UV = -50000
    const val GPU_MAX_UV = 0
    const val MOTO_MIN = -75
    const val MOTO_MAX = 50
    const val ID_MOTO = "mv_all"
    const val CORNER_PREFIX = "mv_c"

    fun detect(fs: SysFs, findGpu: (() -> String?)? = null): List<VoltGroup> {
        val out = ArrayList<VoltGroup>()
        for ((i, name) in listOf("Little cores (cluster 0)", "Big cores (cluster 1)").withIndex()) {
            val p = "$SAMSUNG_DIR/cluster${i}_volt_offset_uv"
            if (fs.read(p).firstInt() != null) out += VoltGroup("uv_c$i", name, VoltKind.SAMSUNG_CPU, p, CPU_MIN_UV, CPU_MAX_UV, STEP_UV)
        }
        gpuNode(fs, findGpu)?.let { out += VoltGroup("uv_gpu", "Graphics (GPU)", VoltKind.SAMSUNG_GPU, it, GPU_MIN_UV, GPU_MAX_UV, STEP_UV) }

        val dir = fs.list(SOC).filter { it.endsWith(".cpr4-ctrl") }.map { "$SOC/$it" }
            .firstOrNull { fs.read("$it/volt_offset_mv").firstInt() != null }
        if (dir != null) {
            out += VoltGroup(ID_MOTO, "All CPU speeds", VoltKind.MOTO_GLOBAL, "$dir/volt_offset_mv", MOTO_MIN, MOTO_MAX, 1)
            val corners = "$dir/volt_offset_corner_mv"
            if (fs.read(corners) != null) {
                for ((n, khz) in parseCornerFreqs(fs.read("$dir/corner_freq"))) {
                    out += VoltGroup("$CORNER_PREFIX$n", "${khz / 1000} MHz step", VoltKind.MOTO_CORNER, corners, MOTO_MIN, MOTO_MAX, 1, n, khz)
                }
            }
        }
        return out
    }

    private fun gpuNode(fs: SysFs, find: (() -> String?)?): String? {
        for (d in fs.list(Paths.DEVICES)) {
            val p = "${Paths.DEVICES}/$d/volt_offset_uv"
            if (d.endsWith(".mali") && fs.read(p).firstInt() != null) return p
        }
        return find?.invoke()?.takeIf { fs.read(it).firstInt() != null }
    }

    /** "corner freq_kHz" lines. */
    fun parseCornerFreqs(s: String?): List<Pair<Int, Int>> = (s ?: "").lines().mapNotNull { l ->
        val p = l.trim().split(Regex("\\s+"))
        val n = p.getOrNull(0)?.toIntOrNull(); val f = p.getOrNull(1)?.toIntOrNull()
        if (p.size >= 2 && n != null && f != null && n in 1..64 && f > 0) n to f else null
    }

    /** Live "corner freq offset ceiling floor open_loop" rows: corner -> (offset, ceiling, floor, openLoop) in mV. */
    fun parseCornerInfo(s: String?): Map<Int, List<Int>> = (s ?: "").lines().mapNotNull { l ->
        val p = l.trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }
        if (p.size >= 6) p[0] to p.subList(2, 6) else null
    }.toMap()

    fun parseCornerList(s: String?): List<Int> = (s ?: "").trim().split(Regex("[\\s,]+")).mapNotNull { it.toIntOrNull() }

    /** Current value of a group in its own unit, or null. */
    fun read(fs: SysFs, g: VoltGroup): Int? = when (g.kind) {
        VoltKind.MOTO_CORNER -> parseCornerList(fs.read(g.path)).getOrNull(g.corner - 1)
        else -> fs.read(g.path).firstInt()
    }

    /** Samsung: round to the kernel's 6.25 mV grid inside the range. */
    fun snap(g: VoltGroup, v: Int): Int {
        val c = v.coerceIn(g.min, g.max)
        return if (g.step <= 1) c else (Math.round(c / g.step.toDouble()).toInt() * g.step).coerceIn(g.min, g.max)
    }
}
