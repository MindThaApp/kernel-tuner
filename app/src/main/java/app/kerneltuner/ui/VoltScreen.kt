package app.kerneltuner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import app.kerneltuner.core.Help
import app.kerneltuner.core.OcLevel
import app.kerneltuner.core.Planner
import app.kerneltuner.core.Settings
import app.kerneltuner.hw.VoltDetector
import app.kerneltuner.hw.VoltGroup
import app.kerneltuner.hw.VoltKind

/** Voltage offset controls. Each control is shown only if the running kernel has its node. */
@Composable
fun VoltageSections(vm: MainViewModel, enabled: Boolean) {
    val hw = vm.hw ?: return
    val d = vm.draft
    val cur = vm.current
    val samsung = hw.voltGroups.filter { it.isMicro }
    val moto = hw.voltGroups.firstOrNull { it.kind == VoltKind.MOTO_GLOBAL }
    val corners = hw.voltGroups.filter { it.kind == VoltKind.MOTO_CORNER }

    @Composable
    fun one(g: VoltGroup) {
        val v = d.volt[g.id] ?: cur.volt[g.id] ?: 0
        val now = cur.volt[g.id]
        val on = v != 0
        Text("${g.label}: ${Planner.fmtVolt(g, v)}" + if (v == 0) " (stock)" else if (v < 0) " (undervolt)" else " (overvolt)",
            style = MaterialTheme.typography.titleSmall, color = if (on) ocColor(OcLevel.OVERCLOCK) else MaterialTheme.colorScheme.onSurface)
        val lo = g.min / g.step; val hi = g.max / g.step
        Slider(
            enabled = enabled, value = (v / g.step).toFloat().coerceIn(lo.toFloat(), hi.toFloat()),
            onValueChange = { vm.draft = d.copy(volt = d.volt + (g.id to it.toInt().coerceIn(lo, hi) * g.step)) },
            valueRange = lo.toFloat()..hi.toFloat(), steps = (hi - lo - 1).coerceAtLeast(0),
        )
        NowStock(now?.let { Planner.fmtVolt(g, it) } ?: "?", "0 mV")
    }

    if (samsung.isNotEmpty()) {
        Section("Voltage (undervolt / overvolt)", "Experimental. Less voltage = cooler and longer battery, until it is too little.") {
            SettingHeader("What is this?", Help.voltage.subtitle, Help.voltage)
            samsung.forEach { one(it) }
            Text("The kernel rounds to steps of 6.25 mV and may limit a value. \"Now\" shows what it really applied after you press Try or Apply.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(enabled = enabled && samsung.any { (cur.volt[it.id] ?: 0) != 0 }, onClick = { vm.resetToStock(Settings(volt = samsung.associate { it.id to 0 })) }) { Text("Reset voltage to stock") }
        }
    }
    if (moto != null) {
        Section("Voltage (undervolt / overvolt)", "Experimental. Less voltage = cooler and longer battery, until it is too little.") {
            SettingHeader("What is this?", Help.voltage.subtitle, Help.voltage)
            one(moto)
            Text("Applies to every processor speed at once. The kernel shows what it applied under \"Now\".", style = MaterialTheme.typography.bodySmall)
            if (corners.isNotEmpty()) Collapsible("Advanced: each speed step", "Offset for one processor speed only, on top of the value above.") {
                SettingHeader("What is this?", Help.voltageSteps.subtitle, Help.voltageSteps)
                corners.forEach { g ->
                    one(g)
                    vm.voltInfo[g.corner]?.let { r -> Text("Kernel now: ${r[0]} mV offset, ceiling ${r[1]} mV, floor ${r[2]} mV", style = MaterialTheme.typography.bodySmall) }
                }
            }
            OutlinedButton(enabled = enabled && (listOfNotNull(moto) + corners).any { (cur.volt[it.id] ?: 0) != 0 },
                onClick = { vm.resetToStock(Settings(volt = (listOf(moto) + corners).associate { it.id to 0 })) }) { Text("Reset voltage to stock") }
        }
    }
}
