package app.ccudeck

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.ccudeck.data.CcuConfig
import app.ccudeck.data.CcuError
import app.ccudeck.data.CcuException
import app.ccudeck.data.Channel
import app.ccudeck.data.Datapoint
import app.ccudeck.data.DpValue
import app.ccudeck.data.Inventory
import app.ccudeck.data.RegaClient
import app.ccudeck.data.RegaParser
import app.ccudeck.data.SettingsStore
import app.ccudeck.data.parse
import java.io.File
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DeckApplication : Application() {
	val settings by lazy { SettingsStore(this) }
	val client by lazy { RegaClient(settings) }
}

data class DeckState(
	val inventory: Inventory? = null,
	val values: Map<Int, DpValue> = emptyMap(),
	val isLoadingInventory: Boolean = false,
	val error: CcuError? = null,
	val updatedAt: LocalTime? = null,
)

class DeckViewModel(application: Application) : AndroidViewModel(application) {
	private val app = application as DeckApplication
	private val cache = File(application.filesDir, "inventory.tsv")
	private val _state = MutableStateFlow(DeckState())
	private var inventoryJob: Job? = null
	private val orderVersion = MutableStateFlow(0)

	val state: StateFlow<DeckState> = _state.asStateFlow()
	val config: StateFlow<CcuConfig> = app.settings.config
	val certificate: StateFlow<String?> = app.settings.certificate

	/** Changes whenever a manual order was saved. */
	val orderChanges: StateFlow<Int> = orderVersion.asStateFlow()

	/** Uses the stored structure if there is one, so a normal app start does not burden the CCU. */
	fun start() {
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

	/** Refreshes the given datapoints until cancelled. Slows down while the CCU does not answer. */
	suspend fun poll(datapoints: List<Datapoint>) {
		val ids = datapoints.map { it.id }.distinct()
		if (ids.isEmpty()) return
		var failures = 0
		while (true) {
			try {
				val fresh = app.client.values(ids)
				_state.update { it.copy(values = it.values + fresh, error = null, updatedAt = LocalTime.now()) }
				failures = 0
			} catch (e: CcuException) {
				_state.update { it.copy(error = e.error) }
				failures++
			}
			val interval = config.value.refreshSeconds * 1000L
			delay((interval shl failures.coerceAtMost(4)).coerceAtMost(maxOf(interval, MAX_BACKOFF_MS)))
		}
	}

	fun sortedChannels(inventory: Inventory, categoryId: Int): List<Channel> {
		val position = app.settings.order(categoryId).withIndex().associate { (index, id) -> id to index }
		return inventory.channelsOf(categoryId)
			.sortedWith(compareBy<Channel> { position[it.id] ?: Int.MAX_VALUE }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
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
