package io.github.twodeckhands.ccudeck.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import io.github.twodeckhands.ccudeck.R
import io.github.twodeckhands.ccudeck.data.Channel
import io.github.twodeckhands.ccudeck.data.Datapoint
import io.github.twodeckhands.ccudeck.data.DpValue
import io.github.twodeckhands.ccudeck.data.ValueType
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs

sealed interface UiText {
	data class Plain(val text: String) : UiText
	data class Res(@param:StringRes val id: Int, val args: List<Any> = emptyList()) : UiText
}

enum class Tone { Neutral, Active, Warning, Alert }

data class ChannelView(
	@param:DrawableRes val icon: Int,
	val primary: UiText,
	/** Shown right below [primary] for comparison. */
	val secondary: UiText? = null,
	val details: List<UiText> = emptyList(),
	val tone: Tone = Tone.Neutral,
)

/**
 * Turns the datapoints of a channel into what the list shows. It goes by channel type, not by device
 * model, and unknown types fall back to their readable values, so new devices are never "unsupported".
 */
class ChannelPresenter(private val locale: Locale, private val closedWhenVertical: Set<Int> = emptySet()) {

	fun present(channel: Channel, values: Map<Int, DpValue>): ChannelView {
		val r = Reader(channel, values)
		val type = channel.type
		val view = when {
			type == "BLIND" || type.startsWith("SHUTTER_VIRTUAL") || type.startsWith("SHUTTER_TRANSMITTER") ||
				type.startsWith("BLIND_VIRTUAL") || type.startsWith("BLIND_TRANSMITTER") -> cover(r)
			"DIMMER" in type && r.has("LEVEL") -> dimmer(r)
			type == "SWITCH" || type.startsWith("SWITCH_VIRTUAL") || type.startsWith("SWITCH_TRANSMITTER") -> switch(r)
			type == "SHUTTER_CONTACT" || type.startsWith("ROTARY_HANDLE") || type == "ACCELERATION_TRANSCEIVER" -> contact(r)
			type.startsWith("SMOKE_DETECTOR") && r.has("STATE") -> smoke(r)
			type.startsWith("MOTION") || type.startsWith("PRESENCE") -> motion(r)
			r.has("SET_TEMPERATURE") || r.has("SET_POINT_TEMPERATURE") -> thermostat(r)
			type.startsWith("ENERGIE_METER") || type.startsWith("POWERMETER") -> energy(r)
			type.startsWith("RAIN_DETECTION") -> rain(r)
			r.has("ACTUAL_TEMPERATURE") || r.has("TEMPERATURE") -> climate(r)
			type.startsWith("BRIGHTNESS") -> brightness(r)
			type.startsWith("KEY") || type.startsWith("VIRTUAL_KEY") -> ChannelView(R.drawable.ic_radio_button_checked, res(R.string.button))
			else -> generic(r)
		}
		return withCommonParts(view, r)
	}

	/** Raw but readable form of any datapoint; also used by the channel detail screen. */
	fun format(dp: Datapoint, value: DpValue?): UiText {
		if (value == null || value.raw.isEmpty() || (!dp.isSystemVariable && !value.wasReceived)) return NONE
		val number = value.raw.toDoubleOrNull()
		return when {
			dp.valueType == ValueType.BOOL -> res(if (value.raw == "true") R.string.yes else R.string.no)
			dp.enumValues.isNotEmpty() && number != null ->
				UiText.Plain(dp.enumValues.getOrNull(number.toInt())?.takeIf(String::isNotEmpty) ?: value.raw)
			number == null -> UiText.Plain(value.raw)
			dp.unit == "100%" -> UiText.Plain(percent(number))
			dp.unit == "Wh" -> UiText.Plain(energyText(number))
			else -> UiText.Plain(quantity(number, if (dp.valueType == ValueType.INTEGER) 0 else 2, dp.unit))
		}
	}

	private fun cover(r: Reader): ChannelView {
		val level = r.number("LEVEL")
		val details = buildList {
			when (r.enum("ACTIVITY_STATE")) {
				"UP" -> add(res(R.string.moving_up))
				"DOWN" -> add(res(R.string.moving_down))
			}
		}
		return ChannelView(R.drawable.ic_blinds, levelText(level, R.string.closed, R.string.open), details = details)
	}

