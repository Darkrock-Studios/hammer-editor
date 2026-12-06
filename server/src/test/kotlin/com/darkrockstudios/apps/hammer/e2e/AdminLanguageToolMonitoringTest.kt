package com.darkrockstudios.apps.hammer.e2e

import com.darkrockstudios.apps.hammer.database.UserActivityDao
import com.darkrockstudios.apps.hammer.e2e.util.E2eTestData
import com.darkrockstudios.apps.hammer.e2e.util.EndToEndTest
import com.darkrockstudios.apps.hammer.e2e.util.TestAccount
import com.darkrockstudios.apps.hammer.monitoring.ActivityType
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.net.URLEncoder
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours

private const val SECTION = "id=\"mon-languagetool\""

abstract class AdminLanguageToolMonitoringBase : EndToEndTest() {
	private val email = "admin@test.com"
	private val password = "password123!@#"

	private fun seed() = runBlocking {
		E2eTestData.createAccount(TestAccount(email, password, isAdmin = true), database())
		database().serverDatabase.whiteListQueries.addToWhiteList(email, Clock.System.now(), "Test admin", null)
	}

	protected fun overviewPage(beforeLoad: suspend () -> Unit = {}): String = runBlocking {
		doStartServer()
		seed()
		beforeLoad()
		HttpClient { install(HttpCookies) }.use { authed ->
			val login = authed.post(route("login")) {
				contentType(ContentType.Application.FormUrlEncoded)
				setBody("email=${URLEncoder.encode(email, "UTF-8")}&password=${URLEncoder.encode(password, "UTF-8")}")
			}
			assertEquals(HttpStatusCode.Found, login.status)
			val page = authed.get(route("admin/monitoring"))
			assertEquals(HttpStatusCode.OK, page.status)
			page.bodyAsText()
		}
	}
}

class AdminLanguageToolMonitoringEnabledTest : AdminLanguageToolMonitoringBase() {
	override val serverConfig = super.serverConfig.copy(languageToolEnabled = true)

	@Test
	fun `the overview shows the languagetool section with an empty state before any use`() {
		val body = overviewPage()

		assertContains(body, SECTION)
		assertFalse(body.contains("id=\"mon-languagetool-chart\""))
	}

	@Test
	fun `the overview charts usage once a user has checked grammar`() {
		val body = overviewPage {
			UserActivityDao(database()).recordActivity(1L, ActivityType.LANGUAGETOOL.dbValue, Clock.System.now() - 1.hours)
		}

		assertContains(body, "id=\"mon-languagetool-chart\"")
	}
}

class AdminLanguageToolMonitoringDisabledTest : AdminLanguageToolMonitoringBase() {
	@Test
	fun `the overview has no languagetool section when the feature is off`() {
		val body = overviewPage()

		assertFalse(body.contains(SECTION))
		// An empty interpolation would be a JavaScript syntax error that stops every chart on the page.
		assertFalse(body.contains("var data = ;"))
	}
}
