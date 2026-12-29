package io.github.twodeckhands.ccudeck

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.twodeckhands.ccudeck.data.Ccu
import io.github.twodeckhands.ccudeck.data.CcuConfig
import io.github.twodeckhands.ccudeck.data.CcuError
import io.github.twodeckhands.ccudeck.data.CcuException
import io.github.twodeckhands.ccudeck.data.Command
import io.github.twodeckhands.ccudeck.data.DemoCcu
import io.github.twodeckhands.ccudeck.data.Diagram
import io.github.twodeckhands.ccudeck.data.DiagramParser
import io.github.twodeckhands.ccudeck.data.DpValue
import io.github.twodeckhands.ccudeck.data.Inventory
import io.github.twodeckhands.ccudeck.data.Message
import io.github.twodeckhands.ccudeck.data.Program
import io.github.twodeckhands.ccudeck.data.ReadBack
import io.github.twodeckhands.ccudeck.data.Recording
import io.github.twodeckhands.ccudeck.data.RegaClient
import io.github.twodeckhands.ccudeck.data.RegaParser
import io.github.twodeckhands.ccudeck.data.RegaValue
import io.github.twodeckhands.ccudeck.data.SettingsStore
import io.github.twodeckhands.ccudeck.data.Variable
import io.github.twodeckhands.ccudeck.data.parse
import java.io.File
import java.time.LocalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class DeckApplication : Application() {
	val settings by lazy { SettingsStore(this) }
	private val realCcu by lazy { RegaClient(settings) }
	private val demoCcu by lazy { DemoCcu({ resources.getBoolean(R.bool.is_german) }) }

	/** Decided for every single request, so nothing meant for the demo can reach the real CCU, or the other way round. */
	val ccu: Ccu get() = if (settings.isDemo.value) demoCcu else realCcu
}

data class DeckState(
	val inventory: Inventory? = null,
	val values: Map<Int, DpValue> = emptyMap(),
	val isLoadingInventory: Boolean = false,
	val error: CcuError? = null,
	/** Kept apart from [error], which the next successful refresh clears. */
	val commandError: CcuError? = null,
	val updatedAt: LocalTime? = null,
	val programs: List<Program>? = null,
	val variables: List<Variable>? = null,
	val messages: List<Message>? = null,
	/** Pending alarm and service messages. */
	val messageCount: Int = 0,
	val diagrams: List<Diagram> = emptyList(),
	/** Recorded values by diagram. */
	val recordings: Map<Int, Recording> = emptyMap(),
	val isLoadingRecording: Boolean = false,
)

class DeckViewModel(application: Application) : AndroidViewModel(application) {
	private val app = application as DeckApplication
	private val cache = File(application.filesDir, "structure.tsv")
	private val diagramCache = File(application.filesDir, "diagrams.tsv")
	private val _state = MutableStateFlow(DeckState())

	/** Ends together with the interest in the present CCU. Whatever is still on its way then must not show up any more. */
	private var session = newSession()
	private var inventoryJob: Job? = null
	private val orderVersion = MutableStateFlow(0)
	private val refreshNow = Channel<Unit>(Channel.CONFLATED)
	private val started = Channel<String>(Channel.BUFFERED)
	private val readBacks = mutableMapOf<Int, Job>()
	private var openLists = 0
	private val recordingTimes = mutableMapOf<Int, Long>()
	private val _showInternalPrograms = MutableStateFlow(app.settings.showInternalPrograms)
	private val _showInternalVariables = MutableStateFlow(app.settings.showInternalVariables)
	private val _closedWhenVertical = MutableStateFlow(app.settings.closedWhenVertical)

	val state: StateFlow<DeckState> = _state.asStateFlow()
	val config: StateFlow<CcuConfig> = app.settings.config
	val certificate: StateFlow<String?> = app.settings.certificate
	val isDemo: StateFlow<Boolean> = app.settings.isDemo

	/** Changes whenever a manual order was saved. */
	val orderChanges: StateFlow<Int> = orderVersion.asStateFlow()

	val showInternalPrograms: StateFlow<Boolean> = _showInternalPrograms.asStateFlow()
	val showInternalVariables: StateFlow<Boolean> = _showInternalVariables.asStateFlow()

	/** Channels of tilt sensors that count as closed when they are vertical. */
	val closedWhenVertical: StateFlow<Set<Int>> = _closedWhenVertical.asStateFlow()

	/** Names of programs that were just started. */
	val startedPrograms = started.receiveAsFlow()

	/** Uses the stored structure if there is one, so a normal app start does not burden the CCU. */
	fun start() {
		// Costs nothing, and the language may have changed.
		if (isDemo.value) return loadInventory(useCache = false)
		if (config.value.host.isBlank()) return
		if (_state.value.inventory == null && inventoryJob?.isActive != true) loadInventory(useCache = true)
	}

	fun reloadInventory() = loadInventory(useCache = false)

