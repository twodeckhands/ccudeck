package io.github.twodeckhands.ccudeck.data

enum class VariableKind { Logic, Alarm, Choice, Number, Text }

/** A system variable of the CCU. */
data class Variable(
	val id: Int,
	val name: String,
	val description: String,
	val kind: VariableKind,
	/** As the CCU stores it; empty if nothing was ever set. Only the beginning if [isCut]. */
	val raw: String,
	/** Some add-ons keep whole lists in a text; fetching them with every refresh would burden the CCU. */
	val isCut: Boolean,
	val unit: String,
	val min: Double?,
	val max: Double?,
	/** What the CCU calls the values: false and true, or the entries of a choice. */
	val options: List<String>,
	/** Null if it was never set. */
	val changed: String?,
	/** Hidden on the CCU's own page, or used by the CCU itself. */
	val isInternal: Boolean,
	/** The CCU keeps variables of its own, such as the number of messages; changing them makes no sense. */
	val isEditable: Boolean,
) {
	val number: Double? get() = raw.toDoubleOrNull()

	/** Position within [options]; like the CCU, takes an empty value as the first option. */
	val selected: Int get() = if (kind == VariableKind.Choice) number?.toInt() ?: 0 else if (raw == "true") 1 else 0

	fun valueFor(option: Int): RegaValue = if (kind == VariableKind.Choice) RegaValue.Whole(option) else RegaValue.Flag(option == 1)

	/** Null unless [input] is a number within the limits; accepts a decimal comma. */
	fun numberFrom(input: String): RegaValue? =
		input.trim().replace(',', '.').toDoubleOrNull()
			?.takeIf { it.isFinite() && it >= (min ?: it) && it <= (max ?: it) }
			?.let { RegaValue.Decimal(it, digits = 6) }

	/** Null if [input] contains characters the CCU cannot store. */
	fun textFrom(input: String): RegaValue? = if (input.all { it.code <= 0xFF }) RegaValue.Text(input) else null

	companion object {
		/** Variables in which the CCU counts pending alarm and service messages. */
		const val ALARM_COUNT = 40
		const val SERVICE_COUNT = 41
	}
}

object VariableScripts {
	const val MAX_LENGTH = 1000

	/** Description and value come last because they are free text; only the value may contain line breaks. */
	val list = """
		string T = "\t"; string i; string v; integer n; object o;
		foreach(i, dom.GetObject(ID_SYSTEM_VARIABLES).EnumIDs()) {
		  o = dom.GetObject(i);
		  if (o) {
		    v = "" # o.Value();
		    n = v.Length();
		    if (n > $MAX_LENGTH) { v = v.Substr(0, $MAX_LENGTH); }
		    WriteLine("V" # T # i # T # o.Name() # T # o.ValueType() # T # o.ValueSubType() # T # o.ValueUnit() # T # o.ValueMin() # T # o.ValueMax() # T # o.ValueList() # T # o.ValueName0() # T # o.ValueName1() # T # o.Visible() # T # o.Internal() # T # o.Timestamp() # T # n # T # o.DPInfo() # T # v);
		  }
		}
		WriteLine("END");
	""".trimIndent()
}
