package io.github.twodeckhands.ccudeck.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.twodeckhands.ccudeck.DeckViewModel
import io.github.twodeckhands.ccudeck.R
import io.github.twodeckhands.ccudeck.data.Diagram
import java.time.ZoneId

private const val ORDER = "diagrams"

@Composable
fun DiagramsScreen(viewModel: DeckViewModel, onOpen: (Int) -> Unit, onTab: (Tab) -> Unit, onSettings: () -> Unit) {
	val state by viewModel.state.collectAsStateWithLifecycle()
	val orderChanges by viewModel.orderChanges.collectAsStateWithLifecycle()
	val sorted = remember(state.diagrams, orderChanges) { viewModel.inOrder(ORDER, state.diagrams, Diagram::id, Diagram::name) }
	val editor = rememberOrderEditor(viewModel, ORDER)

	TabScreen(Tab.Diagrams, state, onTab, onSettings, editor, sorted.map { it.id }) { reorder ->
		if (sorted.isEmpty() && !state.isLoadingInventory) {
			item(key = "empty") { Text(stringResource(R.string.no_diagrams), Modifier.padding(16.dp)) }
		}
		items(editor.arrange(sorted, Diagram::id), key = { it.id }) { diagram ->
			Box(reorderable(reorder, diagram.id)) {
				Column {
					ListItem(
						modifier = if (editor.isActive) Modifier else Modifier.clickable { onOpen(diagram.id) },
						tonalElevation = if (diagram.id == reorder.draggedKey) 8.dp else 0.dp,
						leadingContent = { Icon(painterResource(R.drawable.ic_show_chart), null, tint = MaterialTheme.colorScheme.primary) },
						headlineContent = { Text(diagram.name) },
						supportingContent = {
							val labels = diagram.sources.sortedBy { it.isTarget }.map { parameterName(it.parameter) }.distinct().joinToString()
							Text(listOf(diagram.description, labels).filter(String::isNotBlank).joinToString("\n"))
						},
						trailingContent = if (editor.isActive) { { DragHandle() } } else null,
					)
					HorizontalDivider()
				}
			}
		}
	}
}

@Composable
private fun parameterName(parameter: String) = parameterLabel(parameter)?.let { stringResource(it) } ?: parameter

/** All periods come from one request. [source] is highlighted at first. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagramScreen(viewModel: DeckViewModel, diagramId: Int, source: Int?, onBack: () -> Unit) {
	val state by viewModel.state.collectAsStateWithLifecycle()
	val diagram = state.diagrams.firstOrNull { it.id == diagramId } ?: return
	val recording = state.recordings[diagramId]
	var period by rememberSaveable { mutableStateOf(Period.Day) }
	var back by rememberSaveable { mutableIntStateOf(0) }
	var highlighted by rememberSaveable { mutableStateOf(source) }
	// What is shown instead of a whole period.
	var zoomed by rememberSaveable { mutableStateOf<Section?>(null) }
	// The part of the values shown, by panel; those that show all of them are missing.
	var zoomedValues by rememberSaveable { mutableStateOf(emptyMap<Int, Section>()) }
	val cursor = remember(period, back) { mutableStateOf<Long?>(null) }
	LaunchedEffect(diagramId) { viewModel.loadRecording(diagramId) }

	Scaffold(
		topBar = {
			TopAppBar(
				title = { Text(diagram.name) },
				navigationIcon = { IconAction(R.drawable.ic_arrow_back, R.string.back, onBack) },
				actions = {
					IconAction(R.drawable.ic_refresh, R.string.refresh, { viewModel.loadRecording(diagramId, refresh = true) }, !state.isLoadingRecording)
				},
			)
		},
	) { padding ->
		Column(Modifier.padding(padding).verticalScroll(rememberScrollState())) {
			Box(Modifier.fillMaxWidth().height(4.dp)) { if (state.isLoadingRecording) LinearProgressIndicator(Modifier.fillMaxWidth()) }
			state.commandError?.let { ErrorCard(it) }
			if (recording == null) return@Column
			val whole = remember(diagram, recording, period, back) { timeWindow(diagram, recording, period, back, ZoneId.systemDefault()) }
			val window = zoomed ?: whole
			val data = remember(diagram, recording, window) { chartData(diagram, recording, window, ZoneId.systemDefault()) }
			// Not a local function: Compose would go on using the first one, with its old values.
			val move = { focus: Float, shift: Float, zoom: Float ->
				zoomed = (zoomed ?: whole).moved(focus, shift, zoom, recording)
				cursor.value = null
			}
			val moveValues = { index: Int, focus: Float, shift: Float, zoom: Float ->
				val section = data.panels[index].moved(zoomedValues[index], highlighted, focus, shift, zoom)
				zoomedValues = if (section == null) zoomedValues - index else zoomedValues + (index to section)
			}
			Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
				for (choice in Period.entries) {
					FilterChip(period == choice && zoomed == null, {
						period = choice
						back = 0
						zoomed = null
						zoomedValues = emptyMap()
					}, { Text(stringResource(choice.label)) })
				}
			}
			TimeRow(data) { step -> if (zoomed == null) back -= step else move(0f, -step.toFloat(), 1f) }
			// The previous values stay visible while new ones are on their way.
			if (data.isEmpty && zoomed == null) Text(stringResource(R.string.no_data), Modifier.padding(16.dp))
			else Column(Modifier.alpha(if (state.isLoadingRecording) 0.5f else 1f)) {
				ChartPanels(diagram.name, data, isCurrent = back == 0 && zoomed == null, highlighted, cursor, zoomed != null, zoomedValues, move, moveValues) {
					highlighted = if (highlighted == it) null else it
				}
			}
			Hint(stringResource(R.string.chart_hint), Modifier.padding(16.dp))
		}
	}
}

/** Shows which time the diagram covers and moves through the past, by -1 or 1 times that time. */
@Composable
private fun TimeRow(data: ChartData, onStep: (Int) -> Unit) =
	Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
		IconAction(R.drawable.ic_chevron_left, R.string.earlier, { onStep(-1) }, enabled = data.hasEarlier)
		Text(
			rangeText(data, LocalConfiguration.current.locales[0]),
			Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
		)
		IconAction(R.drawable.ic_chevron_right, R.string.later, { onStep(1) }, enabled = data.hasLater)
	}

