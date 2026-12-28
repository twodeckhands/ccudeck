package app.ccudeck

import app.ccudeck.data.Channel
import app.ccudeck.data.Command
import app.ccudeck.data.Control
import app.ccudeck.data.DpValue
import app.ccudeck.data.HeatingMode
import app.ccudeck.data.IncompleteResponseException
import app.ccudeck.data.Program
import app.ccudeck.data.ReadBack
import app.ccudeck.data.RegaParser
import app.ccudeck.data.RegaScripts
import app.ccudeck.data.RegaValue
import app.ccudeck.data.displayNames
import app.ccudeck.ui.ChannelPresenter
import app.ccudeck.ui.ChannelView
import app.ccudeck.ui.Slot
import app.ccudeck.ui.Tone
import app.ccudeck.ui.UiText
import app.ccudeck.ui.dropSlot
import app.ccudeck.ui.localTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NOW = "2026-01-02 03:04:05"
private const val NEVER = "1970-01-01 01:00:00"
private const val TRAILER = "<xml><exec>/tclrega.exe</exec><sessionId></sessionId></xml>"
private const val STATUS = "NORMAL;UNKNOWN;OVERFLOW"

class ChannelTest {
	private val presenter = ChannelPresenter(Locale.GERMANY)

	/** Datapoint rows: name|valueType|unit|enum|value, optionally |timestamp. Goes through the real parser. */
	private fun channel(type: String, vararg rows: String): Pair<Channel, Map<Int, DpValue>> {
		val fields = rows.map { it.split('|') }
		val structure = buildString {
			append("F\t1\tTest\t10\r\nC\t10\tDemo\tABC0000001:1\t$type\tDEMO-DEVICE\tDemo device\r\n")
			fields.forEachIndexed { i, f ->
				val name = if (f[0].startsWith("$")) f[0].drop(1) else "HmIP-RF.ABC0000001:1.${f[0]}"
				append("P\t${100 + i}\t10\t$name\t${f[1]}\t${if (f[4] == "W") 7 else 5}\t${f[2]}\t${f[3]}\r\n")
			}
			append("END\r\n$TRAILER")
		}
		val values = fields.withIndex().joinToString("", postfix = "END\r\n$TRAILER") { (i, f) ->
			"${100 + i}\t${f[4]}\t${f.getOrElse(5) { NOW }}\r\n"
		}
		return RegaParser.inventory(structure).channels.getValue(10) to RegaParser.values(values)
	}

	private fun present(type: String, vararg rows: String): ChannelView = channel(type, *rows).let { (c, v) -> presenter.present(c, v) }

	private fun res(id: Int, vararg args: Any) = UiText.Res(id, args.toList())

	@Test
	fun `incomplete answers are rejected`() {
		assertThrows(IncompleteResponseException::class.java) { RegaParser.inventory("F\t1\tLight\t10\r\n$TRAILER") }
		assertThrows(IncompleteResponseException::class.java) { RegaParser.values("") }
	}

	@Test
	fun `text values may contain line breaks and tabs`() {
		val values = RegaParser.values("7\tfirst\nsecond\tx\t$NOW\r\n8\ttrue\t$NOW\r\nEND\r\n$TRAILER")
		assertEquals(DpValue("first\nsecond\tx", NOW), values[7])
		assertEquals(DpValue("true", NOW), values[8])
	}

	@Test
	fun `contacts report bool or enum depending on generation`() {
		assertEquals(res(R.string.open), present("SHUTTER_CONTACT", "STATE|2|||true").primary)
		assertEquals(res(R.string.closed), present("SHUTTER_CONTACT", "STATE|16||CLOSED;OPEN|0").primary)
		assertEquals(res(R.string.tilted), present("ROTARY_HANDLE_TRANSCEIVER", "STATE|16||CLOSED;TILTED;OPEN|1").primary)
	}

	@Test
	fun `channel numbers are hidden unless names become ambiguous`() {
		val (template) = channel("SWITCH")
		val names = displayNames(listOf("Lamp:3", "Sensor:1", "Sensor:3", "Plain").mapIndexed { i, n -> template.copy(id = i, name = n) })
		assertEquals(listOf("Lamp", "Sensor:1", "Sensor:3", "Plain"), names.values.toList())
	}

	@Test
	fun `sabotage is found behind empty enum entries`() {
		val view = present("SHUTTER_CONTACT", "STATE|2|||false", "ERROR|16||NO_ERROR;;;;;;;SABOTAGE|7")
		assertEquals(Tone.Warning, view.tone)
		assertTrue(res(R.string.sabotage) in view.details)
	}

	@Test
	fun `cover level`() {
		assertEquals(res(R.string.open), present("BLIND", "LEVEL|4|100%||1.000000").primary)
		assertEquals(res(R.string.closed), present("SHUTTER_VIRTUAL_RECEIVER", "LEVEL|4|100%||0.000000").primary)
		assertEquals(UiText.Plain("35\u00A0%"), present("BLIND", "LEVEL|4|100%||0.350000").primary)
	}

