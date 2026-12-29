package io.github.twodeckhands.ccudeck.ui

import androidx.annotation.StringRes
import io.github.twodeckhands.ccudeck.R
import io.github.twodeckhands.ccudeck.data.Diagram
import io.github.twodeckhands.ccudeck.data.DiagramSource
import io.github.twodeckhands.ccudeck.data.Recording
import java.io.Serializable
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

private const val HOUR = 3600L
private const val DAY = 24 * HOUR

/** Stretches of time to choose from, for counters in whole hours, days or months. */
enum class Period(@param:StringRes val label: Int, val seconds: Long, val buckets: Long, val bucket: ChronoUnit) {
	Day(R.string.period_day, DAY, 24, ChronoUnit.HOURS),
	Week(R.string.period_week, 7 * DAY, 7, ChronoUnit.DAYS),
	Month(R.string.period_month, 31 * DAY, 31, ChronoUnit.DAYS),
	Year(R.string.period_year, 366 * DAY, 12, ChronoUnit.MONTHS),
	FiveYears(R.string.period_five_years, 1830 * DAY, 60, ChronoUnit.MONTHS),
}

/**
 * The part of an axis that is shown: time in seconds since 1970, or values. Time has fractions as well, because a slow
 * finger moves it by less than a second.
 */
data class Section(val start: Double, val end: Double) : Serializable {
	val width get() = end - start

	/**
	 * Follows the fingers: what was at [focus], measured in widths from the start, comes to lie [shift] widths further
	 * on, and the distance between two points grows by the factor [zoom]. Stays within the [limits], but does not jump
	 * back from outside. [narrowest] tells how far one can zoom in at a start.
	 */
	fun moved(focus: Float, shift: Float, zoom: Float, limits: Section, narrowest: (Double) -> Double): Section {
		val anchor = start + width * focus
		fun startFor(width: Double) = anchor - (focus + shift) * width
		val first = minOf(start, limits.start)
		val last = maxOf(end, limits.end)
		var newWidth = width / zoom
		if (newWidth < width) newWidth = maxOf(newWidth, minOf(narrowest(startFor(newWidth)), width))
		newWidth = minOf(newWidth, last - first)
		val newStart = maxOf(first, minOf(startFor(newWidth), last - newWidth))
		return Section(newStart, newStart + newWidth)
	}

	/** Moves through what was recorded. */
	fun moved(focus: Float, shift: Float, zoom: Float, recording: Recording): Section =
		moved(focus, shift, zoom, Section(recording.oldest.toDouble(), recording.lastUpdate.toDouble())) {
			// Closer up there would be only a handful of values.
			maxOf(HOUR, 12 * recording.spanFrom(it.toLong())).toDouble()
		}
}

/** Seconds per point of a line. From about 50 days on, day and night would only be a solid block; their range is shown instead. */
private val RESOLUTIONS = listOf(150L, 300L, 600L, HOUR / 2, 2 * HOUR, DAY, 7 * DAY)

/** More would only be a blur on a phone. */
private const val MAX_POINTS = 600

private fun resolution(width: Long) = RESOLUTIONS.firstOrNull { width <= it * MAX_POINTS } ?: RESOLUTIONS.last()

/** The time that a column stands for. */
private fun bucket(width: Long) = when {
	width <= 2 * DAY -> ChronoUnit.HOURS
	width <= 62 * DAY -> ChronoUnit.DAYS
	else -> ChronoUnit.MONTHS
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
	/** The rows within the axis; there are some more on both sides, so that the lines reach its ends. */
	private val visible: IntRange,
	val bars: List<Bar>?,
	/** What a counter gained within the axis, which may cut off parts of the outer [bars]. */
	val total: Double?,
	/** Null if too much is missing for an honest answer. */
	val average: Double?,
	/** The newest value of all, whatever period is shown. */
	val latest: Double?,
) {
	val isTarget get() = source.isTarget
	val minimum get() = low.known(visible).minOrNull()
	val maximum get() = high.known(visible).maxOrNull()
	val isEmpty get() = bars?.isEmpty() ?: mean.known(visible).isEmpty()

	/** What the axis has to cover, including the ends of lines that leave it; with the [range] or only the line. */
	fun extent(range: Boolean): List<Double> {
		val rows = visible.first - 1..visible.last + 1
		return listOfNotNull((if (range) low else mean).known(rows).minOrNull(), (if (range) high else mean).known(rows).maxOrNull())
	}
}

