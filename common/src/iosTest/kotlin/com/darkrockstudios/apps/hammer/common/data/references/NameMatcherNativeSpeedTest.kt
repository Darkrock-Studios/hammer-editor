package com.darkrockstudios.apps.hammer.common.data.references

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/**
 * Kotlin/Native's regex engine runs a lookbehind by scanning back from every position, which made
 * matching quadratic in the scene's length: a 10,000 character scene took minutes to save on iOS.
 */
class NameMatcherNativeSpeedTest {

	@Test
	fun matchingALongSceneIsFast() {
		val names = listOf(
			"Mia", "Sayuri", "Bali", "Café", "Büro", "Opfergabe", "Quelle", "Nass", "Kenji", "Herr Tanaka",
			"Frau Müller", "Love Hotel", "Ubud", "Denpasar", "Jakarta", "Tokio", "Kyoto", "Yuki", "Haruto",
			"Sommer", "Winter", "Sonnenschein", "Donnerstag", "Mr. Smith",
		)
		val entries = names.mapIndexed { i, name -> MatchableEntry(i, listOf(name)) }
		val paragraph = "Mia ging langsam durch die Straßen von Ubud, während Sayuri im Café auf sie wartete. " +
			"Es war ein heißer Donnerstag im Sommer, und die Luft roch nach Räucherstäbchen und nassem Stein. " +
			"„Bist du sicher?“ fragte sie leise – und lächelte, als Kenji die Tür öffnete. Familia Bürokratie.\n\n"
		val text = buildString { while (length < 20_000) append(paragraph) }
		val paragraphs = text.length / paragraph.length

		var hits: List<MatchHit> = emptyList()
		val elapsed = measureTime {
			hits = WholeWordCaseSensitiveMatcher().findMatches(text, entries, includeAllCaps = true, includePlurals = true)
		}

		// Mia, Ubud, Sayuri, Café, Donnerstag, Sommer and Kenji once each per paragraph; not "Familia" or "Bürokratie".
		assertEquals(7 * paragraphs, hits.size)
		assertTrue(elapsed < 1.seconds, "Matching ${text.length} characters took $elapsed")
	}
}
