package io.github.twodeckhands.ccudeck.data

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor

/**
 * Invented weather and what follows from it. Everything depends on nothing but the time (in seconds since 1970), so
 * the recorded years of the demo fit its current values.
 */
class DemoWeather(private val utcOffset: Int) {
	fun outdoorTemperature(time: Long): Double =
		10.5 - 9 * winter(time) + (3.5 - 1.5 * winter(time)) * wave(hour(time) - 15) + 9 * (noise(time, 5 * DAY, 2) - 0.5) + noise(time, 3 * HOUR, 3)

	fun outdoorHumidity(time: Long): Double = (78 - 11 * wave(hour(time) - 15) + 24 * (clouds(time) - 0.5)).coerceIn(35.0, 99.0)

	/** In mm per hour. */
	fun rain(time: Long): Double = 5 * (clouds(time) - 0.75).coerceAtLeast(0.0)

	fun wind(time: Long): Double = 22 * noise(time, 7 * HOUR, 4) * (0.6 + 0.4 * noise(time, HOUR / 6, 5))

	fun illumination(time: Long): Double = 70_000 * sunlight(time)

	/** What the solar panels deliver, in W. */
	fun solarPower(time: Long): Double = 5200 * sunlight(time)

	/** Temperature in a heated room, which gets warmer on hot days. */
	fun roomTemperature(time: Long, seed: Int = 0): Double =
		20.2 + 0.9 * wave(hour(time) - 17) + 0.8 * (noise(time, 4 * HOUR, 10 + seed) - 0.5) + 0.35 * (outdoorTemperature(time) - 19).coerceAtLeast(0.0)

	fun roomHumidity(time: Long): Double = 48 - 7 * winter(time) + 10 * (noise(time, 8 * HOUR, 6) - 0.5)

	/** What the heating programme wants. */
	fun targetTemperature(time: Long): Double = if (hour(time) in 6.0..<22.0) 21.0 else 18.0

	/** From 0 to 1, changing smoothly between random values that are [period] seconds apart. */
	fun noise(time: Long, period: Long, seed: Int): Double {
		val position = time.toDouble() / period
		val index = floor(position)
		val blend = (1 - cos(PI * (position - index))) / 2
		return random(index.toLong(), seed) * (1 - blend) + random(index.toLong() + 1, seed) * blend
	}

	/** From 0 at night to 1 at noon under a clear sky in summer. */
	private fun sunlight(time: Long) = ((-0.75 * wave(hour(time)) - 0.45 * winter(time)) / 1.2).coerceAtLeast(0.0) * (1 - 0.8 * clouds(time))

	private fun clouds(time: Long) = noise(time, 9 * HOUR, 1)

	private fun hour(time: Long) = Math.floorMod(time + utcOffset, DAY) / 3600.0

	/** 1 in the middle of January, -1 in the middle of July. */
	private fun winter(time: Long) = cos(2 * PI * (time - MID_JANUARY) / YEAR)

	/** One wave per day with its peak where [hours] is 0. */
	private fun wave(hours: Double) = cos(2 * PI * hours / 24)

	/** Always the same number for the same arguments. */
	private fun random(index: Long, seed: Int): Double {
		var bits = (index * 1021 + seed) * -0x61c8864680b583ebL
		bits = (bits xor (bits ushr 30)) * -0x40a7b892e31b1a47L
		bits = (bits xor (bits ushr 27)) * -0x6b2fb644ecceee15L
		return ((bits xor (bits ushr 31)) ushr 11) / (1L shl 53).toDouble()
	}

	companion object {
		const val HOUR = 3600L
		const val DAY = 24 * HOUR
		private const val YEAR = 31_557_600.0

		/** 15 January 2026. */
		private const val MID_JANUARY = 1_768_435_200L
		private const val STEP = 150L

		/** Steps per row and number of rows: 3 days, 1 month, 1 year and 5 years, as on a CCU. */
		private val ARCHIVES = listOf(1 to 1728, 12 to 1488, 144 to 1464, 576 to 1830)

		/** Records the [columns] as a CCU would have done until [now]. */
		fun record(columns: List<Pair<Recording.Column, (Long) -> Double>>, now: Long): Recording {
			val archives = ARCHIVES.flatMap { (steps, rows) ->
				val span = STEP * steps
				val end = now - now % span
				val samples = (span / 600).coerceIn(1, 48).toInt()
				val (mean, low, high) = List(3) { columns.map { DoubleArray(rows) } }
				columns.forEachIndexed { column, (_, value) ->
					for (row in 0 until rows) {
						val values = DoubleArray(samples) { value(end - (rows - row) * span + (it + 1) * span / samples) }
						mean[column][row] = values.average()
						low[column][row] = values.min()
						high[column][row] = values.max()
					}
				}
				listOf("AVERAGE" to mean, "MIN" to low, "MAX" to high).map { (function, values) -> Recording.Archive(function, span, end, values) }
			}
			return Recording(columns.map { it.first }, archives, now)
		}
	}
}