	@Test
	fun `classic and HmIP thermostats use different datapoints`() {
		val classic = present(
			"THERMALCONTROL_TRANSMIT", "ACTUAL_TEMPERATURE|4|°C||18.700000", "SET_TEMPERATURE|4|°C||16.000000",
			"CONTROL_MODE|16||AUTO-MODE;MANU-MODE;PARTY-MODE;BOOST-MODE|0", "ACTUAL_HUMIDITY|4|%||62.000000",
		)
		assertEquals(UiText.Plain("18,7\u00A0°C"), classic.primary)
		assertEquals(listOf(res(R.string.target, "16,0\u00A0°C"), res(R.string.mode_auto), res(R.string.humidity, "62")), classic.details)

		val hmip = present(
			"HEATING_CLIMATECONTROL_TRANSCEIVER", "ACTUAL_TEMPERATURE|4|°C||11.300000", "SET_POINT_TEMPERATURE|4|°C||4.500000",
			"SET_POINT_MODE|16|||1", "LEVEL|4|||0.420000", "VALVE_STATE|16||STATE_NOT_AVAILABLE;RUN_TO_START|1",
			"WINDOW_STATE|16||CLOSED;OPEN|1",
		)
		assertEquals(
			listOf(res(R.string.target_off), res(R.string.mode_manual), res(R.string.valve, "42"), res(R.string.window_open)),
			hmip.details,
		)
	}

	@Test
	fun `meter shows power and energy`() {
		val power = present("ENERGIE_METER_TRANSMITTER", "POWER|4|W||744.000000", "GAS_FLOW|4|m3/h||0.000000|$NEVER")
		assertEquals(UiText.Plain("744\u00A0W"), power.primary)
		assertTrue(power.details.isEmpty())
		val energy = present("ENERGIE_METER_TRANSMITTER", "ENERGY_COUNTER|4|Wh||14250500.000000", "ENERGY_COUNTER_STATUS|16||$STATUS|0")
		assertEquals(UiText.Plain("14.250,5\u00A0kWh"), energy.primary)
	}

	@Test
	fun `values flagged unknown or never received are not shown as zero`() {
		val unknown = present("ENERGIE_METER_TRANSMITTER", "ENERGY_COUNTER|4|Wh||0.000000", "ENERGY_COUNTER_STATUS|16||$STATUS|1")
		assertEquals(ChannelPresenter.NONE, unknown.primary)
		assertEquals(ChannelPresenter.NONE, present("CLIMATE_TRANSCEIVER", "ACTUAL_TEMPERATURE|4|°C||0.000000|$NEVER").primary)
	}

	@Test
	fun `temperature-only sensor such as ELV-SH-PTI2`() {
		val view = present("CLIMATE_TRANSCEIVER", "ACTUAL_TEMPERATURE|4|°C||9.600000", "ACTUAL_TEMPERATURE_STATUS|16||$STATUS|0")
		assertEquals(UiText.Plain("9,6\u00A0°C"), view.primary)
	}

	@Test
	fun `smoke alarm outranks low battery`() {
		assertEquals(Tone.Alert, present("SMOKE_DETECTOR", "STATE|2|||true", "LOWBAT|2|||true").tone)
	}

	@Test
	fun `attached system variables are listed`() {
		val view = present("SWITCH", "STATE|2|||true", "\$Fan auto|2|||false")
		assertEquals(listOf(res(R.string.labelled, "Fan auto", res(R.string.no))), view.details)
	}

	private fun control(type: String, vararg rows: String) = Control.of(channel(type, *rows).first)

	@Test
	fun `controls follow the writable datapoints`() {
		assertEquals(Command(100, RegaValue.Flag(true)), (control("SWITCH_VIRTUAL_RECEIVER", "STATE|2|||W") as Control.Toggle).set(true))
		assertNull(control("SWITCH_TRANSMITTER", "STATE|2|||true"))
		assertNull(control("SHUTTER_CONTACT", "STATE|2|||true"))
		assertTrue(control("DIMMER", "LEVEL|6|100%||W") is Control.Dimmer)
		val cover = control("BLIND", "LEVEL|4|100%||W", "STOP|2|||W") as Control.Cover
		assertEquals(Command(101, RegaValue.Flag(true), showImmediately = false), cover.stop())
	}

	@Test
	fun `reading back ends when the device is done`() {
		fun level(id: Int, value: String) = mapOf(id to DpValue(value, NOW))
		val (classic) = channel("BLIND", "LEVEL|4|100%||W", "STOP|2|||W")
		val up = ReadBack(classic, Command(100, RegaValue.Decimal(1.0), showImmediately = false))
		assertEquals(false, up.isDone(level(100, "0.180000")))
		assertEquals(true, up.isDone(level(100, "1.000000")))

		val (hmip) = channel("SHUTTER_VIRTUAL_RECEIVER", "LEVEL|4|100%||W", "PROCESS|16||STABLE;NOT_STABLE|0")
		val half = ReadBack(hmip, Command(100, RegaValue.Decimal(0.5), showImmediately = false))
		assertTrue(101 in half.datapointIds)
		assertEquals("not started yet", false, half.isDone(level(100, "0.0") + level(101, "0")))
		assertEquals(false, half.isDone(level(100, "0.3") + level(101, "1")))
		assertEquals("stopped at the wall switch", true, half.isDone(level(100, "0.4") + level(101, "0")))
		assertTrue("a stop needs no long watch", ReadBack(classic, Command(101, RegaValue.Flag(true), false)).pauses.sum() < 10_000)
	}

