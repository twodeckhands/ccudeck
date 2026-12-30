package io.github.twodeckhands.ccudeck

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import io.github.twodeckhands.ccudeck.ui.CategoriesScreen
import io.github.twodeckhands.ccudeck.ui.CategoryScreen
import io.github.twodeckhands.ccudeck.ui.ChannelScreen
import io.github.twodeckhands.ccudeck.ui.DeckTheme
import io.github.twodeckhands.ccudeck.ui.DiagramScreen
import io.github.twodeckhands.ccudeck.ui.DiagramsScreen
import io.github.twodeckhands.ccudeck.ui.MessagesScreen
import io.github.twodeckhands.ccudeck.ui.ProgramsScreen
import io.github.twodeckhands.ccudeck.ui.SettingsScreen
import io.github.twodeckhands.ccudeck.ui.Tab
import io.github.twodeckhands.ccudeck.ui.VariablesScreen

class MainActivity : ComponentActivity() {
	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		enableEdgeToEdge()
		setContent {
			DeckTheme {
				Surface(Modifier.fillMaxSize()) {
					val viewModel: DeckViewModel = viewModel()
					val isDemo by viewModel.isDemo.collectAsStateWithLifecycle()
					val config by viewModel.config.collectAsStateWithLifecycle()
					val onDemo = { viewModel.setDemo(true) }
					LocalNetworkGate(isDemo, onDemo.takeIf { config.host.isBlank() }) { DeckNavigation(viewModel) }
				}
			}
		}
	}
}

@Composable
private fun DeckNavigation(viewModel: DeckViewModel) {
	val nav = rememberNavController()
	val idArgument = listOf(navArgument("id") { type = NavType.IntType })
	val openTab = { tab: Tab ->
		nav.navigate(tab.route) {
			popUpTo(Tab.Categories.route) { saveState = true }
			launchSingleTop = true
			restoreState = true
		}
	}
	// Single: a change of language or a rotation during the first setup must not open the page a second time.
	val openSettings = { nav.navigate("settings") { launchSingleTop = true } }
	NavHost(nav, startDestination = Tab.Categories.route) {
		composable(Tab.Categories.route) {
			CategoriesScreen(viewModel, onOpen = { nav.navigate("category/$it") }, onTab = openTab, onSettings = openSettings)
		}
		composable(Tab.Variables.route) { VariablesScreen(viewModel, openTab, openSettings) }
		composable(Tab.Programs.route) { ProgramsScreen(viewModel, openTab, openSettings) }
		composable(Tab.Messages.route) { MessagesScreen(viewModel, openTab, openSettings) }
		composable(Tab.Diagrams.route) {
			DiagramsScreen(viewModel, onOpen = { nav.navigate("diagram/$it") }, onTab = openTab, onSettings = openSettings)
		}
		composable("category/{id}", idArgument) { entry ->
			CategoryScreen(viewModel, entry.arguments!!.getInt("id"), onOpen = { nav.navigate("channel/$it") }, onBack = nav::navigateUp)
		}
		composable("channel/{id}", idArgument) { entry ->
			ChannelScreen(
				viewModel, entry.arguments!!.getInt("id"),
				onDiagram = { diagram, source -> nav.navigate("diagram/${diagram.id}?source=$source") }, onBack = nav::navigateUp,
			)
		}
		composable("diagram/{id}?source={source}", idArgument + navArgument("source") { type = NavType.IntType; defaultValue = -1 }) { entry ->
			val source = entry.arguments!!.getInt("source")
			DiagramScreen(viewModel, entry.arguments!!.getInt("id"), source.takeIf { it >= 0 }, onBack = nav::navigateUp)
		}
		composable("settings") { SettingsScreen(viewModel, onBack = nav::navigateUp) }
	}
	LaunchedEffect(Unit) {
		if (viewModel.config.value.host.isBlank() && !viewModel.isDemo.value) openSettings() else viewModel.start()
	}
}

/**
 * From Android 17 on, apps need permission to reach devices on the local network. Without it,
 * connections merely time out, so the app asks up front instead of showing a misleading error. The demo needs no network.
 */
@Composable
private fun LocalNetworkGate(isDemo: Boolean, onDemo: (() -> Unit)?, content: @Composable () -> Unit) {
	if (Build.VERSION.SDK_INT < 37) return content()
	val context = LocalContext.current
	fun isGranted() =
		ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

	var granted by remember { mutableStateOf(isGranted()) }
	var denied by remember { mutableStateOf(false) }
	val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
		granted = it
		denied = !it
	}
	LifecycleResumeEffect(Unit) {
		granted = isGranted()
		onPauseOrDispose { }
	}
	// One place for both cases: the open page stays open when the demo starts or ends.
	if (granted || isDemo) return content()

	Column(
		Modifier.fillMaxSize().padding(32.dp),
		verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
		horizontalAlignment = Alignment.CenterHorizontally,
	) {
		Text(stringResource(R.string.permission_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
		Text(stringResource(R.string.permission_text), textAlign = TextAlign.Center)
		Button(onClick = { request.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) }) {
			Text(stringResource(R.string.permission_button))
		}
		if (denied) {
			TextButton(onClick = {
				context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
			}) { Text(stringResource(R.string.permission_settings)) }
		}
		if (onDemo != null) TextButton(onDemo) { Text(stringResource(R.string.demo_start)) }
	}
}
