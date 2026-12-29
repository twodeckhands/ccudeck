package io.github.twodeckhands.ccudeck.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import io.github.twodeckhands.ccudeck.R
import io.github.twodeckhands.ccudeck.data.Command
import io.github.twodeckhands.ccudeck.data.Control
import io.github.twodeckhands.ccudeck.data.Datapoint
import io.github.twodeckhands.ccudeck.data.DpValue
import io.github.twodeckhands.ccudeck.data.HeatingMode
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val LEVEL_HEIGHT = 36.dp

/**
 * Slim slider with a button at either end: off and on for dimmers, down and up for covers, which also get a stop button.
 * Sends once, when the finger is lifted; [onPreview] reports the value under the finger, then null.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LevelControl(control: Control, values: Map<Int, DpValue>, modifier: Modifier = Modifier, onPreview: (Float?) -> Unit, onCommand: (Command) -> Unit) {
	val level: Datapoint
	val set: (Double) -> Command
	when (control) {
		is Control.Dimmer -> { level = control.level; set = control::set }
		is Control.Cover -> { level = control.level; set = control::set }
		is Control.Toggle, is Control.Thermostat -> return
	}
	val isCover = control is Control.Cover
	val current = values.number(level).toFloat().coerceIn(0f, 1f)
	val slider = remember { SliderState(current) }
	// A moving cover reports new positions; they must not pull the slider from under the finger.
	LaunchedEffect(current) { if (!slider.isDragging) slider.value = current }
	val interaction = remember { MutableInteractionSource() }
	CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides LEVEL_HEIGHT) {
		Row(modifier.height(LEVEL_HEIGHT), verticalAlignment = Alignment.CenterVertically) {
			if (isCover) IconAction(R.drawable.ic_arrow_downward, R.string.down, { onCommand(set(0.0)) })
			else IconAction(R.drawable.ic_light_off, R.string.off, { onCommand(set(0.0)) })
			Slider(
				slider,
				{
					slider.value = it
					onPreview(it)
				},
				Modifier.weight(1f),
				onValueChangeFinished = {
					onPreview(null)
					onCommand(set((slider.value * 100).roundToInt() / 100.0))
				},
				interactionSource = interaction,
				thumb = { SliderDefaults.Thumb(interaction, thumbSize = DpSize(4.dp, 18.dp)) },
				track = { SliderDefaults.Track(it, Modifier.height(10.dp), thumbTrackGapSize = 4.dp) },
			)
			if (isCover) IconAction(R.drawable.ic_arrow_upward, R.string.up, { onCommand(set(1.0)) })
			else IconAction(R.drawable.ic_lightbulb, R.string.on, { onCommand(set(1.0)) })
			if (control is Control.Cover && control.canStop) {
				IconAction(R.drawable.ic_stop_circle, R.string.stop, { control.stop()?.let(onCommand) })
			}
		}
	}
}
/** The value under the finger while a slider is moved, otherwise the real state. */
@Composable
fun ChannelView.primaryText(preview: Float?): String =
	if (preview != null) "→ ${(preview * 100).roundToInt()}\u00A0%" else primary.resolve()

@Composable
fun ToggleSwitch(control: Control.Toggle, values: Map<Int, DpValue>, onCommand: (Command) -> Unit) =
	Switch(values[control.state.id]?.raw == "true", { onCommand(control.set(it)) })

@Composable
fun ControlCard(control: Control, view: ChannelView, values: Map<Int, DpValue>, onCommand: (Command) -> Unit) {
	var preview by remember { mutableStateOf<Float?>(null) }
	Card(Modifier.fillMaxWidth().padding(16.dp)) {
		Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
			Row(verticalAlignment = Alignment.CenterVertically) {
				Text(view.primaryText(preview), Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium, color = view.tone.color())
				if (control is Control.Toggle) ToggleSwitch(control, values, onCommand)
			}
			when (control) {
				is Control.Toggle -> Unit
				is Control.Dimmer, is Control.Cover -> LevelControl(control, values, onPreview = { preview = it }, onCommand = onCommand)
				is Control.Thermostat -> ThermostatControls(control, values.number(control.target), onCommand)
			}
		}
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
