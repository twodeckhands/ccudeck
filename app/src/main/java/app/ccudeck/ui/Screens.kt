package app.ccudeck.ui

import android.app.LocaleManager
import android.os.Build
import android.os.LocaleList
import androidx.annotation.RequiresApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.ccudeck.DeckViewModel
import app.ccudeck.R
import app.ccudeck.data.CcuConfig
import app.ccudeck.data.Command
import app.ccudeck.data.Control
import app.ccudeck.data.DpValue
import app.ccudeck.data.displayNames
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoriesScreen(viewModel: DeckViewModel, onOpen: (Int) -> Unit, onTab: (Tab) -> Unit, onSettings: () -> Unit) {
	val config by viewModel.config.collectAsStateWithLifecycle()
	val state by viewModel.state.collectAsStateWithLifecycle()
	Scaffold(
		topBar = {
			TopAppBar(
				title = { Text(stringResource(R.string.categories)) },
				actions = {
					IconAction(R.drawable.ic_refresh, R.string.reload_structure, viewModel::reloadInventory, !state.isLoadingInventory)
					IconAction(R.drawable.ic_settings, R.string.settings, onSettings)
				},
			)
		},
		bottomBar = { DeckBottomBar(Tab.Categories, onTab) },
	) { padding ->
		val inventory = state.inventory
		when {
			state.isLoadingInventory -> Centered(padding) {
				CircularProgressIndicator()
				Text(stringResource(R.string.loading_structure), textAlign = TextAlign.Center)
			}
			else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
				if (config.host.isBlank()) {
					item { Button(onSettings, Modifier.fillMaxWidth().padding(16.dp)) { Text(stringResource(R.string.set_up)) } }
				}
				state.error?.let { item { ErrorCard(it, onRetry = viewModel::reloadInventory) } }
				if (inventory != null && inventory.categories.isEmpty()) {
					item { Text(stringResource(R.string.no_categories), Modifier.padding(16.dp)) }
				}
				items(inventory?.categories.orEmpty(), key = { it.id }) { category ->
					ListItem(
						headlineContent = { Text(categoryName(category.name), style = MaterialTheme.typography.titleMedium) },
						supportingContent = {
							Text(pluralStringResource(R.plurals.channel_count, category.channelIds.size, category.channelIds.size))
						},
						leadingContent = { Icon(painterResource(R.drawable.ic_category), null, tint = MaterialTheme.colorScheme.primary) },
						modifier = Modifier.clickable { onOpen(category.id) },
					)
					HorizontalDivider()
				}
			}
		}
	}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryScreen(viewModel: DeckViewModel, categoryId: Int, onOpen: (Int) -> Unit, onBack: () -> Unit) {
	val state by viewModel.state.collectAsStateWithLifecycle()
	val orderChanges by viewModel.orderChanges.collectAsStateWithLifecycle()
	val inventory = state.inventory ?: return
	val category = inventory.categories.firstOrNull { it.id == categoryId } ?: return
	val sorted = remember(inventory, categoryId, orderChanges) { viewModel.sortedChannels(inventory, categoryId) }
	var channels by remember(sorted) { mutableStateOf(sorted) }
	var isReordering by rememberSaveable { mutableStateOf(false) }
	val presenter = rememberPresenter()
	val names = remember(sorted) { displayNames(sorted) }
	val controls = remember(sorted) { sorted.associate { it.id to Control.of(it) } }

	val polled = remember(sorted) { sorted.flatMap { it.listDatapoints } }
	// Changing values would move the rows under the finger.
	if (!isReordering) PollWhileVisible(viewModel, polled) { viewModel.pollValues(polled) }

	Scaffold(
		topBar = {
			TopAppBar(
				title = {
					Column {
						Text(categoryName(category.name))
						state.updatedAt?.let {
							val time = it.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM))
							Text(stringResource(R.string.last_update, time), style = MaterialTheme.typography.bodySmall)
						}
					}
				},
				navigationIcon = { IconAction(R.drawable.ic_arrow_back, R.string.back, onBack) },
				actions = {
					if (isReordering) {
						IconAction(R.drawable.ic_sort_by_alpha, R.string.sort_by_name, {
							viewModel.saveOrder(categoryId, emptyList())
							isReordering = false
						})
						IconAction(R.drawable.ic_check, R.string.reorder_done, {
							if (channels != sorted) viewModel.saveOrder(categoryId, channels.map { it.id })
							isReordering = false
						})
					} else {
						IconAction(R.drawable.ic_swap_vert, R.string.reorder, { isReordering = true })
					}
				},
			)
		},
	) { padding ->
		// The padding keeps the self-scrolling zone clear of the system's swipe-home area, which would steal the finger.
		val listState = rememberLazyListState()
		val reorderState = rememberReorderableLazyListState(listState, scrollThresholdPadding = padding) { from, to ->
			// Look items up by key: the list may also contain an error card.
			val fromIndex = channels.indexOfFirst { it.id == from.key }
			val toIndex = channels.indexOfFirst { it.id == to.key }
			if (fromIndex >= 0 && toIndex >= 0) channels = channels.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
		}
		LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = padding) {
			(state.commandError ?: state.error)?.let { item(key = "error") { ErrorCard(it) } }
			if (channels.isEmpty()) item(key = "empty") { Text(stringResource(R.string.empty_category), Modifier.padding(16.dp)) }
			items(channels, key = { it.id }) { channel ->
				ReorderableItem(reorderState, key = channel.id) { isDragging ->
					ChannelRow(
						name = names[channel.id] ?: channel.name,
						view = presenter.present(channel, state.values),
						control = controls[channel.id],
						values = state.values,
						onCommand = viewModel::send,
						elevated = isDragging,
						modifier = if (isReordering) Modifier else Modifier.clickable { onOpen(channel.id) },
						handle = if (!isReordering) null else {
							{ Icon(painterResource(R.drawable.ic_drag_handle), stringResource(R.string.drag_handle), Modifier.draggableHandle().padding(12.dp)) }
						},
					)
				}
			}
		}
	}
}

