package com.darkrockstudios.apps.hammer.common.data.secrets

import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
