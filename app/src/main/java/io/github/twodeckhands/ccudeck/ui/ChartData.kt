package io.github.twodeckhands.ccudeck.ui

import androidx.annotation.StringRes
import io.github.twodeckhands.ccudeck.R
import io.github.twodeckhands.ccudeck.data.Diagram
import io.github.twodeckhands.ccudeck.data.DiagramSource
import io.github.twodeckhands.ccudeck.data.Recording
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

private const val HOUR = 3600L
private const val DAY = 24 * HOUR

/**
 * Stretches of time to choose from. Lines get one point per [resolution] seconds, since more would only be a blur on
 * a phone. Counters are summed up per [bucket], of which the period has [buckets].
 */
enum class Period(@param:StringRes val label: Int, val seconds: Long, val resolution: Long, val buckets: Long, val bucket: ChronoUnit) {
	Day(R.string.period_day, DAY, 150, 24, ChronoUnit.HOURS),
	Week(R.string.period_week, 7 * DAY, HOUR / 2, 7, ChronoUnit.DAYS),
	Month(R.string.period_month, 31 * DAY, 2 * HOUR, 31, ChronoUnit.DAYS),
	Year(R.string.period_year, 366 * DAY, DAY, 12, ChronoUnit.MONTHS),
	FiveYears(R.string.period_five_years, 1830 * DAY, 7 * DAY, 60, ChronoUnit.MONTHS),
}

/** What a counter gained between [start] and [end]. */
data class Bar(val start: Long, val end: Long, val amount: Double)

/** One data source, drawn as a line or, with [bars], as columns. */
class Plot(
	/** Position within the diagram, which stays the same whatever else is shown. */
	val index: Int,
	val source: DiagramSource,
	/** Number of the colour. A target has the colour of the actual value it belongs to. */
	val slot: Int,
	val mean: DoubleArray,
	val low: DoubleArray,
	val high: DoubleArray,
	val bars: List<Bar>?,
	/** Null if too much is missing for an honest answer. */
	val average: Double?,
	/** The newest value of all, whatever period is shown. */
	val latest: Double?,
) {
	val isTarget get() = source.isTarget
	val minimum get() = low.filterNot(Double::isNaN).minOrNull()
	val maximum get() = high.filterNot(Double::isNaN).maxOrNull()
	val total get() = bars?.sumOf { it.amount }
	val isEmpty get() = bars?.isEmpty() ?: mean.all(Double::isNaN)
}

val DiagramSource.isTarget get() = parameter == "SET_TEMPERATURE" || parameter == "SET_POINT_TEMPERATURE"

/** Values of one unit share a panel; values of different units never share an axis. */
class Panel(val unit: String, val plots: List<Plot>) {
	val isBars = plots.any { it.bars != null }

	/** The range between lowest and highest value is only worth showing where it does not hide other lines. */
	fun banded(highlighted: Int?): Plot? =
		plots.firstOrNull { it.index == highlighted } ?: plots.filterNot { it.isTarget }.singleOrNull()

	/** Covers all lines, and the range of the one that shows it. */
	fun scale(highlighted: Int?): Scale {
		if (isBars) return Scale.of(0.0, plots.maxOf { p -> p.bars.orEmpty().maxOfOrNull { it.amount } ?: 0.0 })
		val banded = banded(highlighted)
		val lowest = plots.mapNotNull { p -> if (p === banded) p.minimum else p.mean.filterNot(Double::isNaN).minOrNull() }.minOrNull() ?: 0.0
		val highest = plots.mapNotNull { p -> if (p === banded) p.maximum else p.mean.filterNot(Double::isNaN).maxOrNull() }.maxOrNull() ?: 0.0
		return if (unit in ZERO_BASED && lowest >= 0) Scale.of(0.0, highest) else Scale.of(lowest, highest)
	}

	private companion object {
		/** Zero means nothing here, unlike for temperatures, so the distance to it has to be visible. */
		val ZERO_BASED = setOf("W", "lx", "km/h", "m/s", "mm", "mA", "")
	}
}

/** An axis that starts and ends at round numbers. */
class Scale(val ticks: List<Double>, val digits: Int) {
	val min get() = ticks.first()
	val max get() = ticks.last()

	companion object {
		fun of(lowest: Double, highest: Double): Scale {
			val spread = (highest - lowest).takeIf { it > 1e-9 } ?: maxOf(1.0, abs(highest) * 0.1)
			val raw = spread / 4
			val power = 10.0.pow(floor(log10(raw)))
			val step = listOf(1.0, 2.0, 5.0, 10.0).first { it * power >= raw * 0.999 } * power
			val first = floor(lowest / step + 1e-6).toLong()
			val last = maxOf(ceil(highest / step - 1e-6).toLong(), first + 1)
			return Scale((first..last).map { it * step }, digits = if (step >= 1) 0 else ceil(-log10(step) - 1e-6).toInt())
		}
	}
}

