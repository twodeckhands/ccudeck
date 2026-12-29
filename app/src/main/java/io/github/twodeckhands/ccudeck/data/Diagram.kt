package io.github.twodeckhands.ccudeck.data

import java.nio.ByteBuffer
import java.util.Base64
import java.util.zip.GZIPInputStream

/** A diagram as it was set up on the CCU, which records its values. */
data class Diagram(val id: Int, val name: String, val description: String, val sources: List<DiagramSource>)

data class DiagramSource(
	/** Name of the column in the recording. */
	val column: String,
	/** Channel address such as ABC0000001:1. */
	val address: String,
	val parameter: String,
	/** Name of the channel, or its address if the CCU no longer knows it. */
	val channelName: String,
	val unit: String,
	/** Yes or no, for example rain; its average is the share of the time. */
	val isFlag: Boolean = false,
) {
	val shortName get() = channelName.replace(CHANNEL_NUMBER, "")
}

object DiagramScripts {
	/** The settings of all diagrams. Clears its variables because ReGa appends their content to the answer. */
	val definitions = """
		string out; string err;
		system.Exec("cd /etc/config/measurement && grep -H -E '^(Name|Description|DataSources)=' *.dic", &out, &err);
		WriteLine(out); out = ""; err = "";
		WriteLine("END");
	""".trimIndent()

	/** Names and units for data points given as address and parameter, whichever interface they belong to. */
	fun names(sources: Collection<Pair<String, String>>): String = """
		string T = "\t"; string i; string f; object o; object oC;
		foreach(i, "${sources.joinToString("\\t") { (address, parameter) -> "$address.$parameter" }}") {
		  foreach(f, "HmIP-RF\tBidCos-RF\tVirtualDevices\tBidCos-Wired\tCUxD") {
		    o = dom.GetObject(f # "." # i);
		    if (o) {
		      oC = dom.GetObject(o.Channel());
		      if (oC) { WriteLine("N" # T # i # T # o.ValueType() # T # o.ValueUnit() # T # oC.Name()); }
		    }
		  }
		}
		WriteLine("END");
	""".trimIndent()

	/** The file with the recorded values, about 150 KB per data source before compression. */
	fun recording(id: Int): String = """
		string out; string err;
		system.Exec("gzip -c $(ls /media/usb*/measurement/$id.rrd | head -n 1) </dev/null | base64", &out, &err);
		WriteLine(out); out = ""; err = "";
		WriteLine("END");
	""".trimIndent()
}

object DiagramParser {
	private val SETTING = Regex("""^(\d+)\.dic:(\w+)=(.*)$""")
	private val SAFE = Regex("""[\w:-]+""")
	private val UNICODE = Regex("""\\u([0-9a-fA-F]{4})""")

	/** Takes the lines of both [DiagramScripts.definitions] and, if already known, [DiagramScripts.names]. */
	fun diagrams(lines: List<String>): List<Diagram> {
		val settings = LinkedHashMap<Int, MutableMap<String, String>>()
		val names = HashMap<String, List<String>>()
		for (line in lines) {
			if (line.startsWith("N\t")) line.split('\t').let { if (it.size == 5) names[it[1]] = it }
			else SETTING.find(line)?.destructured?.let { (id, key, value) -> settings.getOrPut(id.toInt()) { mutableMapOf() }[key] = unescape(value) }
		}
		return settings.map { (id, values) ->
			Diagram(
				id, values["Name"]?.ifBlank { null } ?: "$id", values["Description"].orEmpty(),
				values["DataSources"].orEmpty().split(';').mapNotNull { source ->
					// Column, device, parameter, kind, colour; the column is the channel address and a number for the kind.
					val f = source.split(',')
					val address = f[0].substringBeforeLast('_')
					if (f.size < 3 || !SAFE.matches(address) || !SAFE.matches(f[2])) return@mapNotNull null
					val name = names["$address.${f[2]}"]
					DiagramSource(
						f[0], address, f[2], channelName = name?.get(4) ?: address, unit = name?.get(3).orEmpty(),
						isFlag = name?.get(2)?.toIntOrNull() == ValueType.BOOL,
					)
				},
			)
		}
	}

	/** Undoes the escapes of Java's properties format. */
	private fun unescape(text: String) =
		text.replace(UNICODE) { it.groupValues[1].toInt(16).toChar().toString() }.replace(Regex("""\\(.)"""), "$1")

