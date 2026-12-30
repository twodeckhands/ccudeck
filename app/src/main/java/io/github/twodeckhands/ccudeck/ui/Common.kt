package io.github.twodeckhands.ccudeck.ui

import android.os.Build
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.twodeckhands.ccudeck.R
import io.github.twodeckhands.ccudeck.data.CcuError
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.FormatStyle
import java.util.Locale

@Composable
fun DeckTheme(content: @Composable () -> Unit) {
	val dark = isSystemInDarkTheme()
	val context = LocalContext.current
	val colors = when {
		Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
		dark -> darkColorScheme()
		else -> lightColorScheme()
	}
	MaterialTheme(colorScheme = colors, content = content)
}

@Composable
fun rememberPresenter(closedWhenVertical: Set<Int> = emptySet()): ChannelPresenter {
	val locale = LocalConfiguration.current.locales[0]
	return remember(locale, closedWhenVertical) { ChannelPresenter(locale, closedWhenVertical) }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) =
	Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun UiText.resolve(): String = when (this) {
	is UiText.Plain -> text
	is UiText.Res -> {
		val resolved = args.map { if (it is UiText) it.resolve() else it }
		stringResource(id, *resolved.toTypedArray())
	}
}

@Composable
fun Tone.color(): Color = when (this) {
	Tone.Neutral -> MaterialTheme.colorScheme.onSurfaceVariant
	Tone.Active -> MaterialTheme.colorScheme.primary
	Tone.Warning -> MaterialTheme.colorScheme.tertiary
	Tone.Alert -> MaterialTheme.colorScheme.error
}

@Composable
fun IconAction(@DrawableRes icon: Int, @StringRes label: Int, onClick: () -> Unit, enabled: Boolean = true) {
	IconButton(onClick = onClick, enabled = enabled) { Icon(painterResource(icon), stringResource(label)) }
}

@Composable
fun ErrorCard(error: CcuError, modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null) {
	Card(
		modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
		colors = CardDefaults.cardColors(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer),
	) {
		Column(Modifier.padding(16.dp)) {
			Text(stringResource(error.message()))
			if (onRetry != null) {
				// Nothing was ever read from this CCU, and its firewall drops requests without an answer.
				if (error == CcuError.Timeout) Text(stringResource(R.string.firewall_hint), Modifier.padding(top = 8.dp))
				TextButton(onRetry, Modifier.align(Alignment.End)) { Text(stringResource(R.string.try_again)) }
			}
		}
	}
}

private val CCU_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

/** CCU timestamps in the user's own date format; anything unexpected is shown as it is. */
fun localTime(ccuTime: String, locale: Locale): String = try {
	LocalDateTime.parse(ccuTime, CCU_TIME)
		.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale))
} catch (_: DateTimeParseException) {
	ccuTime
}

@Composable
fun localTime(ccuTime: String): String = localTime(ccuTime, LocalConfiguration.current.locales[0])

@StringRes
private fun CcuError.message(): Int = when (this) {
	CcuError.HostNotFound -> R.string.error_host
	CcuError.Timeout -> R.string.error_timeout
	CcuError.LoginRequired -> R.string.error_login
	CcuError.CertificateChanged -> R.string.error_certificate
	CcuError.BadResponse -> R.string.error_response
	CcuError.Unreachable -> R.string.error_unreachable
	CcuError.CommandRejected -> R.string.error_command
	CcuError.NotConfigured -> R.string.error_not_configured
	CcuError.NoRecording -> R.string.error_no_recording
}

/** Categories and variables that were never renamed carry a placeholder such as ${funcLight}. */
@Composable
fun ccuText(raw: String): String {
	val id = when (raw.removeSurrounding("\${", "}")) {
		"funcLight" -> R.string.func_light
		"funcHeating" -> R.string.func_heating
		"funcClimateControl" -> R.string.func_climate
		"funcWeather" -> R.string.func_weather
		"funcEnvironment" -> R.string.func_environment
		"funcSecurity" -> R.string.func_security
		"funcLock" -> R.string.func_lock
		"funcButton" -> R.string.func_button
		"funcCentral" -> R.string.func_central
		"funcEnergy" -> R.string.func_energy
		"sysVarPresence", "sysVarPresenceMsg" -> R.string.presence
		"sysVarPresencePresent" -> R.string.present
		"sysVarPresenceNotPresent" -> R.string.not_present
		"sysVarAlarmMessages" -> R.string.alarm_messages
		"sysVarAlarmMessagesCount" -> R.string.alarm_messages_count
		"sysVarServiceMessages" -> R.string.service_messages
		"sysVarServiceMessagesCount" -> R.string.service_messages_count
		"sysVarAlarmZone1" -> R.string.alarm_zone
		"sysVarAlarmZone1Msg" -> R.string.alarm_zone_message
		"sysVarAlarmZone1Triggered" -> R.string.triggered
		"sysVarAlarmZone1NotTriggered" -> R.string.not_triggered
		else -> return raw
	}
	return stringResource(id)
}
