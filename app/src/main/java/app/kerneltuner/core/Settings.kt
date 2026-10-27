package app.kerneltuner.core

import kotlinx.serialization.Serializable

@Serializable
data class ClusterSetting(val governor: String? = null, val minKhz: Int? = null, val maxKhz: Int? = null)

@Serializable
data class GpuSetting(
    val governor: String? = null,
    val minMhz: Int? = null,
    val maxMhz: Int? = null,
    /**
     * Kernel-side ceiling when the GPU has one: the Samsung OC node (700/772/852) or the Adreno max_pwrlevel
     * (as MHz). Read from the device; ignored in targets (the planner derives it from [maxMhz]).
     */
    val ceilingMhz: Int? = null,
)

/** Null/absent fields mean "leave as is". A full snapshot has everything filled. */
@Serializable
data class Settings(
    val cpu: Map<String, ClusterSetting> = emptyMap(),
    val gpu: GpuSetting? = null,
    val io: Map<String, String> = emptyMap(),
    /** Only explicitly opted-in memory overrides. */
    val mem: Map<String, Long> = emptyMap(),
    /** Temperature limits in whole degrees C, by TempGroup id. */
    val temp: Map<String, Int> = emptyMap(),
    /** Voltage offsets by VoltGroup id, in the unit of the group (Samsung microvolts, Moto millivolts). 0 = stock. */
    val volt: Map<String, Int> = emptyMap(),
) {
    val isEmpty get() = cpu.isEmpty() && gpu == null && io.isEmpty() && mem.isEmpty() && temp.isEmpty() && volt.isEmpty()
}

@Serializable
data class Profile(
    val id: String,
    val name: String,
    val settings: Settings,
    /** Default OFF. At most one profile is the boot profile. */
    val applyOnBoot: Boolean = false,
    val unstable: Boolean = false,
    val unstableReason: String? = null,
    /** The exact settings that passed a full test run and were confirmed with Keep. Required for an overclock to apply on boot. */
    val confirmedSettings: Settings? = null,
)

/** Write-ahead record: something non-stock is (about to be) active in this boot. */
@Serializable
data class ActiveRecord(
    val bootId: String,
    val profileId: String?,
    /** BOOT, PROFILE, MANUAL, TEST */
    val kind: String,
    val summary: List<String>,
    val atMs: Long,
)

@Serializable
data class TestState(
    val bootId: String,
    val deadlineWallMs: Long,
    val revertOps: List<app.kerneltuner.hw.WriteOp>,
    val summary: List<String>,
    val profileId: String? = null,
    val startedWallMs: Long = 0,
    val durationMs: Long = 0,
    /** Limits to enforce if (and only if) the user taps Keep. Not held while the test runs. */
    val pendingHeld: Settings? = null,
)

/** What the app keeps enforcing this boot (CPU limits and temperature limits), see Reconciler. */
@Serializable
data class HeldState(val bootId: String, val settings: Settings)
