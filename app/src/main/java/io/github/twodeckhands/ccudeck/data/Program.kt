package io.github.twodeckhands.ccudeck.data

data class Program(
	val id: Int,
	val name: String,
	val description: String,
	/** Whether the CCU runs it on its own triggers. Starting it by hand works either way. */
	val isActive: Boolean,
	/** Marked as internal or as not visible on the CCU. */
	val isInternal: Boolean,
	/** Null if the CCU has no record, which may also be the case after it was restarted. */
	val lastRun: String?,
)

object ProgramScripts {
	/**
	 * EnumUsedIDs() leaves out internal programs, so they come from a list of their own, as in the CCU's
	 * web page. The description is last because it is free text and may contain line breaks.
	 */
	val list = """
		string T = "\t"; string i; object o;
		foreach(i, dom.GetObject(ID_PROGRAMS).EnumUsedIDs()) {
		  o = dom.GetObject(i);
		  if (o) { WriteLine("G" # T # i # T # o.Name() # T # o.Active() # T # o.Visible() # T # o.Internal() # T # o.ProgramLastExecuteTime() # T # o.PrgInfo()); }
		}
		foreach(i, dom.GetObject(ID_PROGRAMS).EnumEnabledInternalIDs()) {
		  o = dom.GetObject(i);
		  if (o) { WriteLine("G" # T # i # T # o.Name() # T # o.Active() # T # o.Visible() # T # "true" # T # o.ProgramLastExecuteTime() # T # o.PrgInfo()); }
		}
		WriteLine("END");
	""".trimIndent()

	/** Prints 1 if the program exists and was started. */
	fun run(id: Int) = """
		object o = dom.GetObject($id); integer n = 0;
		if (o) { if (o.IsTypeOf(OT_PROGRAM)) { o.ProgramExecute(); n = 1; } }
		WriteLine(n);
		WriteLine("END");
	""".trimIndent()

	/** Prints 1 if the program has the wanted state afterwards. */
	fun setActive(id: Int, active: Boolean) = """
		object o = dom.GetObject($id); integer n = 0;
		if (o) { if (o.IsTypeOf(OT_PROGRAM)) { o.Active($active); if (o.Active() == $active) { n = 1; } } }
		WriteLine(n);
		WriteLine("END");
	""".trimIndent()
}
