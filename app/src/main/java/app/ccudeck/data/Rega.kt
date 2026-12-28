package app.ccudeck.data

/** Read-only HomeMatic scripts. Value() and Timestamp() read the ReGa cache and cause no radio traffic. */
object RegaScripts {
	/** Structure of all categories (ReGa "functions"). Runs only on first start or on request. */
	val inventory = """
		string T = "\t"; string sF; string sC; string sP; object oF; object oC; object oD; object oP;
		foreach(sF, dom.GetObject(ID_FUNCTIONS).EnumUsedIDs()) {
		  oF = dom.GetObject(sF);
		  if (oF) { WriteLine("F" # T # sF # T # oF.Name() # T # oF.EnumUsedIDs()); }
		}
		foreach(sF, dom.GetObject(ID_FUNCTIONS).EnumUsedIDs()) {
		  oF = dom.GetObject(sF);
		  if (oF) {
		    foreach(sC, oF.EnumUsedIDs()) {
		      oC = dom.GetObject(sC);
		      if (oC) {
		        oD = dom.GetObject(oC.Device());
		        if (oD) {
		          WriteLine("C" # T # sC # T # oC.Name() # T # oC.Address() # T # oC.HssType() # T # oD.HssType() # T # oD.Name());
		          foreach(sP, oC.DPs().EnumUsedIDs()) {
		            oP = dom.GetObject(sP);
		            if (oP) { WriteLine("P" # T # sP # T # sC # T # oP.Name() # T # oP.ValueType() # T # oP.Operations() # T # oP.ValueUnit() # T # oP.ValueList()); }
		          }
		        }
		      }
		    }
		  }
		}
		WriteLine("END");
	""".trimIndent()

	/**
	 * Sends the commands and reports how many datapoints exist. The result of State() is ignored on purpose:
	 * the CCU often returns false although the device obeys. What really happened shows when values are read back.
	 */
	fun write(commands: List<Command>): String = buildString {
		append("object o; integer n = 0;\n")
		for (c in commands) append("o = dom.GetObject(${c.datapointId}); if (o) { o.State(${c.value.literal}); n = n + 1; }\n")
		append("WriteLine(n);\nWriteLine(\"END\");")
	}

	/** One request for all given datapoints. */
	fun values(ids: Collection<Int>): String = """
		string T = "\t"; string i; object o;
		foreach(i, "${ids.joinToString("\\t")}") {
		  o = dom.GetObject(i);
		  if (o) { WriteLine(i # T # o.Value() # T # o.Timestamp()); }
		}
		WriteLine("END");
	""".trimIndent()
}

class IncompleteResponseException : Exception("END marker missing")

object RegaParser {
	private val HSS_NAME = Regex("""^[^.]+\.[^:]+:\d+\.([A-Z0-9_]+)$""")

	/** Drops the XML trailer that ReGa appends, checks completeness and returns the payload lines. */
	private fun payload(response: String): List<String> {
		val lines = response.substringBeforeLast("<xml><exec>").trimEnd().split("\r\n", "\n")
		if (lines.lastOrNull() != "END") throw IncompleteResponseException()
		return lines.dropLast(1)
	}

	fun inventory(response: String): Inventory {
		val categories = mutableListOf<Category>()
		val channelRows = LinkedHashMap<Int, List<String>>()
		val datapoints = HashMap<Int, LinkedHashMap<Int, Datapoint>>()
		for (line in payload(response)) {
			val f = line.split('\t')
			val id = f.getOrNull(1)?.toIntOrNull() ?: continue
			when (f[0]) {
				"F" -> categories += Category(id, f[2], f.drop(3).mapNotNull(String::toIntOrNull).distinct())
				"C" -> if (f.size >= 7) channelRows[id] = f
				"P" -> if (f.size >= 8) {
					val hssName = HSS_NAME.find(f[3])?.groupValues?.get(1)
					datapoints.getOrPut(f[2].toInt()) { LinkedHashMap() }[id] = Datapoint(
						id = id,
						name = hssName ?: f[3],
						isSystemVariable = hssName == null,
						valueType = f[4].toIntOrNull() ?: 0,
						operations = f[5].toIntOrNull() ?: 0,
						unit = f[6],
						enumValues = if (f[7].isEmpty()) emptyList() else f[7].split(';'),
					)
				}
			}
		}
		val channels = channelRows.mapValues { (id, f) ->
			Channel(id, f[2], f[3], f[4], f[5], f[6], datapoints[id]?.values?.toList().orEmpty())
		}
		return Inventory(categories.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }), channels)
	}

	fun programs(response: String): List<Program> {
		val records = mutableListOf<String>()
		for (line in payload(response)) {
			if (PROGRAM_START.containsMatchIn(line)) records += line
			else if (records.isNotEmpty()) records[records.lastIndex] += "\n" + line
		}
		return records.map { it.split('\t', limit = 8) }.filter { it.size == 8 }.map { f ->
			Program(
				id = f[1].toInt(),
				name = f[2],
				description = f[7].trim(),
				isActive = f[3] == "true",
				isInternal = f[4] == "false" || f[5] == "true",
				lastRun = f[6].takeUnless { it.isBlank() || it.startsWith("1970") },
			)
		}.distinctBy { it.id }.sortedWith(compareBy<Program> { it.isInternal }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
	}

	fun acceptedCommands(response: String): Int = payload(response).firstOrNull()?.trim()?.toIntOrNull() ?: 0

	fun values(response: String): Map<Int, DpValue> {
		// A text variable may itself contain line breaks: glue such lines back together.
		val records = mutableListOf<String>()
		for (line in payload(response)) {
			if (RECORD_START.containsMatchIn(line) || records.isEmpty()) records += line
			else records[records.lastIndex] += "\n" + line
		}
		return records.mapNotNull { record ->
			val id = record.substringBefore('\t').toIntOrNull() ?: return@mapNotNull null
			val rest = record.substringAfter('\t', "")
			id to DpValue(raw = rest.substringBeforeLast('\t', ""), timestamp = rest.substringAfterLast('\t'))
		}.toMap()
	}

	private val PROGRAM_START = Regex("""^G\t\d+\t""")
	private val RECORD_START = Regex("""^\d+\t""")
}