/** The axis goes from [start] to [end]. Row i of the values stands for [span] seconds from [firstRow] + i * [span] on. */
class ChartData(
	val start: Long, val end: Long, private val firstRow: Long, val span: Long, private val size: Int,
	val panels: List<Panel>, val hasEarlier: Boolean,
) {
	val isEmpty = panels.all { panel -> panel.plots.all { it.isEmpty } }

	/** The middle of the time a row stands for. */
	fun middle(row: Int) = firstRow + row * span + span / 2

	/** Null if there are no rows at all. */
	fun rowAt(time: Long): Int? = if (size == 0) null else ((time - firstRow) / span).toInt().coerceIn(0, size - 1)
}

/** [back] counts whole periods into the past. */
fun chartData(diagram: Diagram, recording: Recording, period: Period, back: Int, zone: ZoneId): ChartData {
	// The file cuts names after 20 characters.
	val columns = diagram.sources.map { source -> recording.columns.indexOfFirst { it.name == source.column.take(20) } }
	val (start, end) =
		if (columns.any { it >= 0 && recording.columns[it].isCounter }) {
			// Whole hours, days or months, so that every column is complete except for the current one.
			val next = Instant.ofEpochSecond(recording.lastUpdate - 1).atZone(zone).startOf(period.bucket).plus(1, period.bucket)
			listOf(back + 1, back).map { next.minus(it * period.buckets, period.bucket).toEpochSecond() }
		} else listOf(back + 1, back).map { recording.lastUpdate - it * period.seconds }
	val slice = recording.slice(start, end)
	val perPoint = (period.resolution / slice.span).toInt().coerceAtLeast(1)
	val span = slice.span * perPoint
	// The newest rows are left out if they do not fill a point.
	val skipped = (slice.end % span / slice.span).toInt().coerceAtMost(slice.size)
	val size = (slice.size - skipped) / perPoint

	val slots = diagram.sources.map { it.address }.distinct()
	val plots = diagram.sources.mapIndexedNotNull { index, source ->
		val column = columns[index]
		if (column < 0) return@mapIndexedNotNull null
		val factor = if (source.isFlag || source.unit == "100%") 100.0 else 1.0
		fun points(values: List<DoubleArray>, reduce: (List<Double>) -> Double): DoubleArray {
			val known = values[column].bridged(maxOf(MAX_GAP / slice.span, 4L).toInt(), hold = source.isTarget || source.isFlag)
			return DoubleArray(size) { point ->
				val from = known.size - skipped - (size - point) * perPoint
				val rows = (from until from + perPoint).map(known::get).filterNot(Double::isNaN)
				if (rows.isEmpty()) Double.NaN else reduce(rows) * factor
			}
		}
		val mean = points(slice.mean) { it.average() }
		Plot(
			index, source, slots.indexOf(source.address), mean, low = points(slice.low) { it.min() }, high = points(slice.high) { it.max() },
			bars = if (recording.columns[column].isCounter) bars(slice, slice.mean[column], period.bucket, zone) else null,
			average = mean.filterNot(Double::isNaN).takeIf { slice.span <= MAX_GAP || slice.mean[column].isMostlyKnown() }?.average()?.takeUnless(Double::isNaN),
			latest = recording.latest(column)?.times(factor),
		)
	}
	val panels = plots.groupBy { Triple(displayUnit(it.source), it.source.isFlag, it.bars != null) }.map { (key, group) -> Panel(key.first, group) }
	return ChartData(start, end, slice.end - (skipped + size * perPoint) * slice.span, span, size, panels, hasEarlier = start > recording.oldest)
}

/** Seconds a device may be silent without leaving a gap. Many only report every hour while nothing changes. */
private const val MAX_GAP = 3 * HOUR

/**
 * The CCU stores nothing for a quarter of a day if the device was silent for most of it. For solar panels that is
 * every night, so that the rest would give a far too high average. The time before the first value does not count.
 */
private fun DoubleArray.isMostlyKnown(): Boolean {
	val recorded = dropWhile(Double::isNaN)
	return recorded.count { !it.isNaN() } >= 0.9 * recorded.size
}