	private fun dimmer(r: Reader): ChannelView {
		val level = r.number("LEVEL")
		val details = buildList {
			if (r.bool("ERROR_OVERHEAT") == true) add(res(R.string.overheated))
			if (r.bool("ERROR_OVERLOAD") == true) add(res(R.string.overloaded))
		}
		val tone = if (details.isNotEmpty()) Tone.Alert else if ((level ?: 0.0) > 0) Tone.Active else Tone.Neutral
		return ChannelView(R.drawable.ic_lightbulb, levelText(level, R.string.off, null), details = details, tone = tone)
	}

	private fun switch(r: Reader): ChannelView {
		val on = r.bool("STATE")
		// Classic switch actuators mostly drive lights. Plugs, and HmIP actuators except light switches, may drive anything.
		val device = r.channel.deviceType
		val isLight = if (r.channel.type == "SWITCH") "-Pl" !in device else device.startsWith("HmIP-BS2") || device.startsWith("HmIP-BSL")
		return ChannelView(if (isLight) R.drawable.ic_lightbulb else R.drawable.ic_power_settings_new, onOff(on), tone = activeIf(on))
	}

	private fun contact(r: Reader): ChannelView {
		val reported = r.enum("STATE") ?: r.bool("STATE")?.let { if (it) "OPEN" else "CLOSED" }
		val isSwapped = r.channel.isTiltSensor && r.channel.id in closedWhenVertical
		val state = if (!isSwapped) reported else when (reported) {
			"OPEN" -> "CLOSED"
			"CLOSED" -> "OPEN"
			else -> reported
		}
		val (text, tone) = when (state) {
			"CLOSED" -> res(R.string.closed) to Tone.Neutral
			"TILTED" -> res(if (r.channel.isTiltSensor) R.string.inclined else R.string.tilted) to Tone.Active
			"OPEN" -> res(R.string.open) to Tone.Active
			null -> NONE to Tone.Neutral
			else -> UiText.Plain(state) to Tone.Neutral
		}
		val details = buildList { r.number("ABSOLUTE_ANGLE")?.let { add(res(R.string.angle, integer(it))) } }
		return ChannelView(R.drawable.ic_sensor_window, text, details = details, tone = tone)
	}

	private fun smoke(r: Reader): ChannelView {
		val alarm = r.bool("STATE")
		val text = when (alarm) {
			true -> res(R.string.smoke_alarm)
			false -> res(R.string.all_clear)
			null -> NONE
		}
		val faults = buildList {
			if (r.enum("ERROR_ALARM_TEST") == "ALARM_TEST_FAILED") add(res(R.string.smoke_test_failed))
			if (r.enum("ERROR_SMOKE_CHAMBER") == "DEGRADED_SMOKE_CHAMBER") add(res(R.string.smoke_chamber_degraded))
		}
		val tone = if (alarm == true) Tone.Alert else if (faults.isNotEmpty()) Tone.Warning else Tone.Neutral
		return ChannelView(R.drawable.ic_detector_smoke, text, details = faults, tone = tone)
	}

	private fun motion(r: Reader): ChannelView {
		val motion = r.bool("MOTION") ?: r.bool("PRESENCE_DETECTION_STATE")
		val text = when (motion) {
			true -> res(R.string.motion)
			false -> res(R.string.no_motion)
			null -> NONE
		}
		val details = buildList {
			(r.number("CURRENT_ILLUMINATION") ?: r.number("ILLUMINATION"))?.let { add(UiText.Plain(lux(it))) }
			if (r.bool("MOTION_DETECTION_ACTIVE") == false) add(res(R.string.detection_off))
		}
		return ChannelView(R.drawable.ic_motion_sensor_active, text, details = details, tone = activeIf(motion))
	}