	/** Null if there is no such file. */
	fun recording(lines: List<String>): Recording? = runCatching {
		GZIPInputStream(Base64.getMimeDecoder().decode(lines.joinToString("")).inputStream()).use { it.readBytes() }
	}.getOrNull()?.let { Recording.read(ByteBuffer.wrap(it)) }
}

/**
 * The content of a round robin database, format "RRD4J, version 0.2": archives of different resolution, each with a
 * fixed number of rows of which the oldest is overwritten next.
 */
class Recording(val columns: List<Column>, archives: List<Archive>, val lastUpdate: Long) {
	private val archives = archives.sortedBy { it.span }
	private val averages = this.archives.filter { it.function == "AVERAGE" }

	/** When the first value was recorded that is still there. */
	val oldest: Long by lazy {
		averages.minOf { a -> a.end - a.span * (a.size - (0 until a.size).first { row -> row == a.size - 1 || a.values.any { !it[row].isNaN() } }) }
	}

	/** Counters are recorded as their growth per second. */
	data class Column(val name: String, val isCounter: Boolean)

	/** [values] by column, then oldest to newest; [end] is the time of the newest in seconds since 1970. */
	class Archive(val function: String, val span: Long, val end: Long, val values: List<DoubleArray>) {
		val size get() = values[0].size
		val start get() = end - span * size
	}

	/** One stretch of time; row i covers the [span] seconds before [time]. Missing values are NaN. */
	class Slice(val end: Long, val span: Long, val mean: List<DoubleArray>, val low: List<DoubleArray>, val high: List<DoubleArray>) {
		val size get() = mean[0].size
		val start get() = end - size * span
		fun time(row: Int) = start + (row + 1) * span
	}

	/** The finest archive that reaches back to [start]. */
	private fun archiveFrom(start: Long) = averages.firstOrNull { it.start <= start + it.span } ?: averages.last()

	/** How many seconds the values from [start] on are apart. */
	fun spanFrom(start: Long): Long = archiveFrom(start).span

	/**
	 * What was recorded between two points in time, in the finest resolution that reaches back that far. May be empty.
	 * With a [margin], up to that many seconds before and after are included in the same resolution.
	 */
	fun slice(start: Long, end: Long, margin: Long = 0): Slice {
		val mean = archiveFrom(start)
		// Rows that are newer than wanted.
		val skipped = (((mean.end - end - margin).coerceAtLeast(0) + mean.span - 1) / mean.span).coerceAtMost(mean.size.toLong())
		val sliceEnd = mean.end - skipped * mean.span
		val to = mean.size - skipped.toInt()
		val from = (to - (sliceEnd - start + margin).coerceAtLeast(0) / mean.span).coerceAtLeast(0).toInt()
		fun rows(function: String): List<DoubleArray> =
			(archives.firstOrNull { it.function == function && it.span == mean.span && it.size == mean.size } ?: mean)
				.values.map { it.copyOfRange(from, to) }
		return Slice(sliceEnd, mean.span, rows("AVERAGE"), rows("MIN"), rows("MAX"))
	}

	/** The newest value of a column, as far back as the finest resolution goes. */
	fun latest(column: Int): Double? = averages.first().values[column].lastOrNull { !it.isNaN() }

	companion object {
		private const val SIGNATURE = "RRD4J, version 0.2"

		/** Null if it is not such a file or is cut off. */
		fun read(data: ByteBuffer): Recording? = runCatching {
			fun text() = String(CharArray(20) { data.char }).trim()
			require(text() == SIGNATURE)
			val step = data.long
			val columnCount = data.int
			val archiveCount = data.int
			val lastUpdate = data.long
			val columns = List(columnCount) {
				val name = text()
				val type = text()
				// Heartbeat, limits, last value, seconds without value, running sum.
				repeat(6) { data.long }
				Column(name, isCounter = type != "GAUGE")
			}
			val archives = List(archiveCount) {
				val function = text()
				data.double
				val span = step * data.int
				val rows = data.int
				val oldest = List(columnCount) {
					// Followed by the running sum and the number of steps without value.
					data.int.also { repeat(2) { data.long } }
				}
				val stored = List(rows) { DoubleArray(columnCount) { data.double } }
				val values = oldest.mapIndexed { column, first -> DoubleArray(rows) { stored[(first + it) % rows][column] } }
				Archive(function, span, lastUpdate - lastUpdate % span, values)
			}
			require(columns.isNotEmpty() && archives.any { it.function == "AVERAGE" })
			Recording(columns, archives, lastUpdate)
		}.getOrNull()
	}
}
