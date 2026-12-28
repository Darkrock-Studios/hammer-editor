package com.darkrockstudios.apps.hammer.common.data.account

import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.base.http.ApiErrorCode
import com.darkrockstudios.apps.hammer.base.http.MfaChallenge
import com.darkrockstudios.apps.hammer.base.http.TermsOfServiceChallenge
import com.darkrockstudios.apps.hammer.base.http.Token
import com.darkrockstudios.apps.hammer.common.data.CResult
import com.darkrockstudios.apps.hammer.common.data.Msg
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.globalsettings.ParsedServerUrl
import com.darkrockstudios.apps.hammer.common.data.globalsettings.ServerSettings
import com.darkrockstudios.apps.hammer.common.data.globalsettings.sessionSaveLock
import com.darkrockstudios.apps.hammer.common.data.toMsg
import com.darkrockstudios.apps.hammer.common.dependencyinjection.clearCachedTokens
import com.darkrockstudios.apps.hammer.common.server.HttpFailureException
import com.darkrockstudios.apps.hammer.common.server.MfaRequiredException
import com.darkrockstudios.apps.hammer.common.server.ServerAccountApi
import com.darkrockstudios.apps.hammer.common.server.TermsOfServiceRequiredException
import com.darkrockstudios.apps.hammer.common.util.StrRes
import com.darkrockstudios.apps.hammer.server_setup_error_unknown
import io.ktor.client.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock

class AccountUseCase(
	private val globalSettingsStore: GlobalSettingsStore,
	private val accountApi: ServerAccountApi,
	private val httpClient: HttpClient,
	private val strRes: StrRes,
) {
	/** The challenge a login is waiting on, with the server and account it belongs to. */
	private var pendingMfa: PendingMfa? = null

	/** Logs in or signs up, saving the server only once it has accepted the account. */
	suspend fun setupServer(
		url: String,
		email: String,
		password: String,
		create: Boolean,
		acceptedTosVersion: String? = null,
		ssl: Boolean = true,
	): ServerSetupResult {
		pendingMfa = null
		val installId = globalSettingsStore.ensureInstallId()
		val server = ParsedServerUrl(host = url, ssl = ssl)

		val result = if (create) {
			accountApi.createAccount(
				server = server,
				email = email,
				password = password,
				installId = installId,
				acceptedTosVersion = acceptedTosVersion,
			)
		} else {
			accountApi.login(
				server = server,
				email = email,
				password = password,
				installId = installId,
			)
		}

		return if (result.isSuccess) {
			storeSession(server, email, result.getOrThrow())
			ServerSetupResult.Success
		} else {
			when (val exception = result.exceptionOrNull()) {
				is TermsOfServiceRequiredException -> ServerSetupResult.TermsRequired(exception.challenge)
				is MfaRequiredException -> {
					pendingMfa = PendingMfa(exception.challenge, server, email)
					ServerSetupResult.MfaRequired(exception.challenge)
				}

				else -> ServerSetupResult.Failure(displayMessage = displayMessage(exception), exception = exception)
			}
		}
	}

	/**
	 * Answers the challenge from [setupServer] with a TOTP or recovery code. A refused code keeps
	 * the challenge open; any other failure discards it.
	 */
	suspend fun completeMfa(code: String): ServerSetupResult {
		val pending = pendingMfa ?: return ServerSetupResult.Failure(
			displayMessage = strRes.get(Res.string.server_setup_error_unknown).toMsg(),
			exception = IllegalStateException("No sign-in is waiting for a code"),
		)
		val installId = globalSettingsStore.ensureInstallId()

		val result = accountApi.loginMfa(
			server = pending.server,
			mfaToken = pending.challenge.token,
			code = code,
			installId = installId,
		)

		return if (result.isSuccess) {
			storeSession(pending.server, pending.email, result.getOrThrow())
			pendingMfa = null
			ServerSetupResult.Success
		} else {
			val exception = result.exceptionOrNull()
			val httpFailure = exception as? HttpFailureException
			if (httpFailure?.error?.errorCode == ApiErrorCode.MFA_CODE_INVALID) {
				ServerSetupResult.MfaRequired(pending.challenge, error = httpFailure.error.displayMessage.toMsg())
			} else {
				pendingMfa = null
				ServerSetupResult.Failure(displayMessage = displayMessage(exception), exception = exception)
			}
		}
	}

	fun cancelMfa() {
		pendingMfa = null
	}

	private suspend fun storeSession(server: ParsedServerUrl, email: String, token: Token) {
		val settings = ServerSettings(
			ssl = server.ssl,
			url = server.host,
			email = email,
			userId = token.userId,
			bearerToken = token.auth,
			refreshToken = token.refresh,
		)
		sessionSaveLock.withLock {
			// A login cancelled while the server was answering must not take effect.
			currentCoroutineContext().ensureActive()
			adoptSession(settings)
		}
	}

	private fun adoptSession(settings: ServerSettings) {
		globalSettingsStore.updateServerSettings(settings)
		httpClient.clearCachedTokens()
	}

	private suspend fun displayMessage(exception: Throwable?): Msg =
		(exception as? HttpFailureException)?.error?.displayMessage?.toMsg()
			?: strRes.get(Res.string.server_setup_error_unknown).toMsg()

	/**
	 * Mints a session for another of this user's installs. The settings returned belong to that
	 * install, so this install's credentials and stored settings are left untouched.
	 */
	suspend fun pairInstall(newInstallId: String): CResult<ServerSettings> {
		val current = globalSettingsStore.serverSettings
		if (current == null || current.userId < 0) {
			return CResult.failure(error = "No signed-in server to pair with")
		}

		val result = accountApi.pairInstall(newInstallId)
		return if (result.isSuccess) {
			val token = result.getOrThrow()
			CResult.success(
				current.copy(
					userId = token.userId,
					bearerToken = token.auth,
					refreshToken = token.refresh,
				)
			)
		} else {
			val exception = result.exceptionOrNull()
			CResult.failure(error = "Pairing failed", displayMessage = displayMessage(exception), exception = exception)
		}
	}

	/** Adopts a session another install minted for this one through [pairInstall]. */
	fun applyPairedSettings(settings: ServerSettings): CResult<Unit> {
		val bearerToken = settings.bearerToken
		if (bearerToken.isNullOrBlank() || settings.userId < 0) {
			return CResult.failure(error = "Paired settings carry no session")
		}

		adoptSession(settings)
		return CResult.success()
	}

	suspend fun testAuth(): Boolean {
		return accountApi.testAuth().isSuccess
	}

	private class PendingMfa(val challenge: MfaChallenge, val server: ParsedServerUrl, val email: String)
}

sealed interface ServerSetupResult {
	data object Success : ServerSetupResult
	data class TermsRequired(val challenge: TermsOfServiceChallenge) : ServerSetupResult
	/** [error] is set when a submitted code was refused and the challenge is still open. */
	data class MfaRequired(val challenge: MfaChallenge, val error: Msg? = null) : ServerSetupResult
	data class Failure(val displayMessage: Msg?, val exception: Throwable?) : ServerSetupResult
}
