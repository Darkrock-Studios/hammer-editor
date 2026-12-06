package com.darkrockstudios.apps.hammer.monitoring

import com.darkrockstudios.apps.hammer.frontend.languageToolStatsModel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

class LanguageToolStatsModelTest {

	private lateinit var previousLocale: Locale

	// The formatters follow the JVM default locale; pin it so "1,234" and "Jan 14" hold anywhere.
	@BeforeEach
	fun pinLocale() {
		previousLocale = Locale.getDefault()
		Locale.setDefault(Locale.US)
	}

	@AfterEach
	fun restoreLocale() = Locale.setDefault(previousLocale)

	private val day = Instant.parse("2026-01-15T00:00:00Z")

	private fun stats(
		requests: WindowCounts = WindowCounts(1_234, 5_000, 9_000),
		errors: WindowCounts = WindowCounts(0, 2, 12),
		users: WindowCounts = WindowCounts(3, 10, 20),
	) = LanguageToolStats(
		requests = requests,
		errors = errors,
		users = users,
		daily = listOf(
			LanguageToolDay(day - 1.days, requests = 40, users = 2),
			LanguageToolDay(day, requests = 7, users = 1),
		),
	)

	@Test
	fun `model formats counts and flags usage`() {
		val model = languageToolStatsModel(stats())

		assertEquals("1,234", model["ltRequests24h"])
		assertEquals("5,000", model["ltRequests7d"])
		assertEquals("9,000", model["ltRequests30d"])
		assertEquals("3", model["ltUsers24h"])
		assertEquals("20", model["ltUsers30d"])
		assertEquals("12", model["ltErrors30d"])
		assertTrue(model["hasLanguageToolUsage"] as Boolean)
	}

	@Test
	fun `all zero stats mean no usage`() {
		val zero = WindowCounts(0, 0, 0)

		val model = languageToolStatsModel(stats(requests = zero, errors = zero, users = zero))

		assertFalse(model["hasLanguageToolUsage"] as Boolean)
	}

	@Test
	fun `chart json carries labels requests and users per day`() {
		val chart = Json.parseToJsonElement(languageToolStatsModel(stats())["languageToolChartJson"] as String).jsonObject

		assertEquals(listOf("Jan 14", "Jan 15"), chart.getValue("labels").jsonArray.map { it.jsonPrimitive.content })
		assertEquals(listOf(40L, 7L), chart.getValue("requests").jsonArray.map { it.jsonPrimitive.long })
		assertEquals(listOf(2L, 1L), chart.getValue("users").jsonArray.map { it.jsonPrimitive.long })
	}
}
