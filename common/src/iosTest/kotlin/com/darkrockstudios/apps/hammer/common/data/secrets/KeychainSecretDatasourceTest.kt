package com.darkrockstudios.apps.hammer.common.data.secrets

import com.russhwolf.settings.MapSettings
import com.russhwolf.settings.Settings
import okio.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class KeychainSecretDatasourceTest {

	private val secrets = KeychainSecretDatasource(MapSettings())

	@Test
	fun secretsRoundTrip() {
		secrets.put("plugin/style/key", "hunter2")

		assertEquals("hunter2", secrets.get("plugin/style/key"))
		assertNull(secrets.get("plugin/style/other"))
	}

	@Test
	fun anEmptyValueRemovesTheSecret() {
		secrets.put("plugin/style/key", "hunter2")
		secrets.put("plugin/style/key", "")

		assertNull(secrets.get("plugin/style/key"))
	}

	@Test
	fun removeAllTakesOnlyThePrefix() {
		secrets.put("plugin/style/key", "a")
		secrets.put("plugin/style/token", "b")
		secrets.put("plugin/style-guide/key", "c")

		secrets.removeAll("plugin/style/")

		assertNull(secrets.get("plugin/style/key"))
		assertNull(secrets.get("plugin/style/token"))
		assertEquals("c", secrets.get("plugin/style-guide/key"))
	}

	@Test
	fun aKeychainThatRefusesReadsAsEmptyAndFailsChangesAsIo() {
		val refusing = KeychainSecretDatasource(RefusingKeychain())

		assertNull(refusing.get("plugin/style/key"))
		assertFailsWith<IOException> { refusing.put("plugin/style/key", "a") }
		assertFailsWith<IOException> { refusing.put("plugin/style/key", "") }
		assertFailsWith<IOException> { refusing.removeAll("plugin/style/") }
	}

	/** Fails as KeychainSettings does for a status it does not expect. */
	private class RefusingKeychain : Settings by MapSettings() {
		override val keys: Set<String> get() = error("Keychain error -25308")
		override fun remove(key: String) = error("Keychain error -25308")
		override fun putString(key: String, value: String) = error("Keychain error -25308")
		override fun getStringOrNull(key: String): String? = error("Keychain error -25308")
	}
}
