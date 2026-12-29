package io.github.twodeckhands.ccudeck.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.twodeckhands.ccudeck.DeckViewModel
import io.github.twodeckhands.ccudeck.R
import io.github.twodeckhands.ccudeck.data.Message

@Composable
fun MessagesScreen(viewModel: DeckViewModel, onTab: (Tab) -> Unit, onSettings: () -> Unit) {
	val state by viewModel.state.collectAsStateWithLifecycle()
	PollWhileVisible(viewModel, Unit) { viewModel.pollMessages() }

	TabScreen(Tab.Messages, state, onTab, onSettings) {
		val messages = state.messages ?: return@TabScreen
		if (messages.isEmpty()) item(key = "empty") { Text(stringResource(R.string.no_messages), Modifier.padding(16.dp)) }
		if (messages.count { it.canConfirm } > 1) {
			item(key = "confirm all") {
				OutlinedButton({ viewModel.confirmMessages(messages) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
					Text(stringResource(R.string.confirm_all))
				}
			}
		}
		items(messages, key = { it.id }) { message -> MessageRow(message) { viewModel.confirmMessages(listOf(message)) } }
		if (messages.any { !it.canConfirm }) {
			item(key = "hint") { Hint(stringResource(R.string.messages_hint), Modifier.padding(16.dp)) }
		}
	}
}

@Composable
private fun MessageRow(message: Message, onConfirm: () -> Unit) {
	val view = message.view()
	ListItem(
		leadingContent = { Icon(painterResource(view.icon), null, tint = view.tone.color()) },
		headlineContent = { Text(ccuText(message.source).removeSuffix(":0")) },
		supportingContent = {
			Column {
				Text(ccuText(view.primary.resolve()))
				Text(stringResource(R.string.reported, localTime(message.since)))
			}
		},
		trailingContent = if (message.canConfirm) { { TextButton(onConfirm) { Text(stringResource(R.string.confirm)) } } } else null,
	)
	HorizontalDivider()
}

/** Messages the app has no words for show the name the device uses. */
fun Message.view(): ChannelView {
	fun view(icon: Int, text: Int, tone: Tone = Tone.Warning) = ChannelView(icon, UiText.Res(text), tone = tone)
	if (isAlarm) {
		val text = if (reason.isBlank()) UiText.Res(R.string.triggered) else UiText.Plain(reason)
		return ChannelView(R.drawable.ic_warning, text, tone = Tone.Alert)
	}
	return when (state) {
		"SABOTAGE" -> view(R.drawable.ic_warning, R.string.sabotage, Tone.Alert)
		"LOWBAT" -> view(R.drawable.ic_battery_alert, R.string.low_battery)
		"ALARM_TEST_FAILED" -> view(R.drawable.ic_detector_smoke, R.string.smoke_test_failed, Tone.Alert)
		"DEGRADED_SMOKE_CHAMBER" -> view(R.drawable.ic_detector_smoke, R.string.smoke_chamber_degraded, Tone.Alert)
		"VALVE_TIGHT" -> view(R.drawable.ic_thermostat, R.string.valve_tight)
		"ADJUSTING_RANGE_TOO_LARGE" -> view(R.drawable.ic_thermostat, R.string.valve_range_large)
		"ADJUSTING_RANGE_TOO_SMALL" -> view(R.drawable.ic_thermostat, R.string.valve_range_small)
		"COMMUNICATION_ERROR" -> view(R.drawable.ic_thermostat, R.string.valve_communication)
		"VALVE_ERROR_POSITION", "ERROR_POSITION" -> view(R.drawable.ic_thermostat, R.string.valve_error_position)
		else -> when (reason) {
			"UNREACH" -> view(R.drawable.ic_wifi_off, R.string.unreachable)
			"STICKY_UNREACH" -> view(R.drawable.ic_wifi_off, R.string.was_unreachable, Tone.Neutral)
			"CONFIG_PENDING" -> view(R.drawable.ic_sync, R.string.config_pending, Tone.Neutral)
			"UPDATE_PENDING" -> view(R.drawable.ic_sync, R.string.update_pending, Tone.Neutral)
			"DEVICE_IN_BOOTLOADER" -> view(R.drawable.ic_sync, R.string.in_bootloader, Tone.Neutral)
			"LOWBAT", "LOW_BAT", "LOWBAT_REPORTING" -> view(R.drawable.ic_battery_alert, R.string.low_battery)
			"SABOTAGE" -> view(R.drawable.ic_warning, R.string.sabotage, Tone.Alert)
			"SABOTAGE_STICKY" -> view(R.drawable.ic_warning, R.string.was_sabotage)
			"DUTY_CYCLE" -> view(R.drawable.ic_error, R.string.duty_cycle)
			"ERROR_OVERHEAT" -> view(R.drawable.ic_error, R.string.overheated, Tone.Alert)
			"ERROR_OVERLOAD" -> view(R.drawable.ic_error, R.string.overloaded, Tone.Alert)
			"ERROR_REDUCED" -> view(R.drawable.ic_error, R.string.reduced_power)
			"ERROR_UNDERVOLTAGE", "ERROR_POWER_FAILURE" -> view(R.drawable.ic_error, R.string.bad_supply)
			"ERROR_UPDATE" -> view(R.drawable.ic_error, R.string.update_failed)
			"SENSOR_ERROR" -> view(R.drawable.ic_error, R.string.no_sensor)
			"ERROR_COMMUNICATION_SENSOR" -> view(R.drawable.ic_error, R.string.no_meter_data)
			"ERROR_TEMP_SENSOR", "ERROR_TEMP_SENSOR_2" -> view(R.drawable.ic_error, R.string.temperature_sensor_faulty)
			else -> {
				val name = if (state.isEmpty()) reason else "$reason = $state"
				ChannelView(R.drawable.ic_error, UiText.Res(R.string.fault, listOf(name)), tone = Tone.Warning)
			}
		}
	}
}