private fun DoubleArray.known(rows: IntRange): DoubleArray {
	val result = DoubleArray(size)
	var count = 0
	for (row in rows.first.coerceAtLeast(0)..rows.last.coerceAtMost(lastIndex)) if (!this[row].isNaN()) result[count++] = this[row]
	return result.copyOf(count)
}

val DiagramSource.isTarget get() = parameter == "SET_TEMPERATURE" || parameter == "SET_POINT_TEMPERATURE"

/** Values of one unit share a panel; values of different units never share an axis. */
class Panel(val unit: String, val plots: List<Plot>) {
	val isBars = plots.any { it.bars != null }

	/** The range between lowest and highest value is only worth showing where it does not hide other lines. */
	fun banded(highlighted: Int?): Plot? =
		plots.firstOrNull { it.index == highlighted } ?: plots.filterNot { it.isTarget }.singleOrNull()

	private val scales = HashMap<Int?, Scale>()

	/** Covers all lines, and the range of the one that shows it. */
	fun scale(highlighted: Int?): Scale = scales.getOrPut(highlighted) { newScale(highlighted) }

	private fun newScale(highlighted: Int?): Scale {
		if (isBars) return Scale.of(0.0, plots.maxOf { p -> p.bars.orEmpty().maxOfOrNull { it.amount } ?: 0.0 })
		val banded = banded(highlighted)
		val extent = plots.flatMap { it.extent(range = it === banded) }
		val lowest = extent.minOrNull() ?: 0.0
		val highest = extent.maxOrNull() ?: 0.0
		return if (unit in ZERO_BASED && lowest >= 0) Scale.of(0.0, highest) else Scale.of(lowest, highest)
	}

	/** The [section] of the values after the fingers moved it, see [Section.moved]. Null stands for all of them. */
	fun moved(section: Section?, highlighted: Int?, focus: Float, shift: Float, zoom: Float): Section? {
		val all = scale(highlighted).let { Section(it.min, it.max) }
		val moved = (section ?: all).moved(focus, shift, zoom, all) { all.width / MAX_ZOOM }
		// The length of a column says nothing if it does not start at zero.
		return (if (isBars) Section(0.0, moved.width) else moved).takeIf { it.width < all.width * 0.999 }
	}

	private companion object {
		const val MAX_ZOOM = 50

		/** Zero means nothing here, unlike for temperatures, so the distance to it has to be visible. */
		val ZERO_BASED = setOf("W", "lx", "km/h", "m/s", "mm", "mA", "")
	}
}

/** An axis with labels at round numbers. */
class Scale(val min: Double, val max: Double, val ticks: List<Double>, val digits: Int) {
	companion object {
		/** The next round number. */
		private fun step(raw: Double): Double {
			val power = 10.0.pow(floor(log10(raw)))
			return listOf(1.0, 2.0, 5.0, 10.0).first { it * power >= raw * 0.999 } * power
		}

		private fun digits(step: Double) = if (step >= 1) 0 else ceil(-log10(step) - 1e-6).toInt()

		/** Exactly the [section], whose ends are rarely round. */
		fun within(section: Section): Scale {
			val step = step(section.width / 5)
			val ticks = (ceil(section.start / step - 1e-6).toLong()..floor(section.end / step + 1e-6).toLong()).map { it * step }
			return Scale(section.start, section.end, ticks, digits(step))
		}

		/** Starts and ends at round numbers. */
		fun of(lowest: Double, highest: Double): Scale {
			val spread = (highest - lowest).takeIf { it > 1e-9 } ?: maxOf(1.0, abs(highest) * 0.1)
			val step = step(spread / 4)
			val first = floor(lowest / step + 1e-6).toLong()
			val last = maxOf(ceil(highest / step - 1e-6).toLong(), first + 1)
			return Scale(first * step, last * step, (first..last).map { it * step }, digits(step))
		}
	}
}

/**
 * The axis goes from [start] to [end]. Row i of the values stands for [span] seconds from [firstRow] + i * [span] on;
 * the [visible] rows are those within the axis. Columns stand for one [bucket] each.
 */
