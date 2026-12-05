package com.darkrockstudios.apps.hammer.e2e

import com.darkrockstudios.apps.hammer.e2e.util.E2eTestData
import com.darkrockstudios.apps.hammer.e2e.util.TestAccount
import com.darkrockstudios.apps.hammer.e2e.util.WebEndToEndTest
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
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
		assertContains(stories, "id=\"projects-list-container\"")
		assertFalse(stories.contains("id=\"pen-name-section\""))

		val account = authed.page("dashboard/account")
		assertEquals(listOf("/dashboard/account"), activeTabs(account))
		assertContains(account, "id=\"pen-name-section\"")
		assertContains(account, "Tab Author")
		assertFalse(account.contains("id=\"projects-list-container\""))

		val security = authed.page("dashboard/security")
		assertEquals(listOf("/dashboard/security"), activeTabs(security))
		assertContains(security, "id=\"security-factors\"")
	}

	private val deleteButton = Regex("""<button[^>]*class="btn btn--danger"[^>]*>""")

	@Test
	fun `a member can start deleting their account`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Tab Author")

		val account = login(email, password).page("dashboard/account")

		val button = deleteButton.find(account)!!.value
		assertContains(button, "hx-get=\"/dashboard/delete-account-dialog\"")
		assertFalse(button.contains("disabled"))
		assertFalse(account.contains("id=\"admin-delete-note\""))
	}

	@Test
	fun `an admin sees the delete section with the button disabled`(): Unit = runBlocking {
		doStartServer()
		E2eTestData.createAccount(TestAccount(email, password, isAdmin = true), database())

		val account = login(email, password).page("dashboard/account")

		val button = deleteButton.find(account)!!.value
		assertTrue(button.contains("disabled"))
		assertFalse(button.contains("hx-get"))
		assertContains(account, "id=\"admin-delete-note\"")
		assertFalse(account.contains("id=\"delete-account-dialog-container\""))
	}
}
