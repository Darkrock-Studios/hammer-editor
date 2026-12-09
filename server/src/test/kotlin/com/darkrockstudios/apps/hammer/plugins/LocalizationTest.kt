package com.darkrockstudios.apps.hammer.plugins

import com.darkrockstudios.apps.hammer.utilities.Msg
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.testing.*
import org.junit.jupiter.api.Test
import java.util.*
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LocalizationTest {

	private val brazilian = Locale.Builder().setLanguage("pt").setRegion("BR").build()
	private val supported = listOf(Locale.ENGLISH, Locale.GERMAN, brazilian)
	private val localization = Localization(supported, Locale.ENGLISH, bundle = "testi18n.Fixture")

	@Test
	fun `no Accept-Language header resolves to the default locale`() {
		assertEquals(Locale.ENGLISH, localization.negotiate(null))
	}

	@Test
	fun `highest ranked supported language wins`() {
		assertEquals(Locale.GERMAN, localization.negotiate("fr;q=0.9, de-DE;q=0.8, en;q=0.5"))
	}

	@Test
	fun `broad language resolves to a supported regional locale`() {
		assertEquals(brazilian, localization.negotiate("pt"))
	}

	@Test
	fun `wildcard ranges are ignored`() {
		assertEquals(Locale.GERMAN, localization.negotiate("*, de;q=0.5"))
	}

	@Test
	fun `zero weight range excludes a locale from a broader match`() {
		assertEquals(Locale.GERMAN, localization.negotiate("pt;q=1, pt-BR;q=0, de;q=0.5"))
	}

	@Test
	fun `excluding a sibling region keeps the broader locale`() {
		assertEquals(Locale.GERMAN, localization.negotiate("de-DE, de-AT;q=0, en;q=0.5"))
	}

	@Test
	fun `excluding the only regional locale does not select it`() {
		assertEquals(Locale.ENGLISH, localization.negotiate("pt, pt-BR;q=0"))
	}

	@Test
	fun `zero weight range for an unrelated language changes nothing`() {
		assertEquals(brazilian, localization.negotiate("pt, fr;q=0"))
	}

	@Test
	fun `regional variant resolves to the supported regional locale`() {
		assertEquals(brazilian, localization.negotiate("pt-BR"))
	}

	@Test
	fun `unsupported language resolves to the default locale`() {
		assertEquals(Locale.ENGLISH, localization.negotiate("ja"))
	}

	@Test
	fun `malformed Accept-Language resolves to the default locale instead of throwing`() {
		assertEquals(Locale.ENGLISH, localization.negotiate("not a language range;;q=zzz"))
	}

	@Test
	fun `translates into the requested locale`() {
		assertEquals("Hallo", localization.translate(Locale.GERMAN, "greeting"))
	}

	@Test
	fun `key missing from a translation falls back to English`() {
		assertEquals("Only in English", localization.translate(Locale.GERMAN, "only_english"))
	}

	@Test
	fun `key missing everywhere throws`() {
		assertFailsWith<MissingResourceException> { localization.translate(Locale.GERMAN, "nope") }
		assertFailsWith<MissingResourceException> { localization.translate(Locale.ENGLISH, "nope") }
	}

	@Test
	fun `arguments are substituted into the message`() {
		assertEquals("Hello Ann, you have 3 items", localization.translate(Locale.ENGLISH, "with_args", "Ann", 3))
		assertEquals("Hallo Ann, du hast 3 Einträge", localization.translate(Locale.GERMAN, "with_args", "Ann", 3))
	}

	@Test
	fun `server message arguments are formatted individually`() = testApplication {
		application {
			configureLocalization()
			routing {
				get("/msg") { call.respondText(Msg.r("api_project_sync_begin_error_session", 42L).text(call)) }
			}
		}

		val text = client.get("/msg").bodyAsText()

		assertEquals("User 42 already has a synchronization session", text)
	}

	@Test
	fun `call t resolves the locale from the request`() = testApplication {
		application {
			configureLocalization()
			routing {
				get("/t") { call.respondText(call.t(R("language"))) }
			}
		}

		val english = client.get("/t").bodyAsText()
		val german = client.get("/t") { header(HttpHeaders.AcceptLanguage, "de") }.bodyAsText()

		assertEquals("English", english)
		assertEquals("Deutsch", german)
	}
}