class ChartData(
	val start: Long, val end: Long, private val firstRow: Long, val span: Long, private val visible: IntRange,
	val bucket: ChronoUnit, val panels: List<Panel>, val hasEarlier: Boolean, val hasLater: Boolean, zone: ZoneId,
) {
	val width get() = end - start
	val ticks by lazy { timeTicks(start, end, zone) }
	val isEmpty = panels.all { panel -> panel.plots.all { it.isEmpty } }

	/** The middle of the time a row stands for. */
	fun middle(row: Int) = firstRow + row * span + span / 2

	/** Null if there are no rows at all. */
	fun rowAt(time: Long): Int? = if (visible.isEmpty()) null else ((time - firstRow) / span).toInt().coerceIn(visible)
}

/** The position of each source in the recording, which cuts names after 20 characters; -1 if it is missing. */
private fun columns(diagram: Diagram, recording: Recording) =
	diagram.sources.map { source -> recording.columns.indexOfFirst { it.name == source.column.take(20) } }

/** One whole period; [back] counts periods into the past. */
fun timeWindow(diagram: Diagram, recording: Recording, period: Period, back: Int, zone: ZoneId): Section {
	fun window(start: Long, end: Long) = Section(start.toDouble(), end.toDouble())
	if (columns(diagram, recording).none { it >= 0 && recording.columns[it].isCounter }) {
		return window(recording.lastUpdate - (back + 1) * period.seconds, recording.lastUpdate - back * period.seconds)
	}
	// Whole hours, days or months, so that every column is complete except for the current one.
	val next = (recording.lastUpdate - 1).endOf(period.bucket, zone)
	fun ago(periods: Int) = next.minus(periods * period.buckets, period.bucket).toEpochSecond()
	return window(ago(back + 1), ago(back))
}

fun chartData(diagram: Diagram, recording: Recording, window: Section, zone: ZoneId): ChartData {
	val start = window.start.toLong()
	val end = window.end.toLong()
	val columns = columns(diagram, recording)
	val rowSpan = recording.spanFrom(start)
	val perPoint = (resolution(end - start) / rowSpan).toInt().coerceAtLeast(1)
	val span = rowSpan * perPoint
	val maxGap = maxOf(MAX_GAP, 4 * rowSpan)
	// Wide enough to find the other end of gaps that begin or end outside.
	val slice = recording.slice(start, end, margin = maxGap + span)
	// The newest rows are left out if they do not fill a point.
	val skipped = (slice.end % span / slice.span).toInt().coerceAtMost(slice.size)
	val size = (slice.size - skipped) / perPoint
	val firstRow = slice.end - (skipped + size * perPoint) * slice.span
	val visible = rowsBetween(start, end, firstRow, span, size)
	val visibleRows = rowsBetween(start, end, slice.start, slice.span, slice.size)
	val bucket = bucket(end - start).let {
		// Older values are too far apart for hours.
		if (it == ChronoUnit.HOURS && recording.spanFrom(start - HOUR) > HOUR) ChronoUnit.DAYS else it
	}

	val slots = diagram.sources.map { it.address }.distinct()
	val plots = diagram.sources.mapIndexedNotNull { index, source ->
		val column = columns[index]
		if (column < 0) return@mapIndexedNotNull null
		val factor = if (source.isFlag || source.unit == "100%") 100.0 else 1.0
		fun points(values: List<DoubleArray>, kind: Reduction): DoubleArray {
			val known = values[column].bridged((maxGap / slice.span).toInt(), hold = source.isTarget || source.isFlag)
			return DoubleArray(size) { point -> known.reduced(known.size - skipped - (size - point) * perPoint, perPoint, kind) * factor }
		}
		val mean = points(slice.mean, Reduction.Mean)
		val counted = if (recording.columns[column].isCounter) bars(recording, column, start, end, bucket, zone) else null
		Plot(
			index, source, slots.indexOf(source.address), mean, low = points(slice.low, Reduction.Low), high = points(slice.high, Reduction.High),
			visible, bars = counted?.first, total = counted?.second,
			average = mean.known(visible).takeIf { it.isNotEmpty() && (slice.span <= MAX_GAP || slice.mean[column].isMostlyKnown(visibleRows)) }?.average(),
			latest = recording.latest(column)?.times(factor),
		)
	}
	val panels = plots.groupBy { Triple(displayUnit(it.source), it.source.isFlag, it.bars != null) }.map { (key, group) -> Panel(key.first, group) }
	return ChartData(start, end, firstRow, span, visible, bucket, panels, hasEarlier = start > recording.oldest, hasLater = end < recording.lastUpdate, zone)
}

