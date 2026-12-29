package io.github.twodeckhands.ccudeck

import io.github.twodeckhands.ccudeck.data.Diagram
import io.github.twodeckhands.ccudeck.data.DiagramParser
import io.github.twodeckhands.ccudeck.data.DiagramSource
import io.github.twodeckhands.ccudeck.data.Recording
import io.github.twodeckhands.ccudeck.ui.Period
import io.github.twodeckhands.ccudeck.ui.Scale
import io.github.twodeckhands.ccudeck.ui.chartData
import io.github.twodeckhands.ccudeck.ui.timeTicks
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Base64
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private val BERLIN = ZoneId.of("Europe/Berlin")
private const val STEP = 150L

class DiagramTest {
	/** Writes a file as RRD4J 0.2 does. [value] gets column and time; archives are (function, steps, rows). */
	private fun file(
		end: Long, columns: List<Pair<String, String>>, archives: List<Triple<String, Int, Int>>, value: (Int, Long) -> Double,
	): ByteArray {
		val size = 64 + columns.size * 128 + archives.sumOf { (_, _, rows) -> 56 + columns.size * (20 + 8 * rows) }
		val data = ByteBuffer.allocate(size)
		fun text(text: String) = text.padEnd(20).forEach(data::putChar)
		text("RRD4J, version 0.2")
		data.putLong(STEP).putInt(columns.size).putInt(archives.size).putLong(end)
		for ((name, type) in columns) {
			text(name)
			text(type)
			repeat(6) { data.putLong(0) }
		}
		for ((function, steps, rows) in archives) {
			text(function)
			data.putDouble(0.5).putInt(steps).putInt(rows)
			// The oldest row is somewhere in the middle.
			val oldest = rows / 3
			repeat(columns.size) { data.putInt(oldest).putDouble(0.0).putLong(0) }
			val span = STEP * steps
			val newest = end - end % span
			for (row in 0 until rows) {
				val age = rows - 1 - (row - oldest + rows) % rows
				for (column in columns.indices) data.putDouble(value(column, newest - age * span))
			}
		}
		assertEquals("the test itself writes a complete file", 0, data.remaining())
		return data.array()
	}

	private fun source(address: String, parameter: String, unit: String, isFlag: Boolean = false, kind: Int = 1) =
		DiagramSource("${address}_$kind", address, parameter, "Demo $address", unit, isFlag)

	private val end = ZonedDateTime.of(2026, 1, 15, 12, 0, 0, 0, BERLIN).toEpochSecond()

	@Test
	fun `definitions with escapes, missing names and broken sources`() {
		val lines = listOf(
			"""7.dic:Name=K\u00FCche\: Wetter""", "7.dic:Description=",
			"""7.dic:DataSources=ABC0000001\:1_2,ABC0000001,ACTUAL_TEMPERATURE,0,\#ff0000;ABC0000002\:4_1,ABC0000002,RAINING,0,\#00ff00;broken;"),y,Z""",
			"12.dic:Name=", "something else",
			"N\tABC0000001:1.ACTUAL_TEMPERATURE\t4\t°C\tSensor:1",
		)
		val diagrams = DiagramParser.diagrams(lines)
		assertEquals(listOf(7 to "Küche: Wetter", 12 to "12"), diagrams.map { it.id to it.name })
		assertEquals(
			listOf(
				DiagramSource("ABC0000001:1_2", "ABC0000001:1", "ACTUAL_TEMPERATURE", "Sensor:1", "°C"),
				DiagramSource("ABC0000002:4_1", "ABC0000002:4", "RAINING", "ABC0000002:4", ""),
			),
			diagrams.first().sources,
		)
		assertEquals("Sensor", diagrams.first().sources.first().shortName)
	}

	@Test
	fun `recordings keep columns and times apart`() {
		val bytes = file(end + 70, listOf("a" to "GAUGE", "b" to "COUNTER"), listOf(Triple("AVERAGE", 1, 1728))) { column, time ->
			if (column == 0) (time - end).toDouble() else -1.0
		}
		val packed = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()
		val recording = DiagramParser.recording(Base64.getMimeEncoder().encodeToString(packed).lines())!!
		assertEquals(listOf(false, true), recording.columns.map { it.isCounter })
		val day = recording.slice(end - 86_400, end + 70)
		assertEquals(end, day.end)
		assertEquals(576, day.size)
		assertArrayEquals(DoubleArray(576) { (it - 575) * 150.0 }, day.mean[0], 0.0)
		assertArrayEquals(DoubleArray(576) { -1.0 }, day.mean[1], 0.0)

		assertNull("cut off", Recording.read(ByteBuffer.wrap(bytes, 0, bytes.size - 8)))
		assertNull(DiagramParser.recording(emptyList()))
		assertNull("without a file, gzip only packs nothing", DiagramParser.recording(listOf("H4sIAAAAAAAAAwMAAAAAAAAAAAA=")))
	}

