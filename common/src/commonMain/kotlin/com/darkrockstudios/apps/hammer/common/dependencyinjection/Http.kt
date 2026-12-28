package com.darkrockstudios.apps.hammer.common.dependencyinjection

import com.darkrockstudios.apps.hammer.base.BuildMetadata
import com.darkrockstudios.apps.hammer.base.http.*
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.globalsettings.ParsedServerUrl
import com.darkrockstudios.apps.hammer.common.data.globalsettings.ServerSettings
import com.darkrockstudios.apps.hammer.common.data.globalsettings.address
import com.darkrockstudios.apps.hammer.common.data.globalsettings.sessionSaveLock
import io.github.aakira.napier.Napier
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.engine.*
import io.ktor.client.plugins.*
import io.ktor.client.plugins.auth.*
import io.ktor.client.plugins.auth.providers.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.plugins.logging.*
import io.ktor.client.request.*
import io.ktor.client.request.forms.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.util.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okio.IOException

private val GlobalSettingsKey = AttributeKey<GlobalSettingsStore>("GlobalSettings")

fun createHttpClient(
	globalSettingsStore: GlobalSettingsStore,
	networkJson: Json,
	engine: HttpClientEngineFactory<*> = getHttpPlatformEngine(),
): HttpClient {
	val tokenRefreshClient = createRefreshClient(networkJson, engine)
	val client = HttpClient(engine) {

		install(Logging) {
			logger = NapierHttpLogger()
			level = LogLevel.INFO
		}

		install(HttpTimeout)

		defaultRequest {
			header(HAMMER_PROTOCOL_HEADER, HAMMER_PROTOCOL_VERSION.toString())
			header(HEADER_CLIENT_VERSION, BuildMetadata.APP_VERSION)
		}

		install(ContentNegotiation) {
			json(networkJson)
		}

		installCompression()

		install(HttpRequestRetry) {
			retryOnException(1)  // 1 retry = 2 total attempts
		}

		install(Auth) {
			bearer {
				realm = AUTH_REALM
				sendWithoutRequest { AuthCircuitBreaker !in it.attributes }
				loadTokens {
					loadTokens(globalSettingsStore)
				}
				refreshTokens {
					refreshToken(globalSettingsStore, tokenRefreshClient)
				}
			}
		}
	}

	client.attributes.put(GlobalSettingsKey, globalSettingsStore)

	return client
}

private fun loadTokens(globalSettingsStore: GlobalSettingsStore): BearerTokens? {
	val accessToken = globalSettingsStore.serverSettings?.bearerToken
	val refreshToken = globalSettingsStore.serverSettings?.refreshToken
	Napier.d { "loadTokens" }
	return if (accessToken != null && refreshToken != null) {
		BearerTokens(
			accessToken = accessToken,
			refreshToken = refreshToken
		)
	} else {
		null
	}
}

private fun createRefreshClient(networkJson: Json, engine: HttpClientEngineFactory<*>): HttpClient {
	return HttpClient(engine) {
		install(Logging) {
			logger = NapierHttpLogger()
			level = LogLevel.HEADERS
		}

		install(ContentNegotiation) {
			json(networkJson)
		}
	}
}

private suspend fun refreshToken(
	globalSettingsStore: GlobalSettingsStore,
	client: HttpClient
): BearerTokens? {

	val refreshToken = globalSettingsStore.serverSettings?.refreshToken
	val serverSettings =
		globalSettingsStore.serverSettings ?: throw IllegalStateException("No server URL")
	val installId = globalSettingsStore.ensureInstallId()
	return if (refreshToken != null) {
		val result = refreshTokenRequest(
			httpClient = client,
			serverSettings = serverSettings,
			installId = installId,
			refreshToken = refreshToken,
		)

		if (result.isSuccess) {
			val newTokens = result.getOrThrow()

			sessionSaveLock.withLock {
				// A login or sign-out during the refresh ended the session these tokens belong to.
				val current = globalSettingsStore.serverSettings?.takeIf { it.refreshToken == refreshToken } ?: return null
				globalSettingsStore.updateServerSettings(
					current.copy(
						bearerToken = newTokens.auth,
						refreshToken = newTokens.refresh
					)
				)
			}

			BearerTokens(
				accessToken = newTokens.auth,
				refreshToken = newTokens.refresh
			)
		} else {
			null
		}
	} else {
		null
	}
}

