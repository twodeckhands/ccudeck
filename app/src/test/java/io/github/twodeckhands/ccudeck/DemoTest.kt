package io.github.twodeckhands.ccudeck

import io.github.twodeckhands.ccudeck.data.CcuError
import io.github.twodeckhands.ccudeck.data.CcuException
import io.github.twodeckhands.ccudeck.data.Channel
import io.github.twodeckhands.ccudeck.data.Command
import io.github.twodeckhands.ccudeck.data.Control
import io.github.twodeckhands.ccudeck.data.DemoCcu
import io.github.twodeckhands.ccudeck.data.DiagramParser
import io.github.twodeckhands.ccudeck.data.HeatingMode
import io.github.twodeckhands.ccudeck.data.RegaParser
import io.github.twodeckhands.ccudeck.data.RegaValue
import io.github.twodeckhands.ccudeck.data.Variable
import io.github.twodeckhands.ccudeck.data.VariableKind
import io.github.twodeckhands.ccudeck.ui.ChannelPresenter
import io.github.twodeckhands.ccudeck.ui.Period
import io.github.twodeckhands.ccudeck.ui.UiText
import io.github.twodeckhands.ccudeck.ui.chartData
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoTest {
	private val zone = ZoneId.systemDefault()
	private var now = ZonedDateTime.of(2026, 5, 20, 13, 0, 0, 0, zone).toInstant().toEpochMilli()
	private var isGerman = false
	private val ccu = DemoCcu({ isGerman }, { now })

	private suspend fun inventory() = RegaParser.inventory(ccu.inventoryText())

	private suspend fun channel(name: String) = inventory().channels.values.first { it.name == name }

	private suspend fun value(channel: Channel, parameter: String) = channel.datapoint(parameter)!!.id.let { ccu.values(listOf(it)).getValue(it).raw }

	private suspend fun number(channel: Channel, parameter: String) = value(channel, parameter).toDouble()

	private suspend fun messageCount() = ccu.values(listOf(Variable.ALARM_COUNT, Variable.SERVICE_COUNT)).values.sumOf { it.raw.toDouble() }.toInt()

	@Test
	fun everyDeviceShowsSomething() = runBlocking {
		val inventory = inventory()
		assertEquals(7, inventory.categories.size)
		val presenter = ChannelPresenter(Locale.ENGLISH)
		for (category in inventory.categories) {
			val channels = inventory.channelsOf(category.id)
			assertEquals(category.channelIds.size, channels.size)
			assertTrue(category.name, channels.isNotEmpty())
			for (channel in channels) {
				val view = presenter.present(channel, ccu.values(channel.listIds))
				assertNotEquals(channel.name, ChannelPresenter.NONE, view.primary)
			}
		}
	}

	@Test
	fun idsAreUniqueAndUnlikeThoseOfARealCcu() = runBlocking {
		val inventory = inventory()
		val channels = inventory.channels.values
		val ids = inventory.categories.map { it.id } + channels.flatMap { c -> listOfNotNull(c.id, c.unreachId) + c.datapoints.map { it.id } } +
			ccu.programs().map { it.id } + ccu.variables().map { it.id }.filter { it > Variable.SERVICE_COUNT } +
			ccu.messages().filterNot { it.isAlarm }.map { it.id } + DiagramParser.diagrams(ccu.diagramLines()).map { it.id }
		assertEquals(ids.size, ids.distinct().size)
		assertTrue(ids.all { it >= 9_000_000 })
	}

	@Test
	fun namesFollowTheLanguage() = runBlocking {
		val english = inventory().channels.mapValues { it.value.name }
		isGerman = true
		val german = inventory().channels.mapValues { it.value.name }
		assertEquals(english.keys, german.keys)
		assertTrue(english.all { (id, name) -> name != german[id] })
		assertTrue(ccu.programs().any { it.name == "Gute Nacht" })
		assertTrue(ccu.variables().any { it.name == "Paketbox" })
	}

	@Test
	fun lampsObey() = runBlocking {
		val lamp = channel("Kitchen worktop")
		assertEquals("false", value(lamp, "STATE"))
		ccu.send(listOf((Control.of(lamp) as Control.Toggle).set(true)))
		assertEquals("true", value(lamp, "STATE"))
		val dimmer = channel("Bedroom light")
		ccu.send(listOf((Control.of(dimmer) as Control.Dimmer).set(0.35)))
		assertEquals(0.35, number(dimmer, "LEVEL"), 0.001)
	}

	@Test
	fun blindsMoveAndStop() = runBlocking {
		val blind = channel("Bedroom blind")
		val cover = Control.of(blind) as Control.Cover
		ccu.send(listOf(cover.set(1.0)))
		assertEquals(0.0, number(blind, "LEVEL"), 0.001)
		now += 5000
		assertEquals(0.25, number(blind, "LEVEL"), 0.001)
		assertEquals("1", value(blind, "PROCESS"))
		ccu.send(listOf(cover.stop()!!))
		now += 5000
		assertEquals(0.25, number(blind, "LEVEL"), 0.001)
		assertEquals("0", value(blind, "PROCESS"))
		ccu.send(listOf(cover.set(0.1)))
		now += 60_000
		assertEquals(0.1, number(blind, "LEVEL"), 0.001)
	}

	@Test
	fun thermostatsChangeTemperatureAndMode() = runBlocking {
		val radiator = channel("Bathroom radiator")
		val thermostat = Control.of(radiator) as Control.Thermostat
		assertEquals(21.0, number(radiator, "SET_POINT_TEMPERATURE"), 0.0)
		ccu.send(listOf(thermostat.set(23.5)))
		assertEquals(23.5, number(radiator, "SET_POINT_TEMPERATURE"), 0.0)
		ccu.send(listOf(thermostat.mode(HeatingMode.Manual, 23.5)!!))
		assertEquals("1", value(radiator, "SET_POINT_MODE"))
		ccu.send(listOf(thermostat.mode(HeatingMode.Boost, 23.5)!!))
		assertEquals("true", value(radiator, "BOOST_MODE"))
		assertEquals(1.0, number(radiator, "LEVEL"), 0.0)
		now += 6 * 60_000
		assertEquals("false", value(radiator, "BOOST_MODE"))
		ccu.send(listOf(thermostat.mode(HeatingMode.Auto, 23.5)!!))
		assertEquals("0", value(radiator, "SET_POINT_MODE"))
		assertEquals(21.0, number(radiator, "SET_POINT_TEMPERATURE"), 0.0)
	}

	@Test
	fun programsDoWhatTheySay() = runBlocking {
		val goodNight = ccu.programs().first { it.name == "Good night" }
		ccu.runProgram(goodNight.id)
		now += 60_000
		val inventory = inventory()
		val presenter = ChannelPresenter(Locale.ENGLISH)
		for (name in listOf("Lighting" to R.string.off, "Blinds" to R.string.closed)) {
			for (channel in inventory.channelsOf(inventory.categories.first { it.name == name.first }.id)) {
				assertEquals(channel.name, UiText.Res(name.second), presenter.present(channel, ccu.values(channel.listIds)).primary)
			}
		}
		assertNotEquals(goodNight.lastRun, ccu.programs().first { it.id == goodNight.id }.lastRun)
		ccu.setProgramActive(goodNight.id, true)
		assertTrue(ccu.programs().first { it.id == goodNight.id }.isActive)
	}

	@Test
	fun variablesKeepWhatIsEntered() = runBlocking {
		for (variable in ccu.variables().filter { it.isEditable }) {
			val value = when (variable.kind) {
				VariableKind.Logic, VariableKind.Alarm -> RegaValue.Flag(false)
				VariableKind.Choice -> RegaValue.Whole(2)
				VariableKind.Number -> variable.numberFrom("12,5")!!
				VariableKind.Text -> variable.textFrom("Say \"hello\"")!!
			}
			ccu.send(listOf(Command(variable.id, value)))
			assertEquals(variable.name, value.raw, ccu.variables().first { it.id == variable.id }.raw)
		}
	}

	@Test
	fun confirmedMessagesDisappear() = runBlocking {
		val messages = ccu.messages()
		assertEquals(messages.size, messageCount())
		assertTrue(messages.first().isAlarm)
		ccu.confirm(messages.map { it.id })
		val left = ccu.messages()
		assertTrue(left.isNotEmpty())
		assertTrue(left.none { it.canConfirm })
		assertEquals(left.size, messageCount())
	}

	@Test
	fun programsRanAtFittingTimesOfDay() = runBlocking {
		val lastRuns = ccu.programs().associate { it.name to it.lastRun }
		assertEquals("this morning", "2026-05-20 06:30:00", lastRuns["Good morning"])
		assertEquals("not later today", "2026-05-19 22:50:00", lastRuns["Good night"])
	}

	@Test
	fun unknownTargetsAreRejected() = runBlocking {
		fun rejected(action: suspend () -> Unit) = assertEquals(
			CcuError.CommandRejected, runCatching { runBlocking { action() } }.exceptionOrNull().let { (it as CcuException).error },
		)
		rejected { ccu.send(listOf(Command(1234, RegaValue.Flag(true)))) }
		rejected { ccu.send(listOf(Command(Variable.ALARM_COUNT, RegaValue.Whole(0)))) }
		rejected { ccu.send(listOf(Command(channel("Solar panels").datapoint("POWER")!!.id, RegaValue.Whole(0)))) }
		rejected { ccu.runProgram(1234) }
	}

	@Test
	fun diagramsAreFilledAndFitTheCurrentValues() = runBlocking {
		val inventory = inventory()
		for (diagram in DiagramParser.diagrams(ccu.diagramLines())) {
			val recording = ccu.recording(diagram.id)
			for (period in Period.entries) {
				val data = chartData(diagram, recording, period, 0, zone)
				val plots = data.panels.flatMap { it.plots }
				assertEquals("${diagram.name} $period", diagram.sources.size, plots.size)
				assertTrue("${diagram.name} $period", plots.none { it.isEmpty })
			}
			val plots = chartData(diagram, recording, Period.Day, 0, zone).panels.flatMap { it.plots }
			for (plot in plots.filter { it.bars == null }) {
				val channel = inventory.channels.values.first { it.address == plot.source.address }
				assertEquals("${diagram.name} ${plot.source.parameter}", number(channel, plot.source.parameter), plot.latest!!, 1.0)
			}
		}
	}

	@Test
	fun weatherIsPlausible() = runBlocking {
		val weather = DiagramParser.diagrams(ccu.diagramLines()).first { it.name == "Weather" }
		val year = chartData(weather, ccu.recording(weather.id), Period.Year, 0, zone).panels.flatMap { it.plots }
		val temperature = year.first { it.source.parameter == "ACTUAL_TEMPERATURE" }
		assertTrue("${temperature.minimum}", temperature.minimum!! in -20.0..0.0)
		assertTrue("${temperature.maximum}", temperature.maximum!! in 25.0..38.0)
		val rain = year.first { it.bars != null }
		assertTrue("${rain.total} mm", rain.total!! in 400.0..1200.0)
		val solar = DiagramParser.diagrams(ccu.diagramLines()).first { it.name == "Solar panels" }
		val power = chartData(solar, ccu.recording(solar.id), Period.Day, 0, zone).panels.flatMap { it.plots }.first { it.bars == null }
		assertEquals("dark at night", 0.0, power.minimum!!, 0.0)
		assertTrue("${power.maximum} W", power.maximum!! in 500.0..5200.0)
	}

	@Test
	fun whatIsOutOfReachSaysSo() = runBlocking {
		val inventory = inventory()
		val values = ccu.values(inventory.channels.values.mapNotNull { it.unreachId })
		assertEquals(listOf("Garden shed thermometer"), inventory.channels.values.filter { values[it.unreachId]?.raw == "true" }.map { it.name })
		assertNull(ccu.values(listOf(1234))[1234])
		assertFalse(values.isEmpty())
	}
}