	private fun thermostat(r: Reader): ChannelView {
		val target = r.number("SET_POINT_TEMPERATURE") ?: r.number("SET_TEMPERATURE")
		val classicMode = r.number("CONTROL_MODE")?.toInt()
		val boost = r.bool("BOOST_MODE") == true || classicMode == 3
		val windowOpen = r.enum("WINDOW_STATE") == "OPEN" || r.bool("WINDOW_OPEN_REPORTING") == true
		val wanted = when {
			target == null -> null
			target <= 4.5 -> res(R.string.target_off)
			target >= 30.5 -> res(R.string.target_on)
			else -> res(R.string.target, temperature(target))
		}
		val details = buildList {
			if (boost) add(res(R.string.mode_boost))
			else when (r.number("SET_POINT_MODE")?.toInt() ?: classicMode) {
				0 -> add(res(R.string.mode_auto))
				1 -> add(res(R.string.mode_manual))
				2 -> add(res(R.string.mode_party))
			}
			(r.number("HUMIDITY") ?: r.number("ACTUAL_HUMIDITY"))?.let { add(res(R.string.humidity, integer(it))) }
			// Classic thermostats report the valve in percent; for HmIP, VALVE_STATE is a status and LEVEL the opening.
			val valve = if (r.unit("VALVE_STATE") == "%") r.number("VALVE_STATE") else r.number("LEVEL")?.let { it * 100 }
			valve?.let { add(res(R.string.valve, integer(it))) }
			if (windowOpen) add(res(R.string.window_open))
		}
		val actual = r.number("ACTUAL_TEMPERATURE")
		return ChannelView(R.drawable.ic_thermostat, temperatureText(actual), wanted, details, if (boost || windowOpen) Tone.Active else Tone.Neutral)
	}

	private fun climate(r: Reader): ChannelView {
		val details = buildList {
			(r.number("HUMIDITY") ?: r.number("ACTUAL_HUMIDITY"))?.let { add(res(R.string.humidity, integer(it))) }
			when (r.bool("RAINING")) {
				true -> add(res(R.string.raining))
				false -> add(res(R.string.dry))
				null -> Unit
			}
			r.number("WIND_SPEED")?.let { add(res(R.string.wind, quantity(it, 1, "km/h"))) }
			r.number("ILLUMINATION")?.let { add(UiText.Plain(lux(it))) }
		}
		return ChannelView(R.drawable.ic_device_thermostat, temperatureText(r.number("ACTUAL_TEMPERATURE") ?: r.number("TEMPERATURE")), details = details)
	}

	private fun rain(r: Reader): ChannelView {
		val raining = r.bool("RAINING")
		val text = when (raining) {
			true -> res(R.string.raining)
			false -> res(R.string.dry)
			null -> NONE
		}
		val details = buildList {
			r.number("ACTUAL_TEMPERATURE")?.let { add(UiText.Plain(temperature(it))) }
			if (r.bool("HEATER_STATE") == true) add(res(R.string.heater_on))
		}
		return ChannelView(R.drawable.ic_rainy, text, details = details, tone = activeIf(raining))
	}

	private fun energy(r: Reader): ChannelView {
		val parts = listOfNotNull(
			r.number("POWER")?.let { quantity(it, 1, "W") },
			r.number("GAS_FLOW")?.let { quantity(it, 2, "m³/h") },
			r.number("ENERGY_COUNTER")?.let(::energyText),
			r.number("GAS_VOLUME")?.let { quantity(it, 2, "m³") },
			r.number("VOLTAGE")?.let { quantity(it, 1, "V") },
			r.number("CURRENT")?.let { quantity(it, 0, "mA") },
			r.number("FREQUENCY")?.let { quantity(it, 2, "Hz") },
		).map(UiText::Plain)
		return ChannelView(R.drawable.ic_bolt, parts.firstOrNull() ?: NONE, details = parts.drop(1), tone = activeIf((r.number("POWER") ?: 0.0) > 0))
	}

	private fun brightness(r: Reader): ChannelView {
		val value = r.number("CURRENT_ILLUMINATION") ?: r.number("ILLUMINATION") ?: r.number("AVERAGE_ILLUMINATION")
		val details = buildList { r.number("AVERAGE_ILLUMINATION")?.let { add(res(R.string.average, lux(it))) } }
		return ChannelView(R.drawable.ic_light_mode, value?.let { UiText.Plain(lux(it)) } ?: NONE, details = details)
	}

	private fun generic(r: Reader): ChannelView {
		val state = r.bool("STATE")
		if (state != null) return ChannelView(R.drawable.ic_sensors, onOff(state), tone = activeIf(state))
		val texts = r.channel.listDatapoints
			.filter { !it.isSystemVariable && !it.name.endsWith("_STATUS") && !it.name.startsWith("PRESS_") }
			.map { it to format(it, r.value(it)) }
			.filter { it.second != NONE }
		return ChannelView(
			R.drawable.ic_sensors,
			texts.firstOrNull()?.second ?: NONE,
			details = texts.drop(1).take(3).map { (dp, text) -> labelled(dp.name, text) },
		)
	}

