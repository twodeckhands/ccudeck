package io.github.twodeckhands.ccudeck.data

import android.annotation.SuppressLint
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

enum class CcuError { HostNotFound, Timeout, LoginRequired, CertificateChanged, BadResponse, Unreachable, CommandRejected, NotConfigured, NoRecording }

class CcuException(val error: CcuError, cause: Throwable? = null) : Exception(error.name, cause)

/** Runs scripts on the CCU, strictly one at a time: the CCU does not cope well with parallel load. */
class RegaClient(private val settings: SettingsStore) : Ccu {
	private val mutex = Mutex()
	private val plain = OkHttpClient.Builder()
		.connectTimeout(5, TimeUnit.SECONDS)
		.readTimeout(30, TimeUnit.SECONDS)
		.followRedirects(false)
		// A command must never be sent twice behind the user's back.
		.retryOnConnectionFailure(false)
		.build()
	private val tls by lazy {
		val trust = FirstUseTrustManager(settings)
		val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
		plain.newBuilder()
			.sslSocketFactory(context.socketFactory, trust)
			// The self-signed certificate does not carry the local host name; its fingerprint is checked instead.
			.hostnameVerifier { _, _ -> true }
			.build()
	}

	override suspend fun inventoryText(): String = run(RegaScripts.inventory)

	override suspend fun values(ids: Collection<Int>): Map<Int, DpValue> =
		if (ids.isEmpty()) emptyMap() else parse { RegaParser.values(run(RegaScripts.values(ids))) }

	override suspend fun send(commands: List<Command>) = expectAccepted(commands.size, RegaScripts.write(commands))

	override suspend fun programs(): List<Program> = parse { RegaParser.programs(run(ProgramScripts.list)) }

	override suspend fun runProgram(id: Int) = expectAccepted(1, ProgramScripts.run(id))

	override suspend fun setProgramActive(id: Int, active: Boolean) = expectAccepted(1, ProgramScripts.setActive(id, active))

	override suspend fun variables(): List<Variable> = parse { RegaParser.variables(run(VariableScripts.list)) }

	override suspend fun messages(): List<Message> = parse { RegaParser.messages(run(MessageScripts.list)) }

	override suspend fun confirm(messageIds: Collection<Int>) = expectAccepted(messageIds.size, MessageScripts.confirm(messageIds))

	override suspend fun diagramLines(): List<String> = parse {
		val definitions = RegaParser.payload(run(DiagramScripts.definitions))
		val sources = DiagramParser.diagrams(definitions).flatMap { it.sources }.map { it.address to it.parameter }.distinct()
		if (sources.isEmpty()) definitions else definitions + RegaParser.payload(run(DiagramScripts.names(sources)))
	}

	override suspend fun recording(diagramId: Int): Recording = parse {
		val lines = RegaParser.payload(run(DiagramScripts.recording(diagramId)))
		withContext(Dispatchers.Default) { DiagramParser.recording(lines) } ?: throw CcuException(CcuError.NoRecording)
	}

	private suspend fun expectAccepted(count: Int, script: String) {
		if (parse { RegaParser.acceptedCommands(run(script)) } != count) throw CcuException(CcuError.CommandRejected)
	}

	private suspend fun run(script: String): String = mutex.withLock {
		withContext(Dispatchers.IO) { execute(settings.config.value, script) }
	}

	private fun execute(config: CcuConfig, script: String): String {
		if (config.host.isBlank()) throw CcuException(CcuError.NotConfigured)
		val url = try {
			HttpUrl.Builder()
				.scheme(if (config.useHttps) "https" else "http")
				.host(config.host)
				.port(if (config.useHttps) 48181 else 8181)
				.addPathSegment("tclrega.exe")
				.build()
		} catch (e: IllegalArgumentException) {
			throw CcuException(CcuError.HostNotFound, e)
		}
		val request = Request.Builder().url(url).post(script.toByteArray(Charsets.ISO_8859_1).toRequestBody())
		if (config.username.isNotEmpty()) {
			request.header("Authorization", Credentials.basic(config.username, config.password, Charsets.UTF_8))
		}
		try {
			(if (config.useHttps) tls else plain).newCall(request.build()).execute().use { response ->
				if (response.code == 401 || response.code == 403) throw CcuException(CcuError.LoginRequired)
				if (!response.isSuccessful) throw CcuException(CcuError.BadResponse)
				return String(response.body.bytes(), Charsets.ISO_8859_1)
			}
		} catch (e: IOException) {
			throw CcuException(
				when {
					generateSequence<Throwable>(e) { it.cause }.any { it is CertificateChangedException } -> CcuError.CertificateChanged
					e is UnknownHostException -> CcuError.HostNotFound
					e is SocketTimeoutException -> CcuError.Timeout
					else -> CcuError.Unreachable
				},
				e,
			)
		}
	}
}

inline fun <T> parse(block: () -> T): T = try {
	block()
} catch (e: IncompleteResponseException) {
	throw CcuException(CcuError.BadResponse, e)
}

class CertificateChangedException : CertificateException("CCU certificate differs from the remembered one")

/**
 * The CCU has a self-signed certificate, so no authority can vouch for it. Like SSH, the app remembers
 * the first certificate it sees and refuses any other until the user resets it in the settings.
 */
@SuppressLint("CustomX509TrustManager")
private class FirstUseTrustManager(private val settings: SettingsStore) : X509TrustManager {
	override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
		val fingerprint = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded).joinToString(":") { "%02X".format(it) }
		when (settings.certificate.value) {
			null -> settings.rememberCertificate(fingerprint)
			fingerprint -> Unit
			else -> throw CertificateChangedException()
		}
	}

	override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) =
		throw CertificateException("Not a server")

	override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