@Composable
private fun ChannelRow(
	name: String,
	view: ChannelView,
	control: Control?,
	values: Map<Int, DpValue>,
	onCommand: (Command) -> Unit,
	elevated: Boolean,
	modifier: Modifier,
	handle: (@Composable () -> Unit)?,
) {
	val isKnown = view.primary != ChannelPresenter.NONE
	var preview by remember { mutableStateOf<Float?>(null) }
	Column {
		ListItem(
			modifier = modifier,
			tonalElevation = if (elevated) 8.dp else 0.dp,
			leadingContent = { Icon(painterResource(view.icon), null, tint = view.tone.color()) },
			headlineContent = { Text(name) },
			supportingContent = if (view.details.isEmpty()) null else {
				{ Text(view.details.map { it.resolve() }.joinToString(" · ")) }
			},
			trailingContent = handle ?: {
				Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
					Text(
						view.primaryText(preview),
						Modifier.widthIn(max = 160.dp),
						color = view.tone.color(),
						style = MaterialTheme.typography.titleMedium,
						fontWeight = if (view.tone == Tone.Neutral) FontWeight.Normal else FontWeight.Bold,
						textAlign = TextAlign.End,
					)
					if (control is Control.Toggle && isKnown) ToggleSwitch(control, values, onCommand)
				}
			},
		)
		if (handle == null && isKnown && (control is Control.Dimmer || control is Control.Cover)) {
			LevelControl(control, values, Modifier.padding(start = 8.dp, end = 8.dp, bottom = 4.dp), onPreview = { preview = it }, onCommand = onCommand)
		}
		HorizontalDivider()
	}
}

