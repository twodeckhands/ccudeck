package io.github.twodeckhands.ccudeck.data

/** ReGa value types as reported by ValueType(). */
object ValueType {
	const val BOOL = 2
	const val DOUBLE = 4
	const val INTEGER = 16
	const val STRING = 20
}

data class Datapoint(
	val id: Int,
	/** HSS parameter such as LEVEL, or the full name for a system variable. */
	val name: String,
	val isSystemVariable: Boolean,
	val valueType: Int,
	val operations: Int,
	val unit: String,
	val enumValues: List<String>,
) {
	val isReadable get() = operations and 1 != 0
	val isWritable get() = operations and 2 != 0
}

data class Channel(
	val id: Int,
	val name: String,
	val address: String,
	val type: String,
	val deviceType: String,
	val deviceName: String,
	val datapoints: List<Datapoint>,
	/** Tells whether the CCU has lost contact with the device. */
	val unreachId: Int? = null,
) {
	private val byName = datapoints.associateBy { it.name }

	fun datapoint(name: String): Datapoint? = byName[name]

	/** Reports CLOSED when horizontal and OPEN when vertical, which is the wrong way round for some doors. */
	val isTiltSensor get() = type == "ACCELERATION_TRANSCEIVER" && datapoint("STATE") != null

	/** What the channel list needs; leaves out technical datapoints to keep requests small. */
	val listDatapoints: List<Datapoint> =
		datapoints.filter { it.isReadable && (it.isSystemVariable || !TECHNICAL.containsMatchIn(it.name)) }

	val listIds: List<Int> get() = listDatapoints.map { it.id } + listOfNotNull(unreachId)

	private companion object {
		val TECHNICAL = Regex("^PARTY_|^WEEK_PROGRAM|^SECTION|^PROCESS$|^QUICK_VETO|^DURATION_|^COMBINED|_OVERFLOW$|^INHIBIT$|^SWITCH_POINT")
	}
}

data class Category(val id: Int, val name: String, val channelIds: List<Int>)

data class Inventory(val categories: List<Category>, val channels: Map<Int, Channel>) {
	fun channelWith(datapointId: Int): Channel? = channels.values.firstOrNull { c -> c.datapoints.any { it.id == datapointId } }

	fun channelsOf(categoryId: Int): List<Channel> =
		categories.firstOrNull { it.id == categoryId }?.channelIds.orEmpty().mapNotNull { channels[it] }
}

/** Hides the channel number the CCU appends to names (":1") unless two names would then look the same. */
fun displayNames(channels: List<Channel>): Map<Int, String> {
	val short = channels.associate { it.id to it.name.replace(CHANNEL_NUMBER, "") }
	val counts = short.values.groupingBy { it }.eachCount()
	return channels.associate { it.id to short.getValue(it.id).let { name -> if (counts[name] == 1) name else it.name } }
}

internal val CHANNEL_NUMBER = Regex("""(?<=.):\d+$""")

data class DpValue(val raw: String, val timestamp: String) {
	/** The CCU reports 1970 for datapoints that never received a value. */
	val wasReceived get() = !timestamp.startsWith("1970")
}
