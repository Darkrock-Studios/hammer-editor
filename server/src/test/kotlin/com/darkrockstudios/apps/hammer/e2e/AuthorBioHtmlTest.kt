package com.darkrockstudios.apps.hammer.e2e

import com.darkrockstudios.apps.hammer.EncryptionConfig
import com.darkrockstudios.apps.hammer.EncryptionMode
import com.darkrockstudios.apps.hammer.ServerConfig
import com.darkrockstudios.apps.hammer.e2e.util.E2eTestData
import com.darkrockstudios.apps.hammer.e2e.util.EndToEndTest
import com.darkrockstudios.apps.hammer.e2e.util.TestAccount
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertContains

class AuthorBioHtmlTest : EndToEndTest() {

	override val serverConfig = ServerConfig(
		encryption = EncryptionConfig(EncryptionMode.AES),
		communityEnabled = true,
	)

	@Test
	fun `HTML typed into a bio shows as text while markdown still formats`(): Unit = runBlocking {
		doStartServer()
		E2eTestData.createAccount(TestAccount(email = "author@test.com", password = "password123!@#"), database())
		val accounts = database().serverDatabase.accountQueries
		accounts.updatePenName(pen_name = "Lyren Vex", id = 1L)
		accounts.updateBio(bio = "I like <b>bold</b> **words**", id = 1L)

		val body = client().get(route("a/Lyren-Vex")).bodyAsText()

		assertContains(body, "&lt;b&gt;bold&lt;/b&gt;")
		assertContains(body, "<strong>words</strong>")
	}
}
