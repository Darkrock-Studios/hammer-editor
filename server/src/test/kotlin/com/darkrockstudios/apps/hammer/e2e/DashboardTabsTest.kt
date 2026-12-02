package com.darkrockstudios.apps.hammer.e2e

import com.darkrockstudios.apps.hammer.e2e.util.WebEndToEndTest
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DashboardTabsTest : WebEndToEndTest() {

	private val email = "author@test.com"
	private val password = "password123!@#"

	private val activeTab = Regex("""<a href="([^"]+)"[^>]*aria-current="page"""")

	private suspend fun HttpClient.page(path: String): String {
		val response = get(route(path))
		assertEquals(HttpStatusCode.OK, response.status)
		return response.bodyAsText()
	}

	private fun activeTabs(html: String): List<String> =
		activeTab.findAll(html).map { it.groupValues[1] }.toList()

	@Test
	fun `each dashboard tab renders its own content and marks itself current`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Tab Author")
		val authed = login(email, password)

		val stories = authed.page("dashboard")
		assertEquals(listOf("/dashboard"), activeTabs(stories))
		assertTrue(stories.contains("id=\"projects-list-container\""))
		assertFalse(stories.contains("id=\"pen-name-section\""))

		val account = authed.page("dashboard/account")
		assertEquals(listOf("/dashboard/account"), activeTabs(account))
		assertTrue(account.contains("id=\"pen-name-section\""))
		assertTrue(account.contains("Tab Author"))
		assertFalse(account.contains("id=\"projects-list-container\""))

		val security = authed.page("dashboard/security")
		assertEquals(listOf("/dashboard/security"), activeTabs(security))
		assertTrue(security.contains("id=\"security-factors\""))
	}
}