	/** Battery, sabotage and attached system variables can occur on any channel. */
	private fun withCommonParts(view: ChannelView, r: Reader): ChannelView {
		val warnings = buildList {
			if (r.isUnreachable) add(res(R.string.no_contact))
			if (r.bool("LOWBAT") == true || r.bool("LOW_BAT") == true || r.bool("LOWBAT_REPORTING") == true ||
				r.enum("FAULT_REPORTING") == "LOWBAT"
			) add(res(R.string.low_battery))
			if (r.enum("ERROR") == "SABOTAGE" || r.bool("SABOTAGE") == true) add(res(R.string.sabotage))
		}
		val variables = r.channel.datapoints.filter { it.isSystemVariable }.map { labelled(it.name, format(it, r.value(it))) }
		val tone = if (warnings.isNotEmpty() && view.tone != Tone.Alert) Tone.Warning else view.tone
		return view.copy(details = warnings + view.details + variables, tone = tone)
	}

	private fun labelled(label: String, value: UiText): UiText = when (value) {
		is UiText.Plain -> UiText.Plain("$label: ${value.text}")
		is UiText.Res -> UiText.Res(R.string.labelled, listOf(label, value))
	}

	private fun levelText(level: Double?, @StringRes zero: Int, @StringRes full: Int?): UiText = when {
		level == null -> NONE
		level <= 0.0 -> res(zero)
		level >= 1.0 && full != null -> res(full)
		else -> UiText.Plain(percent(level))
	}

	private fun onOff(on: Boolean?): UiText = if (on == null) NONE else res(if (on) R.string.on else R.string.off)

	private fun activeIf(condition: Boolean?) = if (condition == true) Tone.Active else Tone.Neutral

	private fun temperatureText(value: Double?) = value?.let { UiText.Plain(temperature(it)) } ?: NONE

	private fun temperature(value: Double) = decimal(value, 1, 1) + "\u00A0°C"

	private fun lux(value: Double) = quantity(value, if (abs(value) < 100) 1 else 0, "lx")

	private fun percent(level: Double) = integer(level.coerceAtMost(1.0) * 100) + "\u00A0%"

	private fun energyText(wattHours: Double) =
		if (abs(wattHours) >= 1000) quantity(wattHours / 1000, 1, "kWh") else quantity(wattHours, 0, "Wh")

	private fun integer(value: Double) = decimal(value, 0, 0)

	fun quantity(value: Double, maxDigits: Int, unit: String, minDigits: Int = 0) =
		decimal(value, minDigits, maxDigits) + if (unit.isEmpty()) "" else "\u00A0$unit"

	/** Expensive to create, and a diagram that is being moved needs dozens per frame. */
	private val formats = HashMap<Pair<Int, Int>, NumberFormat>()

	private fun decimal(value: Double, minDigits: Int, maxDigits: Int): String =
		formats.getOrPut(minDigits to maxDigits) {
			NumberFormat.getNumberInstance(locale).apply {
				minimumFractionDigits = minDigits
				maximumFractionDigits = maxDigits
			}
		}.format(value)

	private fun res(@StringRes id: Int, vararg args: Any) = UiText.Res(id, args.toList())

	/** Typed access that yields null for anything never received or flagged invalid by the device. */
	private class Reader(val channel: Channel, private val values: Map<Int, DpValue>) {
		fun has(name: String) = channel.datapoint(name) != null

		fun unit(name: String) = channel.datapoint(name)?.unit

		fun value(dp: Datapoint) = values[dp.id]

		val isUnreachable get() = values[channel.unreachId]?.raw == "true"

		private fun raw(name: String): String? {
			val dp = channel.datapoint(name) ?: return null
			val value = value(dp)?.takeIf { it.wasReceived && it.raw.isNotEmpty() } ?: return null
			val status = channel.datapoint("${name}_STATUS")
			val isUnknown = status != null && value(status)?.raw?.toIntOrNull()?.let(status.enumValues::getOrNull) == "UNKNOWN"
			return value.raw.takeUnless { isUnknown }
		}

		fun number(name: String): Double? = raw(name)?.toDoubleOrNull()

		fun bool(name: String): Boolean? = raw(name)?.toBooleanStrictOrNull()

		fun enum(name: String): String? =
			raw(name)?.toIntOrNull()?.let { channel.datapoint(name)?.enumValues?.getOrNull(it) }?.takeIf(String::isNotEmpty)
	}

	companion object {
		val NONE = UiText.Plain("–")
	}
}
