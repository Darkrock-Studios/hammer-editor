package com.darkrockstudios.apps.hammer.common.data.globalsettings

import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.Serializable
import net.peanuuutz.tomlkt.TomlLiteralString

@Serializable
data class ServerSettings(
	// HTTPS unless the user typed an http:// URL for a self-hosted server that has no
	// certificate. See parseServerUrl.
	val ssl: Boolean = true,
	@TomlLiteralString
	val url: String,
	@TomlLiteralString
	val email: String,
	val userId: Long,
	@TomlLiteralString
	val bearerToken: String?,
	@TomlLiteralString
	val refreshToken: String?,
)

/**
 * Held while a login or a token refresh checks that its session still applies and saves it.
 * Cancelling can't stop a save under way, so the next one waits for it.
 */
internal val sessionSaveLock = Mutex()

fun ServerSettings.address() = ParsedServerUrl(host = url, ssl = ssl)

fun ServerSettings?.isSignedIn(): Boolean =
	this != null && userId >= 0 && !bearerToken.isNullOrBlank()