	@Test
	fun `older periods use the archive that reaches back far enough`() {
		val archives = listOf(Triple("AVERAGE", 1, 1728), Triple("AVERAGE", 12, 1488), Triple("MAX", 12, 1488))
		val recording = Recording.read(ByteBuffer.wrap(file(end, listOf("a" to "GAUGE"), archives) { _, time -> (time - end).toDouble() }))!!
		for (back in 0..5) {
			val slice = recording.slice(end - (back + 1) * 86_400, end - back * 86_400)
			assertEquals("day $back", if (back < 3) 150L else 1800L, slice.span)
			assertEquals("day $back", end - back * 86_400, slice.end)
			assertEquals("the value belongs to its time", (slice.end - end).toDouble(), slice.mean[0].last(), 0.0)
			assertEquals(86_400 / slice.span, slice.size.toLong())
		}
		assertEquals(end - 31 * 86_400, recording.oldest)
		assertEquals("nothing recorded", 0, recording.slice(end - 40 * 86_400, end - 39 * 86_400).size)
	}

	@Test
	fun `one panel per unit, targets share the colour`() {
		val diagram = Diagram(
			1, "Demo", "",
			listOf(
				source("ABC0000001:1", "SET_TEMPERATURE", "°C", kind = 1), source("ABC0000001:1", "ACTUAL_TEMPERATURE", "°C", kind = 2),
				source("ABC0000002:1", "RAINING", "", isFlag = true), source("ABC0000003:1", "HUMIDITY", "% rF"),
				source("ABC0000004:1", "HUMIDITY", "%"), source("ABC0000005:1", "ILLUMINATION", ""), source("ABC0000009:1", "WIND_SPEED", "km/h"),
			),
		)
		val columns = diagram.sources.dropLast(1).map { it.column to "GAUGE" }
		val recording = Recording.read(ByteBuffer.wrap(file(end, columns, listOf(Triple("AVERAGE", 1, 1728))) { column, _ -> column + 0.25 }))!!
		val data = chartData(diagram, recording, Period.Day, 0, BERLIN)
		assertEquals(listOf("°C", "%", "%", ""), data.panels.map { it.unit })
		assertEquals("not recorded: left out", listOf(listOf(0, 1), listOf(2), listOf(3, 4), listOf(5)), data.panels.map { p -> p.plots.map { it.index } })
		assertEquals(listOf(0, 0, 1, 2, 3, 4), data.panels.flatMap { it.plots }.map { it.slot })
		assertEquals("share of the time", 225.0, data.panels[1].plots[0].latest!!, 1e-9)
		assertEquals("only the actual value has a range", 1, data.panels[0].banded(null)?.index)
		assertNull(data.panels[2].banded(null))
		assertEquals(4, data.panels[2].banded(4)?.index)
	}

	@Test
	fun `counters are summed up per hour and local day`() {
		val diagram = Diagram(1, "Demo", "", listOf(source("ABC0000001:1", "RAIN_COUNTER", "mm")))
		val archives = listOf(Triple("AVERAGE", 1, 1728), Triple("AVERAGE", 12, 1488))
		// 1 mm per hour, nothing known before the 14th.
		val known = ZonedDateTime.of(2026, 1, 14, 0, 0, 0, 0, BERLIN).toEpochSecond()
		val recording = Recording.read(
			ByteBuffer.wrap(file(end, listOf("ABC0000001:1_1" to "COUNTER"), archives) { _, time -> if (time > known) 1 / 3600.0 else Double.NaN }),
		)!!
		val hours = chartData(diagram, recording, Period.Day, 0, BERLIN).panels.single()
		assertEquals(List(24) { 1.0 }, hours.plots[0].bars!!.map { Math.round(it.amount * 1e6) / 1e6 })
		assertEquals(24.0, hours.plots[0].total!!, 1e-6)
		assertEquals("columns start at zero", 0.0, hours.scale(null).min, 0.0)

		val week = chartData(diagram, recording, Period.Week, 0, BERLIN)
		val days = week.panels.single().plots[0].bars!!
		assertEquals(listOf(24L, 12L), days.map { Math.round(it.amount) })
		assertEquals(known, days.first().start)
		assertEquals("until midnight, so that the current day has its full width", days.last().end, week.end)
		assertEquals(false, week.hasEarlier)
	}