/** Every value of a channel under its technical name: useful for devices the app does not know yet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChannelScreen(viewModel: DeckViewModel, channelId: Int, onBack: () -> Unit) {
	val state by viewModel.state.collectAsStateWithLifecycle()
	val channel = state.inventory?.channels?.get(channelId) ?: return
	val readable = remember(channel) { channel.datapoints.filter { it.isReadable } }
	val control = remember(channel) { Control.of(channel) }
	val presenter = rememberPresenter()
	PollWhileVisible(viewModel, readable) { viewModel.pollValues(readable) }

	Scaffold(
		topBar = {
			TopAppBar(
				title = {
					Column {
						Text(channel.name)
						Text(stringResource(R.string.device_info, channel.deviceType, channel.type), style = MaterialTheme.typography.bodySmall)
					}
				},
				navigationIcon = { IconAction(R.drawable.ic_arrow_back, R.string.back, onBack) },
			)
		},
	) { padding ->
		LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
			(state.commandError ?: state.error)?.let { item { ErrorCard(it) } }
			if (control != null) item { ControlCard(control, presenter.present(channel, state.values), state.values, viewModel::send) }
			items(readable, key = { it.id }) { dp ->
				val value = state.values[dp.id]
				ListItem(
					headlineContent = { Text(dp.name) },
					supportingContent = {
						Text(
							if (value?.wasReceived == true) stringResource(R.string.value_time, localTime(value.timestamp))
							else stringResource(R.string.never_received),
						)
					},
					trailingContent = { Text(presenter.format(dp, value).resolve(), style = MaterialTheme.typography.titleMedium) },
				)
				HorizontalDivider()
			}
		}
	}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: DeckViewModel, onBack: () -> Unit) {
	val config by viewModel.config.collectAsStateWithLifecycle()
	val certificate by viewModel.certificate.collectAsStateWithLifecycle()
	var host by rememberSaveable { mutableStateOf(config.host) }
	var encrypted by rememberSaveable { mutableStateOf(config.encrypted) }
	var username by rememberSaveable { mutableStateOf(config.username) }
	// Deliberately not saveable: the password must not end up in the saved instance state.
	var password by remember { mutableStateOf(config.password) }
	var refresh by rememberSaveable { mutableIntStateOf(config.refreshSeconds) }

	Scaffold(
		topBar = {
			TopAppBar(
				title = { Text(stringResource(R.string.settings)) },
				navigationIcon = { IconAction(R.drawable.ic_arrow_back, R.string.back, onBack) },
			)
		},
	) { padding ->
		Column(
			Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
			verticalArrangement = Arrangement.spacedBy(16.dp),
		) {
			OutlinedTextField(
				host, { host = it }, Modifier.fillMaxWidth(),
				label = { Text(stringResource(R.string.host)) }, singleLine = true,
				placeholder = { Text(CcuConfig.EXAMPLE_HOST) },
				keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
			)
			Row(verticalAlignment = Alignment.CenterVertically) {
				Column(Modifier.weight(1f)) {
					Text(stringResource(R.string.encrypted))
					Hint(stringResource(R.string.encrypted_hint))
				}
				Switch(encrypted || username.isNotBlank(), { encrypted = it }, enabled = username.isBlank())
			}
			OutlinedTextField(
				username, { username = it }, Modifier.fillMaxWidth(),
				label = { Text(stringResource(R.string.username)) }, singleLine = true,
				supportingText = { Text(stringResource(R.string.username_hint)) },
				keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
			)
			OutlinedTextField(
				password, { password = it }, Modifier.fillMaxWidth(), enabled = username.isNotBlank(),
				label = { Text(stringResource(R.string.password)) }, singleLine = true,
				visualTransformation = PasswordVisualTransformation(),
				keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
			)
			Column {
				Text(stringResource(R.string.refresh_interval, refresh))
				Slider(refresh.toFloat(), { refresh = (it / 5).toInt() * 5 }, valueRange = 5f..60f, steps = 10)
				Hint(stringResource(R.string.refresh_hint))
			}
			if (Build.VERSION.SDK_INT >= 33) LanguageChoice()
			certificate?.let {
				Column {
					Text(stringResource(R.string.certificate))
					Hint(it)
					TextButton(viewModel::resetCertificate) { Text(stringResource(R.string.certificate_reset)) }
				}
			}
			Button(
				onClick = {
					val user = username.trim()
					viewModel.saveConfig(config.copy(
						host = host.trim(), encrypted = encrypted, username = user,
						password = if (user.isEmpty()) "" else password, refreshSeconds = refresh,
					))
					onBack()
				},
				modifier = Modifier.fillMaxWidth(),
				enabled = host.isNotBlank(),
			) { Text(stringResource(R.string.save)) }
		}
	}
}

/** Uses Android's own per-app language, so it stays in step with the system settings. */
@RequiresApi(33)
@Composable
private fun LanguageChoice() {
	val manager = LocalContext.current.getSystemService(LocaleManager::class.java)
	val current = manager.applicationLocales.takeUnless { it.isEmpty }?.get(0)?.language
	Column {
		Text(stringResource(R.string.language))
		Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
			for ((tag, label) in listOf(null to stringResource(R.string.language_system), "de" to "Deutsch", "en" to "English")) {
				FilterChip(
					selected = current == tag,
					onClick = { manager.applicationLocales = LocaleList.forLanguageTags(tag.orEmpty()) },
					label = { Text(label) },
				)
			}
		}
	}
}

@Composable
private fun Hint(text: String) =
	Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Centered(padding: PaddingValues, content: @Composable () -> Unit) {
	Box(Modifier.fillMaxSize().padding(padding).padding(32.dp), contentAlignment = Alignment.Center) {
		Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) { content() }
	}
}

/** Polls only while the screen is really in front of the user. */
@Composable
fun PollWhileVisible(viewModel: DeckViewModel, key: Any, poll: suspend () -> Unit) {
	val lifecycle = LocalLifecycleOwner.current.lifecycle
	LaunchedEffect(viewModel, key, lifecycle) {
		lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { poll() }
	}
}