/** A whole period, see [timeWindow]. */
fun chartData(diagram: Diagram, recording: Recording, period: Period, back: Int, zone: ZoneId): ChartData =
	chartData(diagram, recording, timeWindow(diagram, recording, period, back, zone), zone)

/** Those of [size] rows whose middle lies between [start] and [end]. If there are none, the range is empty but still in the right place. */
private fun rowsBetween(start: Long, end: Long, firstRow: Long, span: Long, size: Int): IntRange {
	// Number of rows whose middle comes before a point in time.
	fun rowsBefore(time: Long) = Math.floorDiv(time - firstRow - span / 2 + span - 1, span).coerceIn(0, size.toLong()).toInt()
	return rowsBefore(start)..<rowsBefore(end)
}

private enum class Reduction { Mean, Low, High }

/** One value for [count] rows, NaN if none of them is known. Runs for every point and frame while fingers move a diagram. */
private fun DoubleArray.reduced(from: Int, count: Int, kind: Reduction): Double {
	var result = Double.NaN
	var known = 0
	for (row in from..<from + count) {
		val value = this[row]
		if (value.isNaN()) continue
		result = when {
			known++ == 0 -> value
			kind == Reduction.Mean -> result + value
			kind == Reduction.Low -> minOf(result, value)
			else -> maxOf(result, value)
		}
	}
	return if (kind == Reduction.Mean) result / known else result
}

/** Seconds a device may be silent without leaving a gap. Many only report every hour while nothing changes. */
private const val MAX_GAP = 3 * HOUR

/**
 * The CCU stores nothing for a quarter of a day if the device was silent for most of it. For solar panels that is
 * every night, so that the rest would give a far too high average. The time before the first value does not count.
 */
private fun DoubleArray.isMostlyKnown(rows: IntRange): Boolean {
	val recorded = maxOf(rows.first, indexOfFirst { !it.isNaN() })..rows.last
	return known(recorded).size >= 0.9 * recorded.count()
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

/**
 * Turns growth per second into amounts per hour, day or month of the local time. These are complete even if they are
 * partly outside; the total only contains what lies between [start] and [end]. It is null if nothing is known.
 */
private fun bars(recording: Recording, column: Int, start: Long, end: Long, bucket: ChronoUnit, zone: ZoneId): Pair<List<Bar>, Double?> {
	val from = Instant.ofEpochSecond(start).atZone(zone).startOf(bucket).toEpochSecond()
	val to = (end - 1).endOf(bucket, zone).toEpochSecond()
	// Rows of several hours do not end at local midnight. They count where their middle is.
	val slice = recording.slice(from, to, margin = recording.spanFrom(from))
	val rates = slice.mean[column]
	val bars = mutableListOf<Bar>()
	var total: Double? = null
	for (row in rates.indices) {
		val middle = slice.time(row) - slice.span / 2
		if (rates[row].isNaN() || middle !in from..<to) continue
		val amount = rates[row] * slice.span
		if (middle in start..<end) total = (total ?: 0.0) + amount
		val last = bars.lastOrNull()
		if (last != null && middle < last.end) bars[bars.lastIndex] = last.copy(amount = last.amount + amount)
		else {
			val first = Instant.ofEpochSecond(middle).atZone(zone).startOf(bucket)
			bars += Bar(first.toEpochSecond(), first.plus(1, bucket).toEpochSecond(), amount)
		}
	}
	return bars to total
}

private fun Long.endOf(unit: ChronoUnit, zone: ZoneId): ZonedDateTime = Instant.ofEpochSecond(this).atZone(zone).startOf(unit).plus(1, unit)

private fun ZonedDateTime.startOf(unit: ChronoUnit): ZonedDateTime =
	if (unit == ChronoUnit.MONTHS) withDayOfMonth(1).truncatedTo(ChronoUnit.DAYS) else truncatedTo(unit)

/** Minutes between the labels if the time of day is shown. */
private val MINUTE_STEPS = listOf(10, 15, 30, 60, 120, 180, 360, 720)

private fun minuteStep(width: Long) = MINUTE_STEPS.firstOrNull { width <= it * 60L * 6 }

/** Points on the time axis that are worth a label: minutes, hours, days, months or years, about six of them. */
fun timeTicks(start: Long, end: Long, zone: ZoneId): List<ZonedDateTime> {
	val width = end - start
	val minutes = minuteStep(width)
	val first = Instant.ofEpochSecond(start).atZone(zone)
	val days = generateSequence(first.truncatedTo(ChronoUnit.DAYS)) { it.plusDays(1) }
	val months = generateSequence(first.startOf(ChronoUnit.MONTHS)) { it.plusMonths(1) }
	val all = when {
		// Not simply every six hours from the start: on days when the clock changes, noon has to stay noon.
		minutes != null -> days.flatMap { day -> (0..<24 * 60 step minutes).asSequence().map { day.withHour(it / 60).withMinute(it % 60) } }.distinct()
		width <= 8 * DAY -> days
		width <= 16 * DAY -> days.filter { it.toLocalDate().toEpochDay() % 3 == 0L }
		width <= 45 * DAY -> days.filter { it.dayOfMonth in setOf(1, 8, 15, 22) }
		width <= 90 * DAY -> days.filter { it.dayOfMonth in setOf(1, 15) }
		width <= 200 * DAY -> months
		width <= 400 * DAY -> months.filter { it.monthValue % 2 == 1 }
		width <= 1000 * DAY -> months.filter { it.monthValue % 3 == 1 }
		else -> months.filter { it.monthValue == 1 }
	}
	return all.takeWhile { it.toEpochSecond() <= end }.filter { it.toEpochSecond() >= start }.toList()
}

private val patterns = ConcurrentHashMap<Pair<String, Locale>, DateTimeFormatter>()

private fun localPattern(skeleton: String, locale: Locale): DateTimeFormatter = patterns.getOrPut(skeleton to locale) {
	DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton), locale)
}

