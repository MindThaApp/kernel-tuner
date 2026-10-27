package app.kerneltuner

import app.kerneltuner.core.*
import app.kerneltuner.hw.*
import org.junit.Assert.*
import org.junit.Test

class GuardTest {
    private val cfg = MonitorConfig()

    @Test fun defaultsAreOffAndAsSpecified() {
        assertFalse(cfg.guardOn); assertFalse(cfg.notifOn); assertFalse(cfg.lockScreen)
        assertEquals(listOf(42, 45, 50), listOf(cfg.mildC, cfg.strongC, cfg.maxC))
        assertEquals(5, cfg.intervalSec)
        assertEquals(IconField.NONE, cfg.icon)
    }

    @Test fun levelsRiseAtThresholds() {
        assertEquals(0, BatteryGuard.level(41.9, 0, cfg))
        assertEquals(1, BatteryGuard.level(42.0, 0, cfg))
        assertEquals(2, BatteryGuard.level(45.0, 0, cfg))
        assertEquals(3, BatteryGuard.level(50.0, 0, cfg))
        assertEquals(3, BatteryGuard.level(60.0, 0, cfg))
    }

    @Test fun hysteresisHoldsTheLevelUntilWellBelow() {
        assertEquals(1, BatteryGuard.level(40.0, 1, cfg))   // 42-3 = 39 not yet reached
        assertEquals(0, BatteryGuard.level(38.9, 1, cfg))
        assertEquals(2, BatteryGuard.level(43.0, 2, cfg))   // 45-3 = 42
        assertEquals(1, BatteryGuard.level(41.9, 2, cfg))
        assertEquals(3, BatteryGuard.level(48.0, 3, cfg))   // 50-3 = 47
        assertEquals(2, BatteryGuard.level(46.9, 3, cfg))
        assertEquals(0, BatteryGuard.level(30.0, 3, cfg))   // can drop several steps at once
    }

    @Test fun noFlappingAroundAThreshold() {
        var l = 0
        val seq = listOf(41.8, 42.1, 41.5, 42.4, 40.9, 41.9)
        val out = seq.map { l = BatteryGuard.level(it, l, cfg); l }
        assertEquals(listOf(0, 1, 1, 1, 1, 1), out)
    }

    @Test fun configIsKeptOrderedAndBounded() {
        val s = MonitorConfig(mildC = 90, strongC = 10, maxC = 0, hystC = 99, intervalSec = 0).sane()
        assertTrue(s.mildC < s.strongC && s.strongC < s.maxC)
        assertEquals(6, s.hystC); assertEquals(2, s.intervalSec)
        assertTrue(s.maxC <= MonitorConfig.MAX_MAX)
    }

    private fun hwOf(fs: SysFs) = HardwareDetector.detect(fs)

    private fun both() = listOf(OcFixtures.samsungOc(), OcFixtures.motoOc())

    @Test fun capsAreRealTableStepsAndOnlyLower() {
        for (fs in both()) for (c in hwOf(fs).clusters) {
            val m = BatteryGuard.capKhz(c, 1)!!; val s = BatteryGuard.capKhz(c, 2)!!; val x = BatteryGuard.capKhz(c, 3)!!
            assertTrue(m in c.freqs && s in c.freqs && x in c.freqs)
            assertTrue(x <= s && s <= m && m <= c.hwMaxKhz)
            assertEquals(c.hwMinKhz, x)
            assertNull(BatteryGuard.capKhz(c, 0))
        }
    }

    @Test fun effectiveSettingsCapUserLimitsAndNeverRaiseThem() {
        for (fs in both()) {
            val hw = hwOf(fs)
            val stock = Snapshot.read(fs, hw)
            val c = hw.clusters.last()
            // user already holds a max lower than the strong cap: stays
            val low = c.freqs.first { it > c.hwMinKhz }
            val held = Settings(cpu = mapOf(c.id to ClusterSetting(maxKhz = low)))
            val e = Reconciler.effective(hw, held, stock, 2, emptySet())
            assertEquals(minOf(low, BatteryGuard.capKhz(c, 2)!!), e.cpu[c.id]!!.maxKhz)
            // no guard: untouched
            assertSame(held, Reconciler.effective(hw, held, stock, 0, emptySet()))
        }
    }