	private fun loadInventory(useCache: Boolean) {
		val previous = inventoryJob
		val isDemo = isDemo.value
		inventoryJob = session.launch {
			// The demo has no need to wait for a CCU that may not even answer.
			if (!isDemo) previous?.cancelAndJoin()
			_state.update { it.copy(isLoadingInventory = !isDemo, error = null) }
			try {
				val cached = if (useCache) withContext(Dispatchers.IO) { readCache() } else null
				val inventory = cached ?: fetchInventory()
				_state.update { it.copy(inventory = inventory) }
				val diagrams = (if (cached != null) withContext(Dispatchers.IO) { readDiagramCache() } else null) ?: fetchDiagrams()
				_state.update { it.copy(diagrams = diagrams) }
			} catch (e: CcuException) {
				ensureActive()
				_state.update { it.copy(error = e.error) }
			} finally {
				if (isActive) _state.update { it.copy(isLoadingInventory = false) }
			}
		}
	}

	private fun readCache(): Inventory? =
		if (cache.exists()) runCatching { RegaParser.inventory(cache.readText()) }.getOrNull() else null

	private suspend fun fetchInventory(): Inventory {
		val text = app.ccu.inventoryText()
		return withContext(Dispatchers.Default) { parse { RegaParser.inventory(text) } }
			.also { if (!isDemo.value) withContext(Dispatchers.IO) { cache.writeText(text) } }
	}

	private fun readDiagramCache(): List<Diagram>? =
		if (diagramCache.exists()) runCatching { DiagramParser.diagrams(diagramCache.readLines()) }.getOrNull() else null

	private suspend fun fetchDiagrams(): List<Diagram> {
		val lines = app.ccu.diagramLines()
		if (!isDemo.value) withContext(Dispatchers.IO) { diagramCache.writeText(lines.joinToString("\n")) }
		return DiagramParser.diagrams(lines)
	}

	/** The CCU records every few minutes, so there is no point in asking for the same diagram more often. */
	fun loadRecording(diagramId: Int, refresh: Boolean = false) = execute {
		val age = System.currentTimeMillis() - (recordingTimes[diagramId] ?: 0)
		if (_state.value.isLoadingRecording || !refresh && age < RECORDING_LIFETIME_MS) return@execute
		_state.update { it.copy(isLoadingRecording = true) }
		try {
			val recording = app.ccu.recording(diagramId)
			recordingTimes[diagramId] = System.currentTimeMillis()
			_state.update { it.copy(recordings = it.recordings + (diagramId to recording)) }
		} finally {
			_state.update { it.copy(isLoadingRecording = false) }
		}
	}

	suspend fun pollValues(datapointIds: List<Int>) {
		val ids = datapointIds.distinct()
		if (ids.isEmpty()) return
		openLists++
		try {
			poll { refreshValues(ids) }
		} finally {
			openLists--
		}
	}

	/** A tiny request for pages that show nothing else from the CCU. */
	suspend fun pollMessageCount() = poll { refreshValues(emptyList()) }

	/** The number of messages comes along with every request, so it needs none of its own. */
	private suspend fun refreshValues(ids: List<Int>) {
		val fresh = app.ccu.values(ids + MESSAGE_COUNTS)
		val count = MESSAGE_COUNTS.sumOf { fresh[it]?.raw?.toDoubleOrNull()?.toInt() ?: 0 }
		_state.update { it.copy(values = it.values + fresh, messageCount = count) }
	}

	suspend fun pollPrograms() = poll {
		val programs = app.ccu.programs()
		_state.update { it.copy(programs = programs) }
	}

	suspend fun pollVariables() = poll {
		val variables = app.ccu.variables()
		_state.update { it.copy(variables = variables) }
	}

	suspend fun pollMessages() = poll {
		val messages = app.ccu.messages()
		_state.update { it.copy(messages = messages, messageCount = messages.size) }
	}

	/** Repeats the request until cancelled. Slows down while the CCU does not answer. */
	private suspend fun poll(request: suspend () -> Unit) {
		var failures = 0
		while (true) {
			val usedConfig = config.value
			try {
				request()
				_state.update { it.copy(error = null, updatedAt = LocalTime.now()) }
				failures = 0
			} catch (e: CcuException) {
				currentCoroutineContext().ensureActive()
				_state.update { it.copy(error = e.error) }
				failures++
				// Repeating a rejected login is pointless and looks like an attack: wait for new settings.
				if (e.error == CcuError.LoginRequired) config.first { it != usedConfig }
			}
			val interval = config.value.refreshSeconds * 1000L
			val pause = (interval shl failures.coerceAtMost(4)).coerceAtMost(maxOf(interval, MAX_BACKOFF_MS))
			withTimeoutOrNull(pause) { refreshNow.receive() }
		}
	}

	fun send(command: Command) = execute {
		app.ccu.send(listOf(command))
		if (command.showImmediately) _state.update { s ->
			val old = s.values[command.datapointId] ?: return@update s
			s.copy(values = s.values + (command.datapointId to old.copy(raw = command.value.raw)))
		}
		readBack(command)
	}

