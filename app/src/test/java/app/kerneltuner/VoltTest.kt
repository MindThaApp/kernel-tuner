package app.kerneltuner

import app.kerneltuner.core.*
import app.kerneltuner.hw.*
import org.junit.Assert.*
import org.junit.Test

class VoltTest {
    private val sdir = "/sys/devices/system/cpu/cpufreq/mp-cpufreq"
    private val gpu = "/sys/devices/14ac0000.mali/volt_offset_uv"
    private val cpr = "/sys/devices/platform/soc/b018000.cpr4-ctrl"
    private val corners = "0 0 0 0 0 0 0 0 0 0 0 0 0"

    private fun samsung() = OcFixtures.samsungOc().plus(mapOf("$sdir/cluster0_volt_offset_uv" to "0", "$sdir/cluster1_volt_offset_uv" to "0", gpu to "0"))
    private fun moto() = OcFixtures.motoOc().plus(mapOf(
        "$cpr/volt_offset_mv" to "0", "$cpr/volt_offset_corner_mv" to corners,
        "$cpr/corner_freq" to (1..13).joinToString("\n") { "$it ${652800 + it * 100000}" },
    ))

    private fun env(fs: SysFs) = HardwareDetector.detect(fs).let { Triple(fs, it, Snapshot.read(fs, it)) }

    @Test fun controlsAreHiddenWithoutTheNodes() {
        assertTrue(HardwareDetector.detect(OcFixtures.samsungOc()).voltGroups.isEmpty())
        assertTrue(HardwareDetector.detect(OcFixtures.motoOc()).voltGroups.isEmpty())
        val (_, hw, now) = env(samsung())
        assertEquals(listOf("uv_c0", "uv_c1", "uv_gpu"), hw.voltGroups.map { it.id })
        assertEquals(0, now.volt["uv_gpu"])
        val (_, hm, _) = env(moto())
        assertEquals(1 + 13, hm.voltGroups.size)
        assertEquals(652800 + 1300000, hm.voltGroups.last().freqKhz)
    }

    @Test fun samsungSnapsClampsAndTreatsItAsOverclock() {
        val (_, hw, now) = env(samsung())
        val p = Planner.plan(hw, now, Settings(volt = mapOf("uv_c0" to -37000, "uv_c1" to -500000, "uv_gpu" to 20000)), now)
        assertEquals(mapOf("uv_c0" to -37500, "uv_c1" to -100000, "uv_gpu" to 0), p.after.volt)
        assertEquals(2, p.ops.size)    // gpu stays 0
        assertTrue(p.ops.all { WriteWhitelist.allows(it) })
        assertEquals(1, p.aboveStock.size)
        assertTrue(OcPolicy.isOc(hw, Settings(volt = mapOf("uv_c1" to -6250)), now))
        assertFalse(OcPolicy.isOc(hw, Settings(volt = mapOf("uv_c1" to 0)), now))
        assertTrue(OcSteps.of(hw, p.after, now).any { it.startsWith("volt:uv_c0") })
        // revert goes to 0
        assertTrue(p.revertOps.all { it.value == "0" })
    }

    @Test fun whitelistRejectsOutOfRange() {
        assertTrue(WriteWhitelist.allows("$sdir/cluster1_volt_offset_uv", "-100000"))
        assertFalse(WriteWhitelist.allows("$sdir/cluster1_volt_offset_uv", "-100001"))
        assertFalse(WriteWhitelist.allows("$sdir/cluster1_volt_offset_uv", "25001"))
        assertTrue(WriteWhitelist.allows(gpu, "-50000"))
        assertFalse(WriteWhitelist.allows(gpu, "6250"))
        assertFalse(WriteWhitelist.allows("$sdir/cluster2_volt_offset_uv", "0"))
        assertTrue(WriteWhitelist.allows("$cpr/volt_offset_mv", "-75"))
        assertFalse(WriteWhitelist.allows("$cpr/volt_offset_mv", "51"))
        assertTrue(WriteWhitelist.allows("$cpr/volt_offset_corner_mv", "13:-30"))
        assertFalse(WriteWhitelist.allows("$cpr/volt_offset_corner_mv", "14:-30"))
        assertFalse(WriteWhitelist.allows("$cpr/volt_offset_corner_mv", "3:-80"))
        assertFalse(WriteWhitelist.allows("$cpr/volt_offset_corner_mv", "0 0 0"))
    }

    @Test fun motoGlobalAndCornersStayWithinKernelRule() {
        val (_, hw, now) = env(moto())
        val p = Planner.plan(hw, now, Settings(volt = mapOf("mv_all" to -60, "mv_c12" to -40, "mv_c3" to 10)), now)
        assertEquals(-60, p.after.volt["mv_all"])
        assertEquals(-15, p.after.volt["mv_c12"])           // -60 + -15 = -75
        assertEquals(10, p.after.volt["mv_c3"])
        assertTrue(p.ops.all { WriteWhitelist.allows(it) })
        assertTrue(p.ops.any { it.value == "12:-15" && it.verify == Verify.VOLT_CORNER })
        assertTrue(p.aboveStock.isNotEmpty())
        // lowering the global back, then steps, ends at stock
        assertTrue(p.revertOps.all { it.value == "0" || it.value.endsWith(":0") })
    }

    @Test fun cornerParsingAndInfo() {
        assertEquals(listOf(0, 0, -10, 20), VoltDetector.parseCornerList("0 0 -10 20\n"))
        val info = VoltDetector.parseCornerInfo("1 652800 0 900 700 800\n12 2304000 -30 1140 800 1100")
        assertEquals(listOf(-30, 1140, 800, 1100), info[12])
    }

    @Test fun stepDownMovesTowardZero() {
        val (_, hw, now) = env(samsung())
        val (s, notes) = StepDown.apply(hw, Settings(volt = mapOf("uv_c0" to -50000, "uv_c1" to 12500)))
        assertEquals(-43750, s.volt["uv_c0"]); assertEquals(6250, s.volt["uv_c1"]); assertEquals(2, notes.size)
    }

    @Test fun motoNewStepsAreFlaggedExperimental() {
        val c = HardwareDetector.detect(OcFixtures.motoOc()).clusters.first()
        assertTrue(c.freqs.isNotEmpty())
        assertEquals(OcLevel.UNSTABLE, OcInfo.cpuLevel(c.copy(freqs = c.freqs + listOf(2304000, 2400000), hwMaxKhz = 2400000), 2400000))
    }
}
