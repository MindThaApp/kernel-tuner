package app.kerneltuner.core

import kotlinx.serialization.Serializable

/** One value that can appear in the status notification. */
enum class NotifField(val label: String, val help: String) {
    CPU_LOAD("Processor load", "How busy the processor is, in percent."),
    CPU_FREQ("Processor speed", "Current speed of each core group, in MHz."),
    GPU("Graphics load and speed", "How busy the graphics chip is and how fast it runs."),
    CPU_TEMP("Processor temperature", "Hottest processor sensor."),
    GPU_TEMP("Graphics temperature", "Hottest graphics sensor."),
    BATT_TEMP("Battery temperature", "Battery sensor, the one the heat guard uses."),
    BATT_PCT("Battery level", "Percent charged."),
    POWER("Power in or out (estimate)", "Watts going into or out of the battery right now. A rough estimate: it is the battery's own current times its voltage, so it includes the whole phone, not just the processor."),
    CURRENT("Battery current", "Milliamps going into or out of the battery."),
}

/** What the small status-bar icon shows instead of a picture. */
enum class IconField(val label: String) {
    NONE("Plain icon"),
    CPU_LOAD("Processor load %"),
    CPU_TEMP("Processor temperature"),
    BATT_TEMP("Battery temperature"),
    BATT_PCT("Battery level %"),
    POWER("Power in watts (estimate)"),
    CURRENT("Current in mA"),
}

@Serializable
data class MonitorConfig(
    /** Battery heat guard. Off by default. */
    val guardOn: Boolean = false,
    val mildC: Int = 42,
    val strongC: Int = 45,
    val maxC: Int = 50,
    val hystC: Int = 3,
    /** Status notification. Off by default. */
    val notifOn: Boolean = false,
    val fields: Set<String> = setOf(NotifField.CPU_LOAD.name, NotifField.CPU_FREQ.name, NotifField.BATT_TEMP.name, NotifField.BATT_PCT.name),
    val intervalSec: Int = 5,
    val iconField: String = IconField.NONE.name,
    val lockScreen: Boolean = false,
) {
    val anyOn get() = guardOn || notifOn

    fun has(f: NotifField) = f.name in fields
    val icon: IconField get() = IconField.entries.firstOrNull { it.name == iconField } ?: IconField.NONE

    /** Keeps the three limits ordered and inside sane bounds, whatever was stored or typed. */
    fun sane(): MonitorConfig {
        val mild = mildC.coerceIn(MILD_MIN, MILD_MAX)
        val strong = strongC.coerceIn(mild + 1, STRONG_MAX)
        val max = maxC.coerceIn(strong + 1, MAX_MAX)
        return copy(
            mildC = mild, strongC = strong, maxC = max,
            hystC = hystC.coerceIn(1, 6),
            intervalSec = intervalSec.coerceIn(2, 60),
            fields = fields.filter { n -> NotifField.entries.any { it.name == n } }.toSet(),
        )
    }

    companion object {
        const val MILD_MIN = 35
        const val MILD_MAX = 55
        const val STRONG_MAX = 60
        const val MAX_MAX = 65
        val INTERVALS = listOf(2, 5, 10, 30)
    }
}
