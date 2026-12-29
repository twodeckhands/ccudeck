package io.github.twodeckhands.ccudeck.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.twodeckhands.ccudeck.DeckState
import io.github.twodeckhands.ccudeck.R

enum class Tab(val route: String, @param:DrawableRes val icon: Int, @param:StringRes val label: Int, @param:StringRes val title: Int = label) {
	Categories("categories", R.drawable.ic_category, R.string.categories),
	Variables("variables", R.drawable.ic_data_object, R.string.variables, R.string.system_variables),
	Programs("programs", R.drawable.ic_play_circle, R.string.programs),
	Diagrams("diagrams", R.drawable.ic_show_chart, R.string.diagrams),
	// At the end, where the badge has nothing next to it.
	Messages("messages", R.drawable.ic_notifications, R.string.messages),
}

@Composable
fun DeckBottomBar(current: Tab, messageCount: Int, onSelect: (Tab) -> Unit) = BoxWithConstraints {
	val labels = Tab.entries.map { stringResource(it.label) }
	val style = fittingStyle(labels, maxWidth / labels.size - 12.dp, MaterialTheme.typography.labelMedium)
	NavigationBar {
		for ((tab, label) in Tab.entries.zip(labels)) {
			NavigationBarItem(
				selected = tab == current,
				onClick = { if (tab != current) onSelect(tab) },
				icon = {
					BadgedBox({ if (tab == Tab.Messages && messageCount > 0) Badge { Text("$messageCount") } }) {
						Icon(painterResource(tab.icon), null)
					}
				},
				label = { Text(label, style = style, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) },
			)
		}
	}
}

/** The style in the largest size that lets each of the texts fit into one line of the given width. */
@Composable
private fun fittingStyle(texts: List<String>, width: Dp, style: TextStyle): TextStyle {
	val measurer = rememberTextMeasurer()
	val maxWidth = with(LocalDensity.current) { width.toPx() }
	return remember(texts, maxWidth, style, measurer) {
		val smaller = (0..12).map { style.copy(fontSize = style.fontSize * (1 - it * 0.04f), letterSpacing = 0.sp) }
		(listOf(style) + smaller).firstOrNull { size -> texts.all { measurer.measure(it, size, maxLines = 1).size.width <= maxWidth } } ?: smaller.last()
	}
}

/** The common frame of the pages that show one list from the CCU. With an [editor], its rows [ids] can be moved. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TabScreen(
	tab: Tab,
	state: DeckState,
	onTab: (Tab) -> Unit,
	onSettings: () -> Unit,
	editor: OrderEditor? = null,
	ids: List<Int> = emptyList(),
	group: (Int) -> Any = { Unit },
	snackbarHost: @Composable () -> Unit = {},
	actions: @Composable () -> Unit = {},
	content: LazyListScope.(ReorderState) -> Unit,
) = Scaffold(
	topBar = {
		TopAppBar(
			title = { Text(stringResource(tab.title)) },
			actions = {
				if (editor != null) OrderActions(editor, ids)
				if (editor?.isActive != true) {
					actions()
					IconAction(R.drawable.ic_settings, R.string.settings, onSettings)
				}
			},
		)
	},
	bottomBar = { DeckBottomBar(tab, state.messageCount, onTab) },
	snackbarHost = snackbarHost,
) { padding ->
	OrderedList(padding, editor, group) { reorder ->
		(state.commandError ?: state.error)?.let { item(key = "error") { ErrorCard(it) } }
		content(reorder)
	}
}

/** Normal entries first; internal ones follow under a heading of their own, if wanted. */
fun <T> LazyListScope.entriesWithInternal(
	all: List<T>,
	isInternal: (T) -> Boolean,
	key: (T) -> Int,
	reorder: ReorderState,
	@StringRes switchLabel: Int,
	@StringRes header: Int,
	showInternal: Boolean,
	onShowInternal: (Boolean) -> Unit,
	row: @Composable (entry: T, isDragged: Boolean) -> Unit,
) {
	fun rows(entries: List<T>) = items(entries, key) { entry ->
		Box(reorderable(reorder, key(entry))) { row(entry, key(entry) == reorder.draggedKey) }
	}
	val (internal, normal) = all.partition(isInternal)
	item(key = "internal") {
		ListItem(
			headlineContent = { Text(stringResource(switchLabel)) },
			supportingContent = {
				Text(if (internal.isEmpty()) stringResource(R.string.no_internal) else stringResource(R.string.internal_count, internal.size))
			},
			trailingContent = { Switch(showInternal, onShowInternal, enabled = internal.isNotEmpty()) },
		)
		HorizontalDivider()
	}
	rows(normal)
	if (showInternal && internal.isNotEmpty()) {
		item(key = "internal header") {
			Text(
				stringResource(header), Modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp),
				style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
			)
		}
		rows(internal)
	}
}
