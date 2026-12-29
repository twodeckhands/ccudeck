package io.github.twodeckhands.ccudeck.ui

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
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
import androidx.compose.ui.platform.LocalUriHandler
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
import io.github.twodeckhands.ccudeck.BuildConfig
import io.github.twodeckhands.ccudeck.DeckViewModel
import io.github.twodeckhands.ccudeck.R
import io.github.twodeckhands.ccudeck.data.CcuConfig
import io.github.twodeckhands.ccudeck.data.Command
import io.github.twodeckhands.ccudeck.data.Control
import io.github.twodeckhands.ccudeck.data.Diagram
import io.github.twodeckhands.ccudeck.data.DpValue
import io.github.twodeckhands.ccudeck.data.displayNames
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoriesScreen(viewModel: DeckViewModel, onOpen: (Int) -> Unit, onTab: (Tab) -> Unit, onSettings: () -> Unit) {
	val config by viewModel.config.collectAsStateWithLifecycle()
	val state by viewModel.state.collectAsStateWithLifecycle()
	val isDemo by viewModel.isDemo.collectAsStateWithLifecycle()
	if (state.inventory != null) PollWhileVisible(viewModel, Unit) { viewModel.pollMessageCount() }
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
		bottomBar = { DeckBottomBar(Tab.Categories, state.messageCount, onTab) },
	) { padding ->
		val inventory = state.inventory
		when {
			state.isLoadingInventory -> Centered(padding) {
				CircularProgressIndicator()
				Text(stringResource(R.string.loading_structure), textAlign = TextAlign.Center)
			}
			else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
				if (isDemo) item(key = "demo") { DemoCard(isDemo = true, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), viewModel::setDemo) }
				else if (config.host.isBlank()) {
					item { Button(onSettings, Modifier.fillMaxWidth().padding(16.dp)) { Text(stringResource(R.string.set_up)) } }
				}
				state.error?.let { item { ErrorCard(it, onRetry = if (inventory == null) viewModel::reloadInventory else null) } }
				if (inventory != null && inventory.categories.isEmpty()) {
					item { Text(stringResource(R.string.no_categories), Modifier.padding(16.dp)) }
				}
				items(inventory?.categories.orEmpty(), key = { it.id }) { category ->
					ListItem(
						headlineContent = { Text(ccuText(category.name), style = MaterialTheme.typography.titleMedium) },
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
	val sorted = remember(inventory, categoryId, orderChanges) {
		viewModel.inOrder("$categoryId", inventory.channelsOf(categoryId), { it.id }, { it.name })
	}
	val editor = rememberOrderEditor(viewModel, "$categoryId")
	val channels = editor.arrange(sorted) { it.id }
	val closedWhenVertical by viewModel.closedWhenVertical.collectAsStateWithLifecycle()
	val presenter = rememberPresenter(closedWhenVertical)
	val names = remember(sorted) { displayNames(sorted) }
	val controls = remember(sorted) { sorted.associate { it.id to Control.of(it) } }

	val polled = remember(sorted) { sorted.flatMap { it.listIds } }
	// Changing values would move the rows under the finger.
	if (!editor.isActive) PollWhileVisible(viewModel, polled) { viewModel.pollValues(polled) }

	Scaffold(
		topBar = {
			TopAppBar(
				title = {
					Column {
						Text(ccuText(category.name))
						state.updatedAt?.let {
							val time = it.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM))
							Text(stringResource(R.string.last_update, time), style = MaterialTheme.typography.bodySmall)
						}
					}
				},
				navigationIcon = { IconAction(R.drawable.ic_arrow_back, R.string.back, onBack) },
				actions = { OrderActions(editor, sorted.map { it.id }) },
			)
		},
	) { padding ->
		OrderedList(padding, editor) { reorder ->
			(state.commandError ?: state.error)?.let { item(key = "error") { ErrorCard(it) } }
			if (channels.isEmpty()) item(key = "empty") { Text(stringResource(R.string.empty_category), Modifier.padding(16.dp)) }
			items(channels, key = { it.id }) { channel ->
				Box(reorderable(reorder, channel.id)) {
					ChannelRow(
						name = names[channel.id] ?: channel.name,
						view = presenter.present(channel, state.values),
						control = controls[channel.id],
						values = state.values,
						onCommand = viewModel::send,
						isReordering = editor.isActive,
						isDragged = channel.id == reorder.draggedKey,
						onOpen = { onOpen(channel.id) },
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
	isReordering: Boolean,
	isDragged: Boolean,
	onOpen: () -> Unit,
) {
	val isKnown = view.primary != ChannelPresenter.NONE
	val hasLevel = !isReordering && isKnown && (control is Control.Dimmer || control is Control.Cover)
	var preview by remember { mutableStateOf<Float?>(null) }
	val icon = @Composable { Icon(painterResource(view.icon), null, tint = view.tone.color()) }
	val details = view.details.map { it.resolve() }.joinToString(" · ")
	val state = @Composable {
		Column(Modifier.widthIn(max = 160.dp), horizontalAlignment = Alignment.End) {
			Text(
				view.primaryText(preview),
				color = view.tone.color(),
				style = MaterialTheme.typography.titleMedium,
				fontWeight = if (view.tone == Tone.Neutral) FontWeight.Normal else FontWeight.Bold,
				textAlign = TextAlign.End,
			)
			view.secondary?.let { Text(it.resolve(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
		}
	}
	Column {
		if (hasLevel) {
			// Like a ListItem, but without its minimum height, which would push the slider away from the name.
			Row(
				Modifier.clickable(onClick = onOpen).fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp),
				horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
			) {
				icon()
				Column(Modifier.weight(1f)) {
					Text(name, style = MaterialTheme.typography.bodyLarge)
					if (details.isNotEmpty()) Hint(details)
				}
				state()
			}
			LevelControl(control, values, Modifier.padding(horizontal = 8.dp).padding(bottom = 2.dp), onPreview = { preview = it }, onCommand = onCommand)
		} else {
			ListItem(
				modifier = if (isReordering) Modifier else Modifier.clickable(onClick = onOpen),
				tonalElevation = if (isDragged) 8.dp else 0.dp,
				leadingContent = icon,
				headlineContent = { Text(name) },
				supportingContent = if (details.isEmpty()) null else { { Text(details) } },
				trailingContent = {
					if (isReordering) DragHandle()
					else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
						state()
						if (control is Control.Toggle && isKnown) ToggleSwitch(control, values, onCommand)
					}
				},
			)
		}
		HorizontalDivider()
	}
}

/** Every value of a channel under its technical name: useful for devices the app does not know yet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChannelScreen(viewModel: DeckViewModel, channelId: Int, onDiagram: (Diagram, source: Int) -> Unit, onBack: () -> Unit) {
	val state by viewModel.state.collectAsStateWithLifecycle()
	val channel = state.inventory?.channels?.get(channelId) ?: return
	val readable = remember(channel) { channel.datapoints.filter { it.isReadable } }
	val control = remember(channel) { Control.of(channel) }
	val closedWhenVertical by viewModel.closedWhenVertical.collectAsStateWithLifecycle()
	val presenter = rememberPresenter(closedWhenVertical)
	val diagrams = remember(channel, state.diagrams) {
		state.diagrams.map { it to it.sources.indexOfFirst { source -> source.address == channel.address } }.filter { it.second >= 0 }
	}
	PollWhileVisible(viewModel, channel) { viewModel.pollValues(readable.map { it.id } + listOfNotNull(channel.unreachId)) }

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
			if (channel.isTiltSensor) item {
				TiltCard(presenter.present(channel, state.values), channelId in closedWhenVertical) { viewModel.setClosedWhenVertical(channelId, it) }
			}
			items(diagrams, key = { "diagram ${it.first.id}" }) { (diagram, source) ->
				ListItem(
					modifier = Modifier.clickable { onDiagram(diagram, source) },
					leadingContent = { Icon(painterResource(R.drawable.ic_show_chart), null, tint = MaterialTheme.colorScheme.primary) },
					headlineContent = { Text(diagram.name) },
					supportingContent = { Text(stringResource(R.string.diagram)) },
				)
				HorizontalDivider()
			}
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

/** Which position means closed depends on how the door moves, so only the user can tell. */
@Composable
private fun TiltCard(view: ChannelView, closedWhenVertical: Boolean, onChange: (Boolean) -> Unit) {
	Card(Modifier.fillMaxWidth().padding(16.dp)) {
		Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
			Text(view.primary.resolve(), style = MaterialTheme.typography.headlineMedium, color = view.tone.color())
			Text(stringResource(R.string.closed_when))
			Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
				for ((vertical, label) in listOf(false to R.string.horizontal, true to R.string.vertical)) {
					FilterChip(closedWhenVertical == vertical, { onChange(vertical) }, { Text(stringResource(label)) })
				}
			}
			Hint(stringResource(R.string.closed_when_hint))
		}
	}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: DeckViewModel, onBack: () -> Unit) {
	val config by viewModel.config.collectAsStateWithLifecycle()
	val certificate by viewModel.certificate.collectAsStateWithLifecycle()
	val isDemo by viewModel.isDemo.collectAsStateWithLifecycle()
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
			val isNew = config.host.isBlank()
			if (isDemo || isNew) DemoCard(isDemo) { on ->
				viewModel.setDemo(on)
				if (on) onBack()
			}
			if (!isDemo) {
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
			}
			Column {
				Text(stringResource(R.string.refresh_interval, refresh))
				Slider(refresh.toFloat(), { refresh = (it / 5).toInt() * 5 }, valueRange = 5f..60f, steps = 10)
				Hint(stringResource(R.string.refresh_hint))
			}
			if (Build.VERSION.SDK_INT >= 33) LanguageChoice()
			certificate?.takeUnless { isDemo }?.let {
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
				enabled = host.isNotBlank() || isDemo,
			) { Text(stringResource(R.string.save)) }
			if (!isDemo && !isNew) Disconnect(config.host) {
				viewModel.disconnect()
				host = ""
				encrypted = false
				username = ""
				password = ""
			}
			About()
		}
	}
}

@Composable
private fun Disconnect(host: String, onConfirm: () -> Unit) {
	var isAsking by rememberSaveable { mutableStateOf(false) }
	val colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
	TextButton({ isAsking = true }, Modifier.fillMaxWidth(), colors = colors) { Text(stringResource(R.string.disconnect)) }
	if (isAsking) AlertDialog(
		onDismissRequest = { isAsking = false },
		title = { Text(stringResource(R.string.disconnect_question, host)) },
		text = { Text(stringResource(R.string.disconnect_hint)) },
		confirmButton = {
			TextButton({
				isAsking = false
				onConfirm()
			}, colors = colors) { Text(stringResource(R.string.disconnect_confirm)) }
		},
		dismissButton = { TextButton({ isAsking = false }) { Text(stringResource(R.string.cancel)) } },
	)
}

@Composable
private fun DemoCard(isDemo: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) = Card(modifier.fillMaxWidth()) {
	Column(Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 4.dp)) {
		Text(stringResource(if (isDemo) R.string.demo_on else R.string.demo_offer))
		TextButton({ onChange(!isDemo) }, Modifier.align(Alignment.End)) { Text(stringResource(if (isDemo) R.string.demo_end else R.string.demo_start)) }
	}
}

@Composable
private fun About() = Column {
	val browser = LocalUriHandler.current
	Text(stringResource(R.string.about, BuildConfig.VERSION_NAME))
	Hint(stringResource(R.string.about_hint))
	for ((label, path) in listOf(R.string.source_code to "", R.string.privacy to "/blob/main/PRIVACY.md", R.string.licence to "/blob/main/LICENSE")) {
		// There may be no browser on the device.
		TextButton({ runCatching { browser.openUri("https://github.com/twodeckhands/ccudeck$path") } }) { Text(stringResource(label)) }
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