@Composable
private fun ChartPanels(
	name: String, data: ChartData, isCurrent: Boolean, highlighted: Int?, cursorState: MutableState<Long?>,
	isTimeZoomed: Boolean, zoomedValues: Map<Int, Section>,
	onMoveTime: (Float, Float, Float) -> Unit, onMoveValues: (Int, Float, Float, Float) -> Unit, onHighlight: (Int) -> Unit,
) {
	val locale = LocalConfiguration.current.locales[0]
	val cursor = cursorState.value
	val scales = data.panels.mapIndexed { index, panel -> zoomedValues[index]?.let(Scale::within) ?: panel.scale(highlighted) }
	data.panels.forEachIndexed { index, panel ->
		val parameters = panel.plots.map { it.source.parameter }.distinct()
		val title = parameterName((panel.plots.firstOrNull { !it.isTarget } ?: panel.plots.first()).source.parameter)
		Text(
			if (panel.plots.first().source.isFlag) stringResource(R.string.share_of_time, title)
			else listOf(title, panel.unit).filter(String::isNotEmpty).joinToString(" in "),
			Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall,
		)
		Box(Modifier.padding(horizontal = 12.dp)) {
			Chart(
				panel, data, scales, highlighted, cursorState, "$name, $title", if (data.panels.size == 1) 280.dp else 200.dp,
				isTimeZoomed, onMoveTime, onMoveValues = { focus, shift, zoom -> onMoveValues(index, focus, shift, zoom) },
			)
		}
		Text(
			when {
				cursor != null -> stringResource(R.string.values_at, cursorText(cursor, data, listOf(panel), locale))
				panel.isBars -> stringResource(R.string.total)
				isCurrent -> stringResource(R.string.latest_values)
				else -> stringResource(R.string.average_in_period)
			},
			Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
			style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
		)
		for (plot in panel.plots) {
			SourceRow(plot, panel, data, isCurrent, cursor, showParameter = parameters.size > 1, plot.index == highlighted) { onHighlight(plot.index) }
		}
	}
}

/** Key, name and values of one line; doubles as the diagram in numbers. */
@Composable
private fun SourceRow(
	plot: Plot, panel: Panel, data: ChartData, isCurrent: Boolean, cursor: Long?, showParameter: Boolean, isHighlighted: Boolean, onClick: () -> Unit,
) {
	val presenter = rememberPresenter()
	val digits = if (panel.unit in setOf("%", "lx", "W", "")) 0 else 1
	fun text(value: Double?) = value?.let { presenter.quantity(it, digits, panel.unit, minDigits = digits) } ?: "–"
	val value = when {
		plot.bars != null -> if (cursor == null) plot.total else plot.bars.firstOrNull { cursor >= it.start && cursor < it.end }?.amount
		cursor != null -> data.rowAt(cursor)?.let(plot.mean::get)?.takeUnless(Double::isNaN)
		else -> if (isCurrent) plot.latest else plot.average
	}
	val statistics = if (plot.bars != null || plot.isEmpty) null
	else stringResource(R.string.statistics, text(plot.minimum), text(plot.average), text(plot.maximum))
	val details = listOfNotNull(if (showParameter) parameterName(plot.source.parameter) else null, statistics).joinToString("\n")
	val style = plot.style()
	Row(
		Modifier.clickable(onClick = onClick).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
		verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
	) {
		Canvas(Modifier.width(24.dp).height(12.dp)) {
			if (plot.bars != null) drawCircle(style.color, 5.dp.toPx())
			else drawPath(Path().apply { moveTo(1.dp.toPx(), center.y); lineTo(size.width - 1.dp.toPx(), center.y) }, style.color, style = style.stroke(this, 3.dp))
		}
		Column(Modifier.weight(1f)) {
			Text(plot.source.shortName, style = MaterialTheme.typography.bodyLarge, fontWeight = if (isHighlighted) FontWeight.Bold else null)
			if (details.isNotEmpty()) Hint(details)
		}
		Text(
			if (plot.source.isFlag && isCurrent && cursor == null && value != null) stringResource(if (value > 0) R.string.yes else R.string.no) else text(value),
			style = MaterialTheme.typography.titleMedium,
		)
	}
}
