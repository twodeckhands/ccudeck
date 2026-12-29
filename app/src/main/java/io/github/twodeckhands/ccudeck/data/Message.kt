package io.github.twodeckhands.ccudeck.data

/** A pending alarm or service message of the CCU. */
data class Message(
	val id: Int,
	/** True for an alarm variable, false for a message about a device. */
	val isAlarm: Boolean,
	/** Name of the device, channel or alarm variable. */
	val source: String,
	/** Parameter of the device such as LOWBAT; for alarms what the CCU calls the triggered state. */
	val reason: String,
	/** For parameters with several states the present one, such as SABOTAGE. */
	val state: String,
	val since: String,
	/** Messages about an ongoing state go away by themselves and cannot be confirmed. */
	val canConfirm: Boolean,
)

object MessageScripts {
	/** The same selection as on the CCU's own pages for alarm and service messages. */
	val list = """
		string T = "\t"; string i; object o; object oT; object oC; object oD; integer t; string sD;
		foreach(i, dom.GetObject(ID_SYSTEM_VARIABLES).EnumIDs()) {
		  o = dom.GetObject(i);
		  if (o) { if (o.IsTypeOf(OT_ALARMDP)) { if ((o.AlState() == asOncoming) && (o.State() == true)) {
		    WriteLine("A" # T # i # T # o.AlOccurrenceTime() # T # o.ValueName1() # T # o.Name());
		  } } }
		}
		foreach(i, dom.GetObject(ID_SERVICES).EnumIDs()) {
		  o = dom.GetObject(i);
		  if (o) { if (o.IsTypeOf(OT_ALARMDP)) { if (o.AlState() == asOncoming) {
		    t = o.LastTriggerID();
		    if (t == ID_ERROR) { t = o.AlTriggerDP(); }
		    oT = dom.GetObject(t);
		    if (oT) {
		      oC = dom.GetObject(oT.Channel());
		      if (oC) {
		        sD = "";
		        oD = dom.GetObject(oC.Device());
		        if (oD) { sD = oD.Name(); }
		        WriteLine("S" # T # i # T # o.AlOccurrenceTime() # T # oT.Operations() # T # oT.Name() # T # oT.ValueList() # T # o.Value() # T # oC.Address() # T # oC.Name() # T # sD);
		      }
		    }
		  } } }
		}
		WriteLine("END");
	""".trimIndent()

	/** Prints how many of the messages exist. Confirming twice does no harm. */
	fun confirm(ids: Collection<Int>): String = buildString {
		append("object o; integer n = 0;\n")
		for (id in ids) append("o = dom.GetObject($id); if (o) { if (o.IsTypeOf(OT_ALARMDP)) { o.AlReceipt(); n = n + 1; } }\n")
		append("WriteLine(n);\nWriteLine(\"END\");")
	}
}
