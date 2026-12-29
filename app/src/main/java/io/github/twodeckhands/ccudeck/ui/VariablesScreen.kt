package io.github.twodeckhands.ccudeck.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.twodeckhands.ccudeck.DeckViewModel
import io.github.twodeckhands.ccudeck.R
import io.github.twodeckhands.ccudeck.data.RegaValue
import io.github.twodeckhands.ccudeck.data.Variable
import io.github.twodeckhands.ccudeck.data.VariableKind
import java.text.NumberFormat
import java.util.Locale

private const val ORDER = "variables"

@Composable
fun VariablesScreen(viewModel: DeckViewModel, onTab: (Tab) -> Unit, onSettings: () -> Unit) {
	val state by viewModel.state.collectAsStateWithLifecycle()
	val showInternal by viewModel.showInternalVariables.collectAsStateWithLifecycle()
	var openId by rememberSaveable { mutableStateOf<Int?>(null) }
	val orderChanges by viewModel.orderChanges.collectAsStateWithLifecycle()
	val sorted = remember(state.variables, orderChanges) { state.variables?.let { viewModel.inOrder(ORDER, it, Variable::id, Variable::name) } }
	val internalIds = remember(sorted) { sorted.orEmpty().filter { it.isInternal }.map { it.id }.toSet() }
	val editor = rememberOrderEditor(viewModel, ORDER)
	if (!editor.isActive) PollWhileVisible(viewModel, Unit) { viewModel.pollVariables() }

	TabScreen(
		Tab.Variables, state, onTab, onSettings, editor, sorted.orEmpty().map { it.id }, group = { it in internalIds },
	) { reorder ->
		sorted?.let { all ->
			entriesWithInternal(
				editor.arrange(all, Variable::id), Variable::isInternal, Variable::id, reorder, R.string.show_internal_variables, R.string.internal_variables_header,
				showInternal, viewModel::setShowInternalVariables,
			) { variable, isDragged ->
				VariableRow(variable, editor.isActive, isDragged, onOpen = { openId = variable.id }, onSet = { viewModel.setVariable(variable, it) })
			}
		}
	}

	state.variables?.firstOrNull { it.id == openId }?.let { variable ->
		VariableDialog(
			variable,
			onSet = {
				viewModel.setVariable(variable, it)
				openId = null
			},
			onDismiss = { openId = null },
		)
	}
}

@Composable
private fun VariableRow(variable: Variable, isReordering: Boolean, isDragged: Boolean, onOpen: () -> Unit, onSet: (RegaValue) -> Unit) {
	val isText = variable.kind == VariableKind.Text
	val isOn = variable.kind != VariableKind.Choice && variable.selected == 1
	val tone = if (!isOn) Tone.Neutral else if (variable.kind == VariableKind.Alarm) Tone.Alert else Tone.Active
	ListItem(
		modifier = if (isReordering) Modifier else Modifier.clickable(onClick = onOpen),
		tonalElevation = if (isDragged) 8.dp else 0.dp,
		headlineContent = { Text(ccuText(variable.name)) },
		supportingContent = {
			Column {
				if (isText && variable.raw.isNotBlank()) {
					Text(variable.raw, color = MaterialTheme.colorScheme.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
				}
				if (variable.hasDescription) Text(ccuText(variable.description))
				Text(variable.changedText())
			}
		},
		trailingContent = if (isText && !isReordering) null else {
			{
				if (isReordering) DragHandle()
				else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
					Text(
						variable.valueText(), Modifier.widthIn(max = 160.dp),
						color = tone.color(), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.End,
					)
					if (variable.kind == VariableKind.Logic && variable.isEditable) Switch(isOn, { onSet(RegaValue.Flag(it)) })
				}
			}
		},
	)
	HorizontalDivider()
}

