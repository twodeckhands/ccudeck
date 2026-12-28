package app.ccudeck.data

import kotlin.math.abs

/**
 * What to read after a command, and for how long. Only the one channel is asked, and no longer than until it has
 * done what it was told, so the CCU is spared a refresh of the whole list.
 */
class ReadBack(channel: Channel, private val command: Command) {
	private val process = channel.datapoint("PROCESS")
	private val isMovingCover = !command.showImmediately && command.datapointId == channel.datapoint("LEVEL")?.id
	private var hasMoved = false

	val datapointIds: List<Int> = (channel.listDatapoints + listOfNotNull(process)).map { it.id }

	/** Milliseconds to wait before each request. */
	val pauses: List<Long> = if (isMovingCover) List(30) { 3000 } else listOf(1500, 2500, 5000)

	fun isDone(values: Map<Int, DpValue>): Boolean {
		// HmIP devices tell whether they are still moving; classic ones only report where they are.
		if (process != null && values[process.id]?.raw == NOT_STABLE) {
			hasMoved = true
			return false
		}
		return hasMoved || isReached(values[command.datapointId]?.raw)
	}

	private fun isReached(raw: String?): Boolean = when (val target = command.value) {
		is RegaValue.Flag -> raw == target.literal
		is RegaValue.Whole -> raw == target.literal
		is RegaValue.Decimal -> raw?.toDoubleOrNull()?.let { abs(it - target.value) < 0.006 } == true
	}

	private companion object {
		const val NOT_STABLE = "1"
	}
}