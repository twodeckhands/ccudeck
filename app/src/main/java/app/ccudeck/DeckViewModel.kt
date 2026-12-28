package app.ccudeck

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.ccudeck.data.CcuConfig
import app.ccudeck.data.CcuError
import app.ccudeck.data.CcuException
import app.ccudeck.data.Channel as CcuChannel
import app.ccudeck.data.Command
import app.ccudeck.data.Datapoint
import app.ccudeck.data.DpValue
import app.ccudeck.data.Inventory
import app.ccudeck.data.Program
import app.ccudeck.data.ReadBack
import app.ccudeck.data.RegaClient
import app.ccudeck.data.RegaParser
import app.ccudeck.data.SettingsStore
import app.ccudeck.data.parse
import java.io.File
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class DeckApplication : Application() {
	val settings by lazy { SettingsStore(this) }
	val client by lazy { RegaClient(settings) }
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
)

class DeckViewModel(application: Application) : AndroidViewModel(application) {
	private val app = application as DeckApplication
	private val cache = File(application.filesDir, "inventory.tsv")
	private val _state = MutableStateFlow(DeckState())
	private var inventoryJob: Job? = null
	private val orderVersion = MutableStateFlow(0)
	private val refreshNow = Channel<Unit>(Channel.CONFLATED)
	private val started = Channel<String>(Channel.BUFFERED)
	private val readBacks = mutableMapOf<Int, Job>()
	private var activePolls = 0
	private val _showInternalPrograms = MutableStateFlow(app.settings.showInternalPrograms)

	val state: StateFlow<DeckState> = _state.asStateFlow()
	val config: StateFlow<CcuConfig> = app.settings.config
	val certificate: StateFlow<String?> = app.settings.certificate

	/** Changes whenever a manual order was saved. */
	val orderChanges: StateFlow<Int> = orderVersion.asStateFlow()

	val showInternalPrograms: StateFlow<Boolean> = _showInternalPrograms.asStateFlow()

	/** Names of programs that were just started. */
	val startedPrograms = started.receiveAsFlow()

	/** Uses the stored structure if there is one, so a normal app start does not burden the CCU. */
	fun start() {
		if (config.value.host.isBlank()) return
		if (_state.value.inventory == null && inventoryJob?.isActive != true) loadInventory(useCache = true)
	}

	fun reloadInventory() = loadInventory(useCache = false)

	private fun loadInventory(useCache: Boolean) {
		val previous = inventoryJob
		inventoryJob = viewModelScope.launch {
			previous?.cancelAndJoin()
			_state.update { it.copy(isLoadingInventory = true, error = null) }
			try {
				val cached = if (useCache) withContext(Dispatchers.IO) { readCache() } else null
				val inventory = cached ?: fetchInventory()
				_state.update { it.copy(inventory = inventory) }
			} catch (e: CcuException) {
				_state.update { it.copy(error = e.error) }
			} finally {
				_state.update { it.copy(isLoadingInventory = false) }
			}
		}
	}

	private fun readCache(): Inventory? =
		if (cache.exists()) runCatching { RegaParser.inventory(cache.readText()) }.getOrNull() else null

	private suspend fun fetchInventory(): Inventory {
		val text = app.client.inventoryText()
		return withContext(Dispatchers.Default) { parse { RegaParser.inventory(text) } }
			.also { withContext(Dispatchers.IO) { cache.writeText(text) } }
	}

	suspend fun pollValues(datapoints: List<Datapoint>) {
		val ids = datapoints.map { it.id }.distinct()
		if (ids.isEmpty()) return
		poll {
			val fresh = app.client.values(ids)
			_state.update { it.copy(values = it.values + fresh) }
		}
	}

	suspend fun pollPrograms() = poll {
		val programs = app.client.programs()
		_state.update { it.copy(programs = programs) }
	}

	/** Repeats the request until cancelled. Slows down while the CCU does not answer. */
	private suspend fun poll(request: suspend () -> Unit) = try {
		activePolls++
		var failures = 0
		while (true) {
			val usedConfig = config.value
			try {
				request()
				_state.update { it.copy(error = null, updatedAt = LocalTime.now()) }
				failures = 0
			} catch (e: CcuException) {
				_state.update { it.copy(error = e.error) }
				failures++
				// Repeating a rejected login is pointless and looks like an attack: wait for new settings.
				if (e.error == CcuError.LoginRequired) config.first { it != usedConfig }
			}
			val interval = config.value.refreshSeconds * 1000L
			val pause = (interval shl failures.coerceAtMost(4)).coerceAtMost(maxOf(interval, MAX_BACKOFF_MS))
			withTimeoutOrNull(pause) { refreshNow.receive() }
		}
	} finally {
		activePolls--
	}

	fun send(command: Command) = execute {
		app.client.send(listOf(command))
		if (command.showImmediately) _state.update { s ->
			val old = s.values[command.datapointId] ?: return@update s
			s.copy(values = s.values + (command.datapointId to old.copy(raw = command.value.literal)))
		}
		readBack(command)
	}

	/** Follows the device until it is done, for example until a cover has arrived. */
	private fun readBack(command: Command) {
		val channel = _state.value.inventory?.channelWith(command.datapointId) ?: return
		readBacks.remove(channel.id)?.cancel()
		readBacks[channel.id] = viewModelScope.launch {
			val readBack = ReadBack(channel, command)
			try {
				for (pause in readBack.pauses) {
					delay(pause)
					// Nobody is looking any more.
					if (activePolls == 0) return@launch
					val fresh = app.client.values(readBack.datapointIds)
					_state.update { it.copy(values = it.values + fresh) }
					if (readBack.isDone(fresh)) return@launch
				}
			} catch (_: CcuException) {
				// The regular refresh reports connection problems.
			}
		}
	}

	fun runProgram(program: Program) = execute {
		app.client.runProgram(program.id)
		started.trySend(program.name)
		refreshSoon()
	}

	fun setProgramActive(program: Program, active: Boolean) = execute {
		app.client.setProgramActive(program.id, active)
		_state.update { s -> s.copy(programs = s.programs?.map { if (it.id == program.id) it.copy(isActive = active) else it }) }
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

	private fun execute(action: suspend () -> Unit) {
		viewModelScope.launch {
			_state.update { it.copy(commandError = null) }
			try {
				action()
			} catch (e: CcuException) {
				_state.update { it.copy(commandError = e.error) }
			}
		}
	}

	fun sortedChannels(inventory: Inventory, categoryId: Int): List<CcuChannel> {
		val position = app.settings.order(categoryId).withIndex().associate { (index, id) -> id to index }
		return inventory.channelsOf(categoryId)
			.sortedWith(compareBy<CcuChannel> { position[it.id] ?: Int.MAX_VALUE }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
	}

	/** An empty list returns to sorting by name. */
	fun saveOrder(categoryId: Int, channelIds: List<Int>) {
		app.settings.saveOrder(categoryId, channelIds)
		orderVersion.update { it + 1 }
	}

	fun saveConfig(config: CcuConfig) {
		val hostChanged = config.host != this.config.value.host
		app.settings.save(config)
		if (hostChanged) {
			cache.delete()
			_state.value = DeckState()
		}
		_state.update { it.copy(error = null) }
		start()
	}

	fun resetCertificate() = app.settings.rememberCertificate(null)

	private companion object {
		const val MAX_BACKOFF_MS = 60_000L
	}
}
