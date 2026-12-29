package io.github.twodeckhands.ccudeck.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class CcuConfig(
	/** Empty until the user has set up the connection. */
	val host: String = "",
	val encrypted: Boolean = false,
	val username: String = "",
	val password: String = "",
	val refreshSeconds: Int = 10,
) {
	/** Credentials must never travel unencrypted. */
	val useHttps get() = encrypted || username.isNotEmpty()

	companion object {
		/** Name a CCU3 has in most home networks; offered as an example. */
		const val EXAMPLE_HOST = "ccu3-webui"
	}
}

class SettingsStore(context: Context) {
	private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
	private val _config = MutableStateFlow(load())
	val config: StateFlow<CcuConfig> = _config.asStateFlow()

	private val _certificate = MutableStateFlow(prefs.getString(KEY_CERT, null))

	/** SHA-256 of the CCU certificate seen on the first encrypted connection. */
	val certificate: StateFlow<String?> = _certificate.asStateFlow()

	private val demoPrefs = context.getSharedPreferences("demo", Context.MODE_PRIVATE)
	private val _isDemo = MutableStateFlow(prefs.getBoolean("demo", false))

	/** Whether the app shows invented devices instead of the CCU. */
	val isDemo: StateFlow<Boolean> = _isDemo.asStateFlow()

	/** How the lists look. The demo must not change that for the real CCU. */
	private val lists get() = if (_isDemo.value) demoPrefs else prefs

	fun setDemo(on: Boolean) {
		prefs.edit { putBoolean("demo", on) }
		if (!on) demoPrefs.edit { clear() }
		_isDemo.value = on
	}

	private fun load() = CcuConfig(
		host = prefs.getString("host", null).orEmpty(),
		encrypted = prefs.getBoolean("encrypted", false),
		username = prefs.getString("username", null).orEmpty(),
		password = prefs.getString("password", null)?.let(SecretBox::open).orEmpty(),
		refreshSeconds = prefs.getInt("refresh", 10),
	)

	fun save(config: CcuConfig) {
		if (config.host != _config.value.host) rememberCertificate(null)
		prefs.edit {
			putString("host", config.host)
			putBoolean("encrypted", config.encrypted)
			putString("username", config.username)
			if (config.password.isEmpty()) remove("password") else putString("password", SecretBox.seal(config.password))
			putInt("refresh", config.refreshSeconds)
		}
		_config.value = config
	}

	fun rememberCertificate(fingerprint: String?) {
		prefs.edit { if (fingerprint == null) remove(KEY_CERT) else putString(KEY_CERT, fingerprint) }
		_certificate.value = fingerprint
	}

	var showInternalPrograms: Boolean
		get() = lists.getBoolean("internal_programs", false)
		set(value) = lists.edit { putBoolean("internal_programs", value) }

	var showInternalVariables: Boolean
		get() = lists.getBoolean("internal_variables", false)
		set(value) = lists.edit { putBoolean("internal_variables", value) }

	/** Channels of tilt sensors on doors that are closed when the sensor is vertical. */
	var closedWhenVertical: Set<Int>
		get() = ids("closed_when_vertical").toSet()
		set(value) = saveIds("closed_when_vertical", value)

	/** The order the user gave a [list]: the number of a category or the name of a page. */
	fun order(list: String): List<Int> = ids("order_$list")

	fun saveOrder(list: String, ids: List<Int>) = saveIds("order_$list", ids)

	private fun ids(key: String) = lists.getString(key, null)?.split(',')?.mapNotNull(String::toIntOrNull).orEmpty()

	private fun saveIds(key: String, ids: Collection<Int>) = lists.edit {
		if (ids.isEmpty()) remove(key) else putString(key, ids.joinToString(","))
	}

	private companion object {
		const val KEY_CERT = "certificate"
	}
}

/** Encrypts the CCU password with a key that never leaves the Android Keystore. */
private object SecretBox {
	private const val ALIAS = "ccu-credentials"
	private const val TRANSFORMATION = "AES/GCM/NoPadding"
	private const val IV_BYTES = 12

	private fun key(): SecretKey {
		val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
		(store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
		return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
			init(
				KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
					.setBlockModes(KeyProperties.BLOCK_MODE_GCM)
					.setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
					.build(),
			)
			generateKey()
		}
	}

	fun seal(text: String): String {
		val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
		return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
	}

	/** Returns null if the key is gone (e.g. after a device migration); the user then logs in again. */
	fun open(sealed: String): String? = runCatching {
		val bytes = Base64.decode(sealed, Base64.NO_WRAP)
		val cipher = Cipher.getInstance(TRANSFORMATION)
		cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
		String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES))
	}.getOrNull()
}
