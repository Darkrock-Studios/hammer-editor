package com.darkrockstudios.apps.hammer.common.data.secrets

import com.russhwolf.settings.ExperimentalSettingsImplementation
import com.russhwolf.settings.KeychainSettings
import com.russhwolf.settings.Settings
import io.github.aakira.napier.Napier
import okio.IOException

/**
 * [SecretDatasource] backed by the Keychain, one `kSecClassGenericPassword` item per key. The Keychain can
 * refuse any call, such as while the device is locked: a read then finds nothing, and a change throws [IOException].
 */
@OptIn(ExperimentalSettingsImplementation::class)
class KeychainSecretDatasource(
	private val keychain: Settings = KeychainSettings(service = KEYCHAIN_SERVICE),
) : SecretDatasource {

	override fun get(key: String): String? = try {
		keychain.getStringOrNull(key)
	} catch (e: IllegalStateException) {
		Napier.w("Failed to read secret '$key'", e)
		null
	}

	override fun put(key: String, value: String) = changing("save secret '$key'") {
		if (value.isEmpty()) keychain.remove(key) else keychain.putString(key, value)
	}

	override fun removeAll(prefix: String) = changing("remove the secrets under '$prefix'") {
		keychain.keys.filter { it.startsWith(prefix) }.forEach(keychain::remove)
	}

	// KeychainSettings throws IllegalStateException for any status it does not expect.
	private inline fun changing(what: String, block: () -> Unit) {
		try {
			block()
		} catch (e: IllegalStateException) {
			throw IOException("The Keychain could not $what: ${e.message}", e)
		}
	}

	companion object {
		private const val KEYCHAIN_SERVICE = "com.darkrockstudios.apps.hammer.secrets"
	}
}
