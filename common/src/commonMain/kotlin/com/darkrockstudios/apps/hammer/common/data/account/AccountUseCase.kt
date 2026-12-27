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
import com.darkrockstudios.apps.hammer.common.data.toMsg
import com.darkrockstudios.apps.hammer.common.dependencyinjection.updateCredentials
import com.darkrockstudios.apps.hammer.common.server.HttpFailureException
import com.darkrockstudios.apps.hammer.common.server.MfaRequiredException
import com.darkrockstudios.apps.hammer.common.server.ServerAccountApi
import com.darkrockstudios.apps.hammer.common.server.TermsOfServiceRequiredException
import com.darkrockstudios.apps.hammer.common.util.StrRes
import com.darkrockstudios.apps.hammer.server_setup_error_unknown
import io.ktor.client.*
import io.ktor.client.plugins.auth.providers.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class AccountUseCase(
	private val globalSettingsStore: GlobalSettingsStore,
	private val accountApi: ServerAccountApi,
	private val httpClient: HttpClient,
	private val strRes: StrRes,
) {
	/** The challenge a login is waiting on, with the login it belongs to. */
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
		val login = PendingLogin(server = ParsedServerUrl(host = url, ssl = ssl), email = email)

		val result = if (create) {
			accountApi.createAccount(
				server = login.server,
				email = email,
				password = password,
				installId = installId,
				acceptedTosVersion = acceptedTosVersion,
			)
		} else {
			accountApi.login(
				server = login.server,
				email = email,
				password = password,
				installId = installId,
			)
		}

		return if (result.isSuccess) {
			storeSession(login, result.getOrThrow())
			ServerSetupResult.Success
		} else {
			when (val exception = result.exceptionOrNull()) {
				is TermsOfServiceRequiredException -> ServerSetupResult.TermsRequired(exception.challenge)
				is MfaRequiredException -> {
					pendingMfa = PendingMfa(exception.challenge, login)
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
			server = pending.login.server,
			mfaToken = pending.challenge.token,
			code = code,
			installId = installId,
		)

		return if (result.isSuccess) {
			storeSession(pending.login, result.getOrThrow())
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

	private suspend fun storeSession(login: PendingLogin, token: Token) {
		val settings = ServerSettings(
			ssl = login.server.ssl,
			url = login.server.host,
			email = login.email,
			userId = token.userId,
			bearerToken = token.auth,
			refreshToken = token.refresh,
		)
		sessionLock.withLock {
			// A login cancelled while the server was answering must not take effect.
			currentCoroutineContext().ensureActive()
			adoptSession(settings)
		}
	}

	/** Saved before the credentials, which are filed under whichever account is current. */
	private fun adoptSession(settings: ServerSettings) {
		globalSettingsStore.updateServerSettings(settings)
		httpClient.updateCredentials(
			BearerTokens(accessToken = settings.bearerToken.orEmpty(), refreshToken = settings.refreshToken)
		)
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

	private class PendingLogin(val server: ParsedServerUrl, val email: String)
	private class PendingMfa(val challenge: MfaChallenge, val login: PendingLogin)

	private companion object {
		/** Shared, as each screen has its own use case. Cancelling can't stop a save under way, so the next login waits for it. */
		val sessionLock = Mutex()
	}
}

sealed interface ServerSetupResult {
	data object Success : ServerSetupResult
	data class TermsRequired(val challenge: TermsOfServiceChallenge) : ServerSetupResult
	/** [error] is set when a submitted code was refused and the challenge is still open. */
	data class MfaRequired(val challenge: MfaChallenge, val error: Msg? = null) : ServerSetupResult
	data class Failure(val displayMessage: Msg?, val exception: Throwable?) : ServerSetupResult
}
