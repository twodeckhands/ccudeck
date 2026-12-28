package app.ccudeck.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ccudeck.DeckViewModel
import app.ccudeck.R
import app.ccudeck.data.Program

@Composable
fun ProgramsScreen(viewModel: DeckViewModel, onTab: (Tab) -> Unit, onSettings: () -> Unit) {
	val state by viewModel.state.collectAsStateWithLifecycle()
	val showInternal by viewModel.showInternalPrograms.collectAsStateWithLifecycle()
	var openId by rememberSaveable { mutableStateOf<Int?>(null) }
	val snackbar = remember { SnackbarHostState() }
	val resources = LocalResources.current

	PollWhileVisible(viewModel, Unit) { viewModel.pollPrograms() }
	LaunchedEffect(viewModel) {
		viewModel.startedPrograms.collect { snackbar.showSnackbar(resources.getString(R.string.program_started, it)) }
	}

	TabScreen(Tab.Programs, state, onTab, onSettings, snackbarHost = { SnackbarHost(snackbar) }) {
		state.programs?.let { all ->
			entriesWithInternal(
				all, Program::isInternal, Program::id, R.string.show_internal, R.string.internal_header,
				showInternal, viewModel::setShowInternalPrograms,
			) { program ->
				ProgramRow(program, onOpen = { openId = program.id }, onRun = { viewModel.runProgram(program) })
			}
		}
	}
	state.programs?.firstOrNull { it.id == openId }?.let { program ->
		ProgramDialog(
			program,
			onRun = {
				viewModel.runProgram(program)
				openId = null
			},
			onActive = { viewModel.setProgramActive(program, it) },
			onDismiss = { openId = null },
		)
	}
}

@Composable
private fun ProgramRow(program: Program, onOpen: () -> Unit, onRun: () -> Unit) {
	ListItem(
		modifier = Modifier.clickable(onClick = onOpen),
		headlineContent = { Text(program.name) },
		supportingContent = {
			val parts = listOfNotNull(
				if (program.isActive) stringResource(R.string.automatic) else null,
				program.lastRunText(),
			)
			Text(parts.joinToString(" · "))
		},
		trailingContent = {
			FilledTonalIconButton(onRun) {
				Icon(painterResource(R.drawable.ic_play_arrow), stringResource(R.string.run_program, program.name))
			}
		},
	)
	HorizontalDivider()
}

@Composable
private fun ProgramDialog(program: Program, onRun: () -> Unit, onActive: (Boolean) -> Unit, onDismiss: () -> Unit) {
	AlertDialog(
		onDismissRequest = onDismiss,
		title = { Text(program.name) },
		text = {
			Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
				if (program.description.isNotBlank()) Text(program.description)
				Text(program.lastRunText())
				Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
					Column(Modifier.weight(1f)) {
						Text(stringResource(R.string.automatic), style = MaterialTheme.typography.titleSmall)
						Text(stringResource(R.string.automatic_hint), style = MaterialTheme.typography.bodySmall)
					}
					Switch(program.isActive, onActive, Modifier.padding(start = 12.dp))
				}
			}
		},
		confirmButton = { Button(onRun) { Text(stringResource(R.string.run)) } },
		dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.close)) } },
	)
}

@Composable
private fun Program.lastRunText(): String =
	lastRun?.let { stringResource(R.string.last_run, localTime(it)) } ?: stringResource(R.string.never_run)
