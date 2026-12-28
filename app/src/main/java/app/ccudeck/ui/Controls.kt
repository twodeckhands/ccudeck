package app.ccudeck.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.ccudeck.R
import app.ccudeck.data.Command
import app.ccudeck.data.Control
import app.ccudeck.data.Datapoint
import app.ccudeck.data.DpValue
import app.ccudeck.data.HeatingMode
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** Compact on/off switch for the channel list. Covers and thermostats are operated on their own page. */
@Composable
fun ListSwitch(control: Control, values: Map<Int, DpValue>, onCommand: (Command) -> Unit) {
	when (control) {
		is Control.Toggle -> Switch(values[control.state.id]?.raw == "true", { onCommand(control.set(it)) })
		is Control.Dimmer -> Switch(values.number(control.level) > 0, { onCommand(control.set(if (it) 1.0 else 0.0)) })
		is Control.Cover, is Control.Thermostat -> Unit
	}
}

@Composable
fun ControlCard(control: Control, view: ChannelView, values: Map<Int, DpValue>, onCommand: (Command) -> Unit) {
	Card(Modifier.fillMaxWidth().padding(16.dp)) {
		Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
			Row(verticalAlignment = Alignment.CenterVertically) {
				Text(view.primary.resolve(), Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium, color = view.tone.color())
				ListSwitch(control, values, onCommand)
			}
			when (control) {
				is Control.Toggle -> Unit
				is Control.Dimmer -> LevelSlider(values.number(control.level)) { onCommand(control.set(it)) }
				is Control.Cover -> {
					Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
						FilledTonalButton({ onCommand(control.set(1.0)) }, Modifier.weight(1f)) { Text(stringResource(R.string.up)) }
						if (control.canStop) {
							OutlinedButton({ control.stop()?.let(onCommand) }, Modifier.weight(1f)) { Text(stringResource(R.string.stop)) }
						}
						FilledTonalButton({ onCommand(control.set(0.0)) }, Modifier.weight(1f)) { Text(stringResource(R.string.down)) }
					}
					LevelSlider(values.number(control.level)) { onCommand(control.set(it)) }
				}
				is Control.Thermostat -> ThermostatControls(control, values.number(control.target), onCommand)
			}
		}
	}
}

/** Sends once, when the finger is lifted. */
@Composable
private fun LevelSlider(level: Double, onChange: (Double) -> Unit) {
	var position by remember(level) { mutableStateOf(level.toFloat().coerceIn(0f, 1f)) }
	Column {
		Slider(position, { position = it }, onValueChangeFinished = { onChange((position * 100).roundToInt() / 100.0) })
		Text("${(position * 100).roundToInt()}\u00A0%", style = MaterialTheme.typography.bodySmall)
	}
}

@Composable
private fun ThermostatControls(control: Control.Thermostat, target: Double, onCommand: (Command) -> Unit) {
	val known = target >= Control.Thermostat.MIN
	var wanted by remember(target) { mutableStateOf(target) }
	// Several quick taps become one radio command.
	LaunchedEffect(wanted) {
		if (known && wanted != target) {
			delay(1200)
			onCommand(control.set(wanted))
		}
	}
	fun step(by: Double) {
		wanted = (wanted + by).coerceIn(Control.Thermostat.MIN, Control.Thermostat.MAX)
	}
	Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
		FilledTonalButton({ step(-Control.Thermostat.STEP) }, enabled = known) { Text("−") }
		Text(
			stringResource(R.string.target, if (known) "%.1f\u00A0°C".format(wanted) else "–"),
			Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
		)
		FilledTonalButton({ step(Control.Thermostat.STEP) }, enabled = known) { Text("+") }
	}
	Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
		for ((mode, label) in listOf(
			HeatingMode.Auto to R.string.mode_auto, HeatingMode.Manual to R.string.mode_manual, HeatingMode.Boost to R.string.mode_boost,
		)) {
			val command = if (known) control.mode(mode, wanted) else null
			OutlinedButton({ command?.let(onCommand) }, Modifier.weight(1f), enabled = command != null) { Text(stringResource(label)) }
		}
	}
}

private fun Map<Int, DpValue>.number(dp: Datapoint): Double = this[dp.id]?.raw?.toDoubleOrNull() ?: 0.0
