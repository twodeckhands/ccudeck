package io.github.twodeckhands.ccudeck.data

/** Read-only HomeMatic scripts. Value() and Timestamp() read the ReGa cache and cause no radio traffic. */
object RegaScripts {
	/** Structure of all categories (ReGa "functions"). Runs only on first start or on request. */
	val inventory = """
		string T = "\t"; string sF; string sC; string sP; string sU; object oF; object oC; object oD; object oP;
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
		          sU = "";
		          oP = dom.GetObject(oD.Interface());
		          if (oP) { oP = dom.GetObject(oP.Name() # "." # oD.Address() # ":0.UNREACH"); if (oP) { sU = oP.ID(); } }
		          WriteLine("C" # T # sC # T # oC.Name() # T # oC.Address() # T # oC.HssType() # T # oD.HssType() # T # oD.Name() # T # sU);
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
	fun payload(response: String): List<String> {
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
			Channel(id, f[2], f[3], f[4], f[5], f[6], datapoints[id]?.values?.toList().orEmpty(), f.getOrNull(7)?.toIntOrNull())
		}
		return Inventory(categories.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }), channels)
	}

	/** One record per match of [start]. Free text may contain line breaks: such lines are glued back together. */
	private fun records(response: String, start: Regex): List<String> {
		val records = mutableListOf<StringBuilder>()
		for (line in payload(response)) {
			if (start.containsMatchIn(line)) records += StringBuilder(line)
			else records.lastOrNull()?.append('\n')?.append(line)
		}
		return records.map { it.toString() }
	}

	fun programs(response: String): List<Program> =
		records(response, PROGRAM_START).map { it.split('\t', limit = 8) }.filter { it.size == 8 }.map { f ->
			Program(
				id = f[1].toInt(),
				name = f[2],
				description = f[7].trim(),
				isActive = f[3] == "true",
				isInternal = f[4] == "false" || f[5] == "true",
				lastRun = timeOrNull(f[6]),
			)
		}.distinctBy { it.id }.sortedWith(compareBy<Program> { it.isInternal }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })

	fun variables(response: String): List<Variable> =
		records(response, VARIABLE_START).map { it.split('\t', limit = 17) }.filter { it.size == 17 }.map { f ->
			val kind = when {
				f[4] == ALARM_SUBTYPE -> VariableKind.Alarm
				f[3].toIntOrNull() == ValueType.BOOL -> VariableKind.Logic
				f[3].toIntOrNull() == ValueType.STRING -> VariableKind.Text
				f[8].isNotEmpty() -> VariableKind.Choice
				else -> VariableKind.Number
			}
			val isCut = (f[14].toIntOrNull() ?: 0) > VariableScripts.MAX_LENGTH
			Variable(
				id = f[1].toInt(),
				name = f[2],
				description = f[15].trim(),
				kind = kind,
				raw = f[16],
				isCut = isCut,
				unit = f[5],
				min = f[6].toDoubleOrNull(),
				max = f[7].toDoubleOrNull(),
				options = when (kind) {
					VariableKind.Logic, VariableKind.Alarm -> listOf(f[9], f[10])
					VariableKind.Choice -> f[8].split(';')
					VariableKind.Number, VariableKind.Text -> emptyList()
				},
				changed = timeOrNull(f[13]),
				isInternal = f[11] == "false" || f[12] == "true",
				isEditable = f[12] != "true" && !isCut,
			)
		}.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

	/** Alarms first, then the newest. */
	fun messages(response: String): List<Message> = payload(response).mapNotNull { line ->
		val f = line.split('\t')
		val id = f.getOrNull(1)?.toIntOrNull()
		when {
			id == null -> null
			f[0] == "A" && f.size == 5 -> Message(id, isAlarm = true, f[4], f[3], "", f[2], canConfirm = true)
			f[0] == "S" && f.size == 10 -> Message(
				id, isAlarm = false,
				// Channel 0 stands for the device as a whole and often still has its factory name.
				source = f[9].takeIf { f[7].endsWith(":0") && it.isNotEmpty() } ?: f[8],
				reason = f[4].substringAfterLast('.'),
				state = f[5].split(';').getOrNull(f[6].toIntOrNull() ?: -1).orEmpty(),
				since = f[2],
				canConfirm = (f[3].toIntOrNull() ?: 0) and 2 != 0,
			)
			else -> null
		}
	}.sortedWith(compareBy<Message> { !it.isAlarm }.thenByDescending { it.since })

	fun acceptedCommands(response: String): Int = payload(response).firstOrNull()?.trim()?.toIntOrNull() ?: 0

	fun values(response: String): Map<Int, DpValue> = records(response, VALUE_START).associate { record ->
		val rest = record.substringAfter('\t')
		record.substringBefore('\t').toInt() to DpValue(raw = rest.substringBeforeLast('\t', ""), timestamp = rest.substringAfterLast('\t'))
	}

	private fun timeOrNull(text: String) = text.takeUnless { it.isBlank() || it.startsWith("1970") }

	private const val ALARM_SUBTYPE = "6"
	private val PROGRAM_START = Regex("""^G\t\d+\t""")
	private val VARIABLE_START = Regex("""^V\t\d+\t""")
	private val VALUE_START = Regex("""^\d+\t""")
}
