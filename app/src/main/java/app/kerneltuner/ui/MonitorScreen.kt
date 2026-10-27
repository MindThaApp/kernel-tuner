@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.kerneltuner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.kerneltuner.core.BatteryGuard
import app.kerneltuner.core.Help
import app.kerneltuner.core.IconField
import app.kerneltuner.core.MonitorConfig
import app.kerneltuner.core.NotifField

@Composable
private fun SwitchRow(title: String, sub: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = on, onCheckedChange = onChange)
    }
}

@Composable
fun MonitorScreen(vm: MainViewModel) {
    val c = vm.mon
    Page {
        Section("Battery heat guard", "Slows the processor when the battery gets hot. Off by default.") {
            SettingHeader("What is this?", Help.heatGuard.subtitle, Help.heatGuard)
            SwitchRow("Turn on the heat guard", "Needs a small always-on notification so Android keeps it running.", c.guardOn) { vm.updateMon(c.copy(guardOn = it)) }
            if (c.guardOn) {
                Text(
                    "Right now: " + BatteryGuard.describe(vm.guardLevel, c),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (vm.guardLevel > 0) ocColor(app.kerneltuner.core.OcLevel.OVERCLOCK) else MaterialTheme.colorScheme.onSurface,
                )
                TempStep("Mild cap from", "Processor held to about 75% of its top speed.", c.mildC, MonitorConfig.MILD_MIN, MonitorConfig.MILD_MAX) { vm.updateMon(c.copy(mildC = it)) }
                TempStep("Strong cap from", "Processor held to about 50% of its top speed.", c.strongC, c.mildC + 1, MonitorConfig.STRONG_MAX) { vm.updateMon(c.copy(strongC = it)) }
                TempStep("Slowest speed from", "Processor forced to its slowest speed until the battery cools.", c.maxC, c.strongC + 1, MonitorConfig.MAX_MAX) { vm.updateMon(c.copy(maxC = it)) }
                TempStep("Release margin", "A step lets go only after the battery is this many degrees below its limit. Stops the phone switching back and forth.", c.hystC, 1, 6) { vm.updateMon(c.copy(hystC = it)) }
                Text("The guard only lowers processor speed, never raises it. It is not remembered across a restart.", style = MaterialTheme.typography.bodySmall)
            }
        }

        Section("Status notification", "Live numbers in a small notification. Off by default.") {
            SettingHeader("What is this?", Help.statusNotice.subtitle, Help.statusNotice)
            SwitchRow("Show the status notification", "Stops updating while the screen is off to save battery.", c.notifOn) { vm.updateMon(c.copy(notifOn = it)) }
            if (c.notifOn) {
                Text("What to show", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NotifField.entries.forEach { f ->
                        FilterChip(selected = c.has(f), onClick = { vm.updateMon(c.copy(fields = if (c.has(f)) c.fields - f.name else c.fields + f.name)) }, label = { Text(f.label) })
                    }
                }
                Text("Power figures are estimates for the whole phone, taken from the battery's own current and voltage. Separate processor and graphics watts are not available on these phones.", style = MaterialTheme.typography.bodySmall)

                Text("Update every ${c.intervalSec} s", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MonitorConfig.INTERVALS.forEach { s ->
                        FilterChip(selected = c.intervalSec == s, onClick = { vm.updateMon(c.copy(intervalSec = s)) }, label = { Text("$s s") })
                    }
                }
                Text("Shorter means fresher numbers and slightly more battery use. 5 s is a good balance.", style = MaterialTheme.typography.bodySmall)

                Text("Number shown in the status bar icon", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconField.entries.forEach { f ->
                        FilterChip(selected = c.icon == f, onClick = { vm.updateMon(c.copy(iconField = f.name)) }, label = { Text(f.label) })
                    }
                }
                Text("The icon at the top of the screen draws the chosen number instead of a picture. Needs that field to be readable on your phone.", style = MaterialTheme.typography.bodySmall)

                SwitchRow("Show on the lock screen", "Off: hidden when the phone is locked. On: anyone holding the phone can read it.", c.lockScreen) { vm.updateMon(c.copy(lockScreen = it)) }
                Text("If nothing appears, check that notifications are allowed for Kernel Tuner in Android settings.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun TempStep(title: String, sub: String, value: Int, lo: Int, hi: Int, onChange: (Int) -> Unit) {
    Text("$title: $value °C", style = MaterialTheme.typography.titleSmall)
    Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (hi > lo) Slider(
        value = value.coerceIn(lo, hi).toFloat(), onValueChange = { onChange(it.toInt().coerceIn(lo, hi)) },
        valueRange = lo.toFloat()..hi.toFloat(), steps = (hi - lo - 1).coerceAtLeast(0),
    )
}
