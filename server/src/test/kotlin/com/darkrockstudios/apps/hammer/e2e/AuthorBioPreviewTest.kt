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
import kotlin.test.assertFalse

class AuthorBioPreviewTest : EndToEndTest() {

	override val serverConfig = ServerConfig(
		encryption = EncryptionConfig(EncryptionMode.AES),
		communityEnabled = true,
	)

	private val userId = 1L

	private fun seedAuthor(bio: String) = runBlocking {
		E2eTestData.createAccount(TestAccount(email = "author@test.com", password = "password123!@#"), database())
		val queries = database().serverDatabase.accountQueries
		queries.updatePenName(pen_name = "Lyren", id = userId)
		queries.updateCommunityMember(community_member = true, id = userId)
		queries.updateBio(bio, userId)
	}

	@Test
	fun `the community card previews the bio without markdown syntax`(): Unit = runBlocking {
		doStartServer()
		seedAuthor("**Sea** stories, see [site](https://x.test)")

		val body = client().get(route("community/authors")).bodyAsText()

		assertContains(body, "Sea stories, see site")
		assertFalse(body.contains("**Sea**"))
	}

	@Test
	fun `the author page meta description is plain text`(): Unit = runBlocking {
		doStartServer()
		seedAuthor("**Sea** stories, see [site](https://x.test)")

		val body = client().get(route("a/Lyren")).bodyAsText()

		assertContains(body, """<meta name="description" content="Sea stories, see site">""")
	}
}