	@Test
	fun `short gaps are bridged, long ones stay`() {
		val diagram = Diagram(1, "Demo", "", listOf(source("ABC0000001:1", "POWER", "W"), source("ABC0000002:1", "SET_TEMPERATURE", "°C")))
		val columns = diagram.sources.map { it.column to "GAUGE" }
		// A report every hour, but nothing between 5 and 9 hours before the end.
		val recording = Recording.read(
			ByteBuffer.wrap(
				file(end, columns, listOf(Triple("AVERAGE", 1, 1728))) { _, time ->
					val ago = end - time
					if (ago % 3600 == 0L && ago !in 5 * 3600L + 1..<9 * 3600L) -ago / 3600.0 else Double.NaN
				},
			),
		)!!
		val (power, target) = chartData(diagram, recording, Period.Day, 0, BERLIN).panels.map { it.plots.single() }
		val last = power.mean.lastIndex
		assertEquals(-1.5, power.mean[last - 36], 1e-9)
		assertEquals("holds until the next report", -2.0, target.mean[last - 36], 1e-9)
		assertEquals(true, power.mean[last - 7 * 24].isNaN())
		assertEquals(0.0, power.latest!!, 0.0)
	}

	@Test
	fun `long periods are shown in days with their extremes`() {
		val diagram = Diagram(1, "Demo", "", listOf(source("ABC0000001:1", "POWER", "W")))
		val archives = listOf(Triple("AVERAGE", 144, 1464), Triple("MIN", 144, 1464), Triple("MAX", 144, 1464))
		// 100 W in the first quarter of every day (UTC), otherwise nothing.
		val bytes = file(end, listOf("ABC0000001:1_1" to "GAUGE"), archives) { _, time -> if (time % 86_400 == 21_600L) 100.0 else 0.0 }
		val data = chartData(diagram, Recording.read(ByteBuffer.wrap(bytes))!!, Period.Year, 0, BERLIN)
		val plot = data.panels.single().plots.single()
		assertEquals(86_400L, data.span)
		assertEquals(listOf(25.0), plot.mean.toList().distinct())
		assertEquals(0.0 to 100.0, plot.minimum to plot.maximum)
		assertEquals("room for the range", 100.0, data.panels.single().scale(null).max, 0.0)
		assertEquals("days begin at midnight UTC", 43_200L, data.middle(0) % 86_400)
		assertEquals(25.0, plot.average!!, 1e-9)

		val silentAtNight = file(end, listOf("ABC0000001:1_1" to "GAUGE"), archives) { _, time -> if (time % 86_400 == 0L) Double.NaN else 100.0 }
		val incomplete = chartData(diagram, Recording.read(ByteBuffer.wrap(silentAtNight))!!, Period.Year, 0, BERLIN)
		assertNull("the nights are missing", incomplete.panels.single().plots.single().average)
	}

	@Test
	fun `scales have few and round steps`() {
		assertEquals(listOf(18.0, 19.0, 20.0, 21.0, 22.0), Scale.of(18.3, 21.6).ticks)
		assertEquals(listOf(0.0, 2000.0, 4000.0, 6000.0), Scale.of(0.0, 5117.0).ticks)
		assertEquals(1, Scale.of(20.1, 21.3).digits)
		for ((low, high) in listOf(0.0 to 0.0, 21.5 to 21.5, -7.3 to -1.2, 0.0 to 0.04, 99.0 to 100.0, 0.0 to 163_830.0)) {
			val scale = Scale.of(low, high)
			assertEquals("$low..$high in ${scale.ticks}", true, scale.min <= low + 1e-9 && scale.max >= high - 1e-9 && scale.ticks.size in 2..7)
		}
	}

	@Test
	fun `time labels stay on round local times when the clock changes`() {
		val start = ZonedDateTime.of(2026, 3, 28, 20, 0, 0, 0, BERLIN)
		assertEquals(
			listOf(0, 6, 12, 18),
			timeTicks(Period.Day, start.toEpochSecond(), start.plusHours(24).toEpochSecond(), BERLIN).map { it.hour },
		)
		val year = timeTicks(Period.Year, start.toEpochSecond(), start.plusDays(366).toEpochSecond(), BERLIN)
		assertEquals(listOf(5, 7, 9, 11, 1, 3), year.map { it.monthValue })
		assertEquals(listOf(1), year.map { it.dayOfMonth }.distinct())
	}
}