    @Test fun releasePutsStockBackAndUserLimitsBack() {
        val fs = OcFixtures.samsungOc(); val hw = hwOf(fs); val stock = Snapshot.read(fs, hw)
        val ids = hw.clusters.map { it.id }.toSet()
        val e = Reconciler.effective(hw, null, stock, 0, ids)
        for (c in hw.clusters) {
            assertEquals(stock.cpu[c.id]!!.maxKhz, e.cpu[c.id]!!.maxKhz)
            assertEquals(stock.cpu[c.id]!!.minKhz, e.cpu[c.id]!!.minKhz)
        }
    }

    @Test fun guardWritesPassTheWhitelistAndOrderMinMaxSafely() {
        for (fs in both()) {
            val hw = hwOf(fs); val stock = Snapshot.read(fs, hw)
            for (lvl in 1..3) {
                val ops = Reconciler.fixups(hw, Reconciler.effective(hw, null, stock, lvl, emptySet()), fs)
                assertTrue(ops.isNotEmpty())
                assertTrue(ops.all { WriteWhitelist.allows(it) })
                // every write only lowers: never above the value read now
                for (op in ops) assertTrue(op.value.toInt() <= fs.read(op.path).firstInt()!!)
            }
        }
    }
}

class TelemetryTest {
    @Test fun batteryTempIsTenths() {
        assertEquals(36.5, Telemetry.battTempC("365")!!, 0.001)
        assertNull(Telemetry.battTempC("99999")); assertNull(Telemetry.battTempC("x")); assertNull(Telemetry.battTempC(null))
    }

    @Test fun currentAndVoltageUnitsAreGuessed() {
        assertEquals(850, Telemetry.currentMa("-850000"))   // micro-amps
        assertEquals(850, Telemetry.currentMa("850"))       // milli-amps
        assertEquals(3900, Telemetry.voltageMv("3900000"))
        assertEquals(3900, Telemetry.voltageMv("3900"))
        assertNull(Telemetry.voltageMv("12"))
        val r = Reading(currentMa = 1000, voltageMv = 4000)
        assertEquals(4.0, r.powerW!!, 0.001)
    }

    @Test fun cpuLoadFromTwoReads() {
        val a = Telemetry.parseStat("cpu  100 0 100 800 0 0 0 0 0 0")!!
        val b = Telemetry.parseStat("cpu  150 0 150 900 0 0 0 0 0 0")!!
        assertEquals(50, Telemetry.cpuLoadPct(a, b))
        assertNull(Telemetry.cpuLoadPct(null, b)); assertNull(Telemetry.cpuLoadPct(a, a))
        assertNull(Telemetry.parseStat("cpu0 1 2 3 4"))
    }

    @Test fun iconTextIsShortAndLinesFollowSelection() {
        val r = Reading(cpuLoadPct = 23, battTempC = 36.6, battPct = 88, currentMa = 450, voltageMv = 3900, clusterMhz = listOf("CPU 0-3" to 800, "CPU 4-7" to 1200))
        assertEquals("37", Telemetry.iconText(IconField.BATT_TEMP, r))
        assertEquals("1.8", Telemetry.iconText(IconField.POWER, r))
        assertNull(Telemetry.iconText(IconField.NONE, r))
        assertNull(Telemetry.iconText(IconField.CPU_TEMP, r))
        val lines = Telemetry.lines(setOf("CPU_LOAD", "POWER"), r)
        assertEquals(2, lines.size)
        assertTrue(lines[1].contains("estimate"))
        assertTrue(Telemetry.title(setOf("CPU_FREQ"), r).contains("1200"))
    }
}
