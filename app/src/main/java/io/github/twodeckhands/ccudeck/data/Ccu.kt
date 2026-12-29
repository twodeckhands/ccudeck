package io.github.twodeckhands.ccudeck.data

/** What the app needs from a CCU, be it the real one or the invented one of the demo. Failures are [CcuException]s. */
interface Ccu {
	/** Categories, channels and datapoints as text for [RegaParser.inventory]. */
	suspend fun inventoryText(): String

	suspend fun values(ids: Collection<Int>): Map<Int, DpValue>

	suspend fun send(commands: List<Command>)

	suspend fun programs(): List<Program>

	suspend fun runProgram(id: Int)

	suspend fun setProgramActive(id: Int, active: Boolean)

	suspend fun variables(): List<Variable>

	suspend fun messages(): List<Message>

	suspend fun confirm(messageIds: Collection<Int>)

	/** Everything about the diagrams except the recorded values, as lines for [DiagramParser.diagrams]. */
	suspend fun diagramLines(): List<String>

	suspend fun recording(diagramId: Int): Recording
}