/** What to write below one of the [timeTicks] on an axis of [width] seconds. */
fun tickLabel(time: ZonedDateTime, width: Long, locale: Locale): String = when {
	minuteStep(width) != null && (width <= DAY || time.hour > 0 || time.minute > 0) -> "%02d:%02d".format(time.hour, time.minute)
	width <= 8 * DAY -> time.dayOfWeek.getDisplayName(TextStyle.SHORT_STANDALONE, locale)
	width <= 90 * DAY -> time.format(localPattern("dMMM", locale))
	width <= 400 * DAY || width <= 1000 * DAY && time.monthValue > 1 -> time.month.getDisplayName(TextStyle.SHORT_STANDALONE, locale)
	else -> "${time.year}"
}

/** From when to when, with the time of day only where it matters. */
fun rangeText(data: ChartData, locale: Locale): String {
	val zone = ZoneId.systemDefault()
	val showsTime = data.width < 7 * DAY
	val isThisYear = Instant.ofEpochSecond(data.start).atZone(zone).year == ZonedDateTime.now(zone).year
	val format = localPattern(if (!showsTime) "ddMMyyyy" else if (isThisYear) "ddMMHHmm" else "ddMMyyyyHHmm", locale)
	// The end of a day is midnight, which already belongs to the next one.
	val end = if (showsTime) data.end else data.end - 1
	return listOf(data.start, end).joinToString(" – ") { Instant.ofEpochSecond(it).atZone(zone).format(format) }
}

/** The time a value under the cursor belongs to, no more precise than it was recorded. */
fun cursorText(time: Long, data: ChartData, panels: List<Panel>, locale: Locale): String {
	val zone = ZoneId.systemDefault()
	if (panels.all { it.isBars }) {
		val start = Instant.ofEpochSecond(time).atZone(zone)
		return when (data.bucket) {
			ChronoUnit.HOURS -> start.format(localPattern("ddMM", locale)) + ", %02d:00 – %02d:00".format(start.hour, (start.hour + 1) % 24)
			ChronoUnit.DAYS -> start.format(localPattern("EEEddMMyyyy", locale))
			else -> start.format(localPattern("LLLLyyyy", locale))
		}
	}
	val middle = data.middle(data.rowAt(time) ?: return "")
	fun format(time: Long, skeleton: String) = Instant.ofEpochSecond(time).atZone(zone).format(localPattern(skeleton, locale))
	return when {
		data.span < DAY -> format(middle, "EEEddMMyyyyHHmm")
		data.span == DAY -> format(middle, "EEEddMMyyyy")
		else -> format(middle - data.span / 2, "ddMMyyyy") + " – " + format(middle + data.span / 2, "ddMMyyyy")
	}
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