	/** Follows the device until it is done, for example until a cover has arrived. */
	private fun readBack(command: Command) {
		val channel = _state.value.inventory?.channelWith(command.datapointId) ?: return
		readBacks.remove(channel.id)?.cancel()
		readBacks[channel.id] = session.launch {
			val readBack = ReadBack(channel, command)
			try {
				for (pause in readBack.pauses) {
					delay(pause)
					// Nobody is looking any more.
					if (openLists == 0) return@launch
					val fresh = app.ccu.values(readBack.datapointIds)
					_state.update { it.copy(values = it.values + fresh) }
					if (readBack.isDone(fresh)) return@launch
				}
			} catch (_: CcuException) {
				// The regular refresh reports connection problems.
			}
		}
	}

	fun runProgram(program: Program) = execute {
		app.ccu.runProgram(program.id)
		started.trySend(program.name)
		refreshSoon()
	}

	fun setProgramActive(program: Program, active: Boolean) = execute {
		app.ccu.setProgramActive(program.id, active)
		_state.update { s -> s.copy(programs = s.programs?.map { if (it.id == program.id) it.copy(isActive = active) else it }) }
		refreshSoon()
	}

	fun setVariable(variable: Variable, value: RegaValue) = execute {
		app.ccu.send(listOf(Command(variable.id, value)))
		_state.update { s -> s.copy(variables = s.variables?.map { if (it.id == variable.id) it.copy(raw = value.raw) else it }) }
		refreshSoon()
	}

	fun confirmMessages(messages: List<Message>) = execute {
		val ids = messages.filter { it.canConfirm }.map { it.id }.toSet()
		if (ids.isEmpty()) return@execute
		app.ccu.confirm(ids)
		// Whatever is still pending comes back with the refresh.
		_state.update { s ->
			val left = s.messages?.filter { it.id !in ids }
			s.copy(messages = left, messageCount = left?.size ?: s.messageCount)
		}
		refreshSoon()
	}

	private suspend fun refreshSoon() {
		delay(1500)
		refreshNow.trySend(Unit)
	}

	fun setShowInternalPrograms(show: Boolean) {
		app.settings.showInternalPrograms = show
		_showInternalPrograms.value = show
	}

	fun setShowInternalVariables(show: Boolean) {
		app.settings.showInternalVariables = show
		_showInternalVariables.value = show
	}

	fun setClosedWhenVertical(channelId: Int, vertical: Boolean) {
		_closedWhenVertical.update { if (vertical) it + channelId else it - channelId }
		app.settings.closedWhenVertical = _closedWhenVertical.value
	}

	private fun execute(action: suspend () -> Unit) {
		session.launch {
			_state.update { it.copy(commandError = null) }
			try {
				action()
			} catch (e: CcuException) {
				ensureActive()
				_state.update { it.copy(commandError = e.error) }
			}
		}
	}

	/** The entries in the order the user gave this [list]; others follow by name. */
	fun <T> inOrder(list: String, entries: List<T>, id: (T) -> Int, name: (T) -> String): List<T> {
		val position = app.settings.order(list).withIndex().associate { (index, id) -> id to index }
		return entries.sortedWith(compareBy<T> { position[id(it)] ?: Int.MAX_VALUE }.thenBy(String.CASE_INSENSITIVE_ORDER) { name(it) })
	}

	/** No ids return to sorting by name. */
	fun saveOrder(list: String, ids: List<Int>) {
		app.settings.saveOrder(list, ids)
		orderVersion.update { it + 1 }
	}

	fun saveConfig(config: CcuConfig) {
		val hostChanged = config.host != this.config.value.host
		app.settings.save(config)
		if (hostChanged) {
			forgetCcu()
			cache.delete()
			diagramCache.delete()
		}
		_state.update { it.copy(error = null) }
		start()
	}

	/** Forgets address, login, certificate and devices. The order of the lists stays, in case the same CCU comes back. */
	fun disconnect() = saveConfig(CcuConfig(refreshSeconds = config.value.refreshSeconds))

	/** The settings and lists of the real CCU stay as they are and are back when the demo ends. */
	fun setDemo(on: Boolean) {
		if (on == isDemo.value) return
		app.settings.setDemo(on)
		forgetCcu()
		_showInternalPrograms.value = app.settings.showInternalPrograms
		_showInternalVariables.value = app.settings.showInternalVariables
		_closedWhenVertical.value = app.settings.closedWhenVertical
		orderVersion.update { it + 1 }
		start()
	}

	private fun newSession() = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext.job))

	private fun forgetCcu() {
		session.cancel()
		session = newSession()
		readBacks.clear()
		recordingTimes.clear()
		_state.value = DeckState()
	}

	fun resetCertificate() = app.settings.rememberCertificate(null)

	private companion object {
		const val MAX_BACKOFF_MS = 60_000L
		const val RECORDING_LIFETIME_MS = 150_000L
		val MESSAGE_COUNTS = listOf(Variable.ALARM_COUNT, Variable.SERVICE_COUNT)
	}
}
