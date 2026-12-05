package com.darkrockstudios.apps.hammer.e2e

import com.darkrockstudios.apps.hammer.admin.AdminServerConfig
import com.darkrockstudios.apps.hammer.e2e.util.E2eTestData
import com.darkrockstudios.apps.hammer.e2e.util.EndToEndTest
import com.darkrockstudios.apps.hammer.e2e.util.TestAccount
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.net.URLEncoder
import kotlin.time.Clock
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AdminServerSettingsTest : EndToEndTest() {

	private val email = "admin@test.com"
	private val password = "password123!@#"

	private fun savedValue(key: String): String? =
		database().serverDatabase.serverConfigQueries.getConfig(key).executeAsOneOrNull()

	private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")

	@Test
	fun `saving settings stores the trimmed server name and tagline, capped in length`(): Unit = runBlocking {
		doStartServer()
		E2eTestData.createAccount(TestAccount(email, password, isAdmin = true), database())
		val admin = HttpClient { install(HttpCookies) }
		admin.post(route("login")) {
			contentType(ContentType.Application.FormUrlEncoded)
			setBody("email=${encode(email)}&password=${encode(password)}")
		}

		val response = admin.post(route("admin/settings")) {
			header("HX-Request", "true")
			contentType(ContentType.Application.FormUrlEncoded)
			setBody("name=${encode("  Thursday Night Writers  ")}&tagline=${encode("x".repeat(400))}")
		}

		assertEquals(HttpStatusCode.OK, response.status)
		assertEquals("Thursday Night Writers", savedValue(AdminServerConfig.SERVER_NAME.key))
		assertEquals(280, savedValue(AdminServerConfig.SERVER_TAGLINE.key)?.length)
	}

	@Test
	fun `an About over the limit is rejected and nothing is saved`(): Unit = runBlocking {
		doStartServer()
		E2eTestData.createAccount(TestAccount(email, password, isAdmin = true), database())
		val admin = HttpClient { install(HttpCookies) }
		admin.post(route("login")) {
			contentType(ContentType.Application.FormUrlEncoded)
			setBody("email=${encode(email)}&password=${encode(password)}")
		}
		suspend fun save(name: String, about: String) = admin.post(route("admin/settings")) {
			header("HX-Request", "true")
			contentType(ContentType.Application.FormUrlEncoded)
			setBody("name=${encode(name)}&about=${encode(about)}")
		}

		assertEquals(HttpStatusCode.OK, save("Night Owls", "x".repeat(4096)).status)
		val tooLong = save("Day Larks", "y".repeat(4097))
		val body = tooLong.bodyAsText()

		assertEquals(HttpStatusCode.BadRequest, tooLong.status)
		assertContains(body, "toast-error")
		assertContains(body, "Server About Page must be at most")
		assertEquals("x".repeat(4096), savedValue(AdminServerConfig.ABOUT_SERVER.key))
		assertEquals("Night Owls", savedValue(AdminServerConfig.SERVER_NAME.key))
	}

	@Test
	fun `settings page offers visual editors for message and about`(): Unit = runBlocking {
		doStartServer()
		E2eTestData.createAccount(TestAccount(email, password, isAdmin = true), database())
		database().serverDatabase.whiteListQueries.addToWhiteList(email, Clock.System.now(), "Test admin", null)
		val admin = HttpClient { install(HttpCookies) }
		admin.post(route("login")) {
			contentType(ContentType.Application.FormUrlEncoded)
			setBody("email=${encode(email)}&password=${encode(password)}")
		}

		val body = admin.get(route("admin")).bodyAsText()

		assertContains(body, "data-markdown-editor=\"message\"")
		assertContains(body, "data-markdown-editor=\"about\"")
		assertContains(body, "data-max-length=\"4096\"")
		assertContains(body, "id=\"about-char-count\"")
		assertContains(body, "/assets/js/markdown-format-logic.js")
		assertContains(body, "/assets/js/vendor/hammer-markdown-editor.js")
		assertContains(body, "/assets/js/markdown-editor.js")
		assertContains(body, "/assets/css/vendor/hammer-markdown-editor.css")
		assertContains(body, "/assets/css/markdown-editor.css")
		assertContains(body, "window.Messages.markdownEditor = {")
		assertContains(body, "linkPlaceholder: 'Paste or type a link'")
		for (id in listOf("message", "about")) {
			val tag = Regex("<textarea id=\"$id\"[^>]*>").find(body)!!.value
			assertTrue(!tag.contains("hidden"))
		}
	}
}