@Composable
private fun VariableDialog(variable: Variable, onSet: (RegaValue) -> Unit, onDismiss: () -> Unit) {
	val locale = LocalConfiguration.current.locales[0]
	val isNumber = variable.kind == VariableKind.Number
	val isTyped = variable.isEditable && (isNumber || variable.kind == VariableKind.Text)
	// Kept while the list refreshes behind the dialog.
	var input by rememberSaveable(variable.id) { mutableStateOf(if (isNumber) plainNumber(variable.number ?: 0.0, locale) else variable.raw) }
	val typed = if (!isTyped) null else if (isNumber) variable.numberFrom(input) else variable.textFrom(input)
	AlertDialog(
		onDismissRequest = onDismiss,
		title = { Text(ccuText(variable.name)) },
		text = {
			Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
				if (variable.hasDescription) Text(ccuText(variable.description))
				Text(variable.changedText())
				when {
					!variable.isEditable -> {
						if (variable.isCut) Text(variable.raw + "\u2026") else Text(variable.valueText(), style = MaterialTheme.typography.titleLarge)
						Hint(stringResource(if (variable.isCut) R.string.too_long else R.string.kept_by_ccu))
					}
					isTyped -> OutlinedTextField(
						input, { input = it }, Modifier.fillMaxWidth(),
						label = { Text(stringResource(R.string.value)) },
						singleLine = isNumber,
						isError = typed == null,
						suffix = if (variable.unit.isEmpty()) null else { { Text(variable.unit) } },
						supportingText = when {
							isNumber && variable.min != null && variable.max != null -> {
								{ Text(stringResource(R.string.range, plainNumber(variable.min, locale), plainNumber(variable.max, locale))) }
							}
							!isNumber && typed == null -> {
								{ Text(stringResource(R.string.unsupported_characters)) }
							}
							else -> null
						},
						// Some decimal keyboards have no minus sign.
						keyboardOptions = KeyboardOptions(
							keyboardType = if (isNumber && (variable.min ?: -1.0) >= 0) KeyboardType.Decimal else KeyboardType.Text,
						),
					)
					else -> Column {
						for (index in variable.options.indices) {
							Row(
								Modifier.fillMaxWidth().heightIn(min = 48.dp)
									.selectable(index == variable.selected, role = Role.RadioButton) { onSet(variable.valueFor(index)) },
								verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
							) {
								RadioButton(index == variable.selected, onClick = null)
								Text(variable.optionText(index))
							}
						}
					}
				}
			}
		},
		confirmButton = {
			if (isTyped) Button({ typed?.let(onSet) }, enabled = typed != null) { Text(stringResource(R.string.save)) }
			else TextButton(onDismiss) { Text(stringResource(R.string.close)) }
		},
		dismissButton = if (isTyped) { { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } } } else null,
	)
}

/** Many descriptions merely repeat the name. */
private val Variable.hasDescription get() = description.isNotBlank() && description != name

@Composable
private fun Variable.changedText(): String =
	changed?.let { stringResource(R.string.last_update, localTime(it)) } ?: stringResource(R.string.never_set)

@Composable
private fun Variable.valueText(): String = when (kind) {
	VariableKind.Text -> raw
	VariableKind.Number -> number?.let { rememberPresenter().quantity(it, 2, unit) } ?: "–"
	VariableKind.Choice, VariableKind.Logic, VariableKind.Alarm -> optionText(selected)
}

/** Names the CCU gives by default are shown as yes and no in the language of the app. */
@Composable
private fun Variable.optionText(index: Int): String {
	val name = options.getOrNull(index).orEmpty()
	return when {
		kind != VariableKind.Choice && (name.isBlank() || name in DEFAULT_NAMES) -> stringResource(if (index == 1) R.string.yes else R.string.no)
		name.isBlank() -> "$index"
		else -> ccuText(name)
	}
}

private val DEFAULT_NAMES = setOf("ist wahr", "ist falsch", "is true", "is false", "\${lblIsTrue}", "\${lblIsFalse}")

/** Without thousands separators, so that it can be edited. */
private fun plainNumber(value: Double, locale: Locale): String =
	NumberFormat.getNumberInstance(locale).apply {
		isGroupingUsed = false
		maximumFractionDigits = 6
	}.format(value)