/** Sends no stored tokens with this request, and doesn't refresh them if it is refused. */
fun HttpRequestBuilder.withoutSession() = attributes.put(AuthCircuitBreaker, Unit)

fun HttpRequestBuilder.url(serverSettings: ServerSettings, path: String) = url(serverSettings.address(), path)

fun HttpRequestBuilder.url(server: ParsedServerUrl, path: String) {
	val serverHost: String
	val serverPort: Int?
	if (server.host.contains(":")) {
		serverHost = server.host.substringBefore(":")
		serverPort = server.host.substringAfter(":").toInt()
	} else {
		serverHost = server.host
		serverPort = null
	}

	url {
		protocol = if (server.ssl) URLProtocol.HTTPS else URLProtocol.HTTP
		host = serverHost
		if (serverPort != null) {
			port = serverPort
		}
		encodedPath = path
	}
}

/**
 * Encodes a dynamic value (e.g. a project name) so it can be safely interpolated into a request
 * path as a single opaque segment. Without this, a value containing `/` would split into extra
 * path segments and a `..` value would act as a traversal dot-segment, letting a value reach a
 * different endpoint than the one the template intended.
 */
fun String.encodeUrlPathSegment(): String {
	val encoded = encodeURLPathPart()
	// `encodeURLPathPart` leaves dots untouched, so a segment of only dots would still be a
	// traversal dot-segment. Percent-encode them so the value stays a single inert segment.
	return if (encoded.isNotEmpty() && encoded.all { it == '.' }) {
		encoded.replace(".", "%2E")
	} else {
		encoded
	}
}

private suspend fun refreshTokenRequest(
	httpClient: HttpClient,
	serverSettings: ServerSettings,
	installId: String,
	refreshToken: String,
): Result<Token> {
	return try {
		val response = httpClient.post {
			header(HAMMER_PROTOCOL_HEADER, HAMMER_PROTOCOL_VERSION)
			header(HEADER_CLIENT_VERSION, BuildMetadata.APP_VERSION)
			url(serverSettings, "/api/account/refresh_token/${serverSettings.userId}")
			setBody(
				FormDataContent(
					Parameters.build {
						append("refreshToken", refreshToken)
						append("installId", installId)
					}
				)
			)
		}

		if (response.status.isSuccess()) {
			val token: Token = response.body()
			Result.success(token)
		} else {
			Napier.e("Token Refresh failed!")
			Result.failure(TokenRefreshFailed())
		}
	} catch (e: IOException) {
		Napier.e("Token Refresh failed!", e)
		Result.failure(TokenRefreshFailed())
	}
}

class TokenRefreshFailed : IllegalStateException()


private class NapierHttpLogger : Logger {
	override fun log(message: String) {
		Napier.i(tag = "Http", message = message)
	}
}

fun HttpClient.updateCredentials(credentials: BearerTokens) {
	val repo = attributes.getOrNull(GlobalSettingsKey)

	if (repo != null) {
		repo.serverSettings?.let { old ->
			repo.updateServerSettings(
				old.copy(
					bearerToken = credentials.accessToken,
					refreshToken = credentials.refreshToken
				)
			)
		}

		// This clears the internal cache, forcing `loadTokens` to run again on the next request.
		authProvider<BearerAuthProvider>()?.clearToken()
	} else {
		Napier.e("Failed to update credentials: GlobalSettingsStore not attached to HttpClient")
	}
}

expect fun getHttpPlatformEngine(): HttpClientEngineFactory<*>

expect fun <T : HttpClientEngineConfig> HttpClientConfig<T>.installCompression()