/** Fills short gaps: with the value before if it only changes in steps ([hold]), otherwise with a straight line. */
private fun DoubleArray.bridged(maxRows: Int, hold: Boolean): DoubleArray {
	val result = copyOf()
	var known = -1
	for (row in indices) {
		if (this[row].isNaN()) continue
		if (known >= 0 && row - known <= maxRows) for (missing in known + 1 until row) {
			result[missing] = if (hold) this[known] else this[known] + (this[row] - this[known]) * (missing - known) / (row - known)
		}
		known = row
	}
	return result
}

private fun displayUnit(source: DiagramSource) = when (source.unit) {
	"" -> if (source.isFlag) "%" else ""
	"100%", "% rF" -> "%"
	"Lux" -> "lx"
	else -> source.unit
}

/** Turns growth per second into amounts per hour, day or month of the local time. */
private fun bars(slice: Recording.Slice, rates: DoubleArray, bucket: ChronoUnit, zone: ZoneId): List<Bar> {
	val bars = mutableListOf<Bar>()
	for (row in rates.indices) {
		if (rates[row].isNaN()) continue
		val amount = rates[row] * slice.span
		val middle = slice.time(row) - slice.span / 2
		val last = bars.lastOrNull()
		if (last != null && middle < last.end) bars[bars.lastIndex] = last.copy(amount = last.amount + amount)
		else {
			val start = Instant.ofEpochSecond(middle).atZone(zone).startOf(bucket)
			bars += Bar(start.toEpochSecond(), start.plus(1, bucket).toEpochSecond(), amount)
		}
	}
	return bars
}

private fun ZonedDateTime.startOf(unit: ChronoUnit): ZonedDateTime =
	if (unit == ChronoUnit.MONTHS) withDayOfMonth(1).truncatedTo(ChronoUnit.DAYS) else truncatedTo(unit)

/** Points on the time axis that are worth a label: hours, days, months or years, depending on the period. */
fun timeTicks(period: Period, start: Long, end: Long, zone: ZoneId): List<ZonedDateTime> {
	val first = Instant.ofEpochSecond(start).atZone(zone)
	val days = generateSequence(first.truncatedTo(ChronoUnit.DAYS)) { it.plusDays(1) }
	val months = generateSequence(first.startOf(ChronoUnit.MONTHS)) { it.plusMonths(1) }
	val all = when (period) {
		// Not every six hours from the start: on days when the clock changes, noon has to stay noon.
		Period.Day -> days.flatMap { day -> sequenceOf(0, 6, 12, 18).map { day.withHour(it) } }
		Period.Week -> days
		Period.Month -> days.filter { it.dayOfMonth in setOf(1, 8, 15, 22) }
		Period.Year -> months.filter { it.monthValue % 2 == 1 }
		Period.FiveYears -> months.filter { it.monthValue == 1 }
	}
	return all.takeWhile { it.toEpochSecond() <= end }.filter { it.toEpochSecond() >= start }.toList()
}

/** What a recorded parameter is called, or null for parameters the app has no words for. */
@StringRes
fun parameterLabel(parameter: String): Int? = when (parameter) {
	"ACTUAL_TEMPERATURE", "TEMPERATURE" -> R.string.temperature
	"SET_TEMPERATURE", "SET_POINT_TEMPERATURE" -> R.string.target_temperature
	"HUMIDITY", "ACTUAL_HUMIDITY" -> R.string.humidity_label
	"RAINING" -> R.string.raining
	"RAIN_COUNTER" -> R.string.rain_amount
	"WIND_SPEED" -> R.string.wind_speed
	"WIND_DIR", "WIND_DIRECTION" -> R.string.wind_direction
	"SUNSHINEDURATION" -> R.string.sunshine
	"ILLUMINATION", "BRIGHTNESS", "LUX", "CURRENT_ILLUMINATION" -> R.string.brightness
	"AVERAGE_ILLUMINATION" -> R.string.average_brightness
	"HIGHEST_ILLUMINATION" -> R.string.highest_brightness
	"LOWEST_ILLUMINATION" -> R.string.lowest_brightness
	"AIR_PRESSURE" -> R.string.air_pressure
	"POWER", "IEC_POWER", "GAS_POWER" -> R.string.power
	"ENERGY_COUNTER", "IEC_ENERGY_COUNTER" -> R.string.energy
	"ENERGY_COUNTER_FEED_IN" -> R.string.energy_feed_in
	"VOLTAGE" -> R.string.voltage
	"CURRENT" -> R.string.current
	"FREQUENCY" -> R.string.frequency
	"GAS_FLOW" -> R.string.gas_flow
	"GAS_VOLUME", "GAS_ENERGY_COUNTER" -> R.string.gas_volume
	"VALVE_STATE", "LEVEL" -> R.string.opening
	else -> null
}