	@Test
	fun `dragged rows change places once and may skip several`() {
		val rows = List(5) { Slot(it, it, it * 100f, 100f) }
		assertNull(dropSlot(rows[1], 140f, rows))
		assertEquals(2, dropSlot(rows[1], 160f, rows)?.key)
		assertEquals(4, dropSlot(rows[1], 390f, rows)?.key)
		assertEquals(0, dropSlot(rows[2], 10f, rows)?.key)
		// Row 1 has just changed places with the higher row 2, which must not make it go back.
		val after = listOf(Slot(2, 1, 100f, 160f), Slot(1, 2, 260f, 100f))
		assertNull(dropSlot(after[1], 181f, after))
	}

	@Test
	fun `heating mode uses the datapoints of the device generation`() {
		val classic = control("THERMALCONTROL_TRANSMIT", "SET_TEMPERATURE|4|||W", "CONTROL_MODE|16|||0", "MANU_MODE|4|||W") as Control.Thermostat
		assertEquals(Command(102, RegaValue.Decimal(21.5), false), classic.mode(HeatingMode.Manual, 21.5))
		assertNull("CONTROL_MODE is read-only here", classic.mode(HeatingMode.Auto, 21.5))
		val hmip = control("HEATING_CLIMATECONTROL_TRANSCEIVER", "SET_POINT_TEMPERATURE|4|||W", "CONTROL_MODE|16|||W") as Control.Thermostat
		assertEquals(Command(101, RegaValue.Whole(1), false), hmip.mode(HeatingMode.Manual, 21.5))
		assertEquals(Control.Thermostat.MAX, (hmip.set(99.0).value as RegaValue.Decimal).value, 0.0)
	}

	@Test
	fun `write script contains plain literals`() {
		val script = RegaScripts.write(listOf(Command(7, RegaValue.Flag(true)), Command(8, RegaValue.Decimal(0.35))))
		assertTrue("dom.GetObject(7); if (o) { o.State(true); n = n + 1; }" in script)
		assertTrue("dom.GetObject(8); if (o) { o.State(0.350); n = n + 1; }" in script)
		assertEquals(2, RegaParser.acceptedCommands("2\r\nEND\r\n$TRAILER"))
	}

	@Test
	fun `programs with marks, line breaks and no run yet`() {
		val programs = RegaParser.programs(
			"G\t5\tevening\ttrue\ttrue\tfalse\t$NOW\tfirst\nsecond\tx\r\nG\t6\tCleanup\tfalse\ttrue\ttrue\t$NEVER\t\r\n" +
				"G\t7\tAlarm\tfalse\tfalse\tfalse\t\t\r\n" +
				// reported again by the list of internal programs
				"G\t6\tCleanup\tfalse\ttrue\ttrue\t$NEVER\t\r\nEND\r\n$TRAILER",
		)
		assertEquals("internal ones come last", listOf("evening", "Alarm", "Cleanup"), programs.map { it.name })
		assertEquals(listOf(false, true, true), programs.map { it.isInternal })
		assertEquals(Program(5, "evening", "first\nsecond\tx", isActive = true, isInternal = false, lastRun = NOW), programs.first())
		assertNull(programs[1].lastRun)
	}

	@Test
	fun `light switches get a bulb, plugs the power symbol`() {
		fun icon(type: String, device: String) =
			channel(type, "STATE|2|||true").let { (c, v) -> presenter.present(c.copy(deviceType = device), v).icon }
		assertEquals(R.drawable.ic_lightbulb, icon("SWITCH", "HM-LC-Sw1-DR"))
		assertEquals(R.drawable.ic_power_settings_new, icon("SWITCH", "HM-LC-Sw1-Pl-DN-R1"))
		assertEquals(R.drawable.ic_lightbulb, icon("SWITCH_VIRTUAL_RECEIVER", "HmIP-BS2"))
		assertEquals(R.drawable.ic_power_settings_new, icon("SWITCH_VIRTUAL_RECEIVER", "HmIP-BSM"))
	}

	@Test
	fun `times use the local format`() {
		assertEquals("02.01.2026, 03:04", localTime(NOW, Locale.GERMANY))
		assertEquals("soon", localTime("soon", Locale.GERMANY))
	}

	@Test
	fun `unknown channel types fall back to their values`() {
		val view = present("FUTURE_SENSOR", "CONCENTRATION|16|ppm||612", "CONCENTRATION_STATUS|16||$STATUS|0", "QUALITY|16||GOOD;BAD|0")
		assertEquals(UiText.Plain("612\u00A0ppm"), view.primary)
		assertEquals(listOf(UiText.Plain("QUALITY: GOOD")), view.details)
	}
}
