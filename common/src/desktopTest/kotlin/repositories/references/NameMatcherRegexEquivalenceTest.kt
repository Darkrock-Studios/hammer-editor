package repositories.references

import com.darkrockstudios.apps.hammer.common.data.references.MatchHit
import com.darkrockstudios.apps.hammer.common.data.references.MatchKind
import com.darkrockstudios.apps.hammer.common.data.references.MatchableEntry
import com.darkrockstudios.apps.hammer.common.data.references.WholeWordCaseSensitiveMatcher
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The matcher used to be a regex: a negative lookbehind and lookahead around an alternation of every
 * form, longest first. It was replaced for speed on Kotlin/Native, so this checks the replacement
 * gives the same hits as that regex over random texts built from the pieces that matter at a word
 * boundary. Letters outside the basic plane are left out: the lookbehind only saw half of their
 * surrogate pair, which the replacement deliberately fixes.
 */
class NameMatcherRegexEquivalenceTest {

	@Test
	fun `Matches exactly what the regex matcher did`() {
		val random = Random(20261206)
		val formPool = listOf(
			"Mia", "Mia Lee", "Lee", "Mr. Smith", "Smith", "Dr.", "Café", "Bob", "BOB", "Ann", "Anna",
			"Ünal", "J.R.R.", "Ölçek", "Иван", "Νίκος", "x+y", "(Ann)", "a", "Ab", "Abs",
		)
		val pieces = formPool + listOf(
			" ", " ", " ", "\n", "\t", ".", ",", "'s", "!", "“", "”", "-", "–", "*", "_", "(", ")",
			"s", "es", "e", "é", "́", "ß", "x", "Z", "1", "7", "Ⅻ", "²", " ",
			"😀", "MIA", "SMITH", "ANNA", "Mias", "Bobes", "Leeward", "Smithy",
		)

		val separators = listOf(" ", "\n", ", ", ". ", "“", "”", "\u00A0", "-")

		var withHits = 0
		repeat(5_000) { iteration ->
			val entries = (0 until random.nextInt(1, 7)).map { id ->
				MatchableEntry(id, (0 until random.nextInt(1, 4)).map { formPool.random(random) })
			}
			val allCaps = random.nextBoolean()
			val plurals = random.nextBoolean()
			// Lean on the entries' own forms and their variants, so most texts have something to match.
			val ownForms = entries.flatMap { it.names }.flatMap { listOf(it, it.uppercase(), it + "s", it + "es") }
			val text = buildString {
				repeat(random.nextInt(0, 40)) {
					append(if (random.nextInt(3) == 0) ownForms.random(random) else pieces.random(random))
					// Half the pieces are glued to the next, so both boundary rejections and clean matches are common.
					if (random.nextBoolean()) append(separators.random(random))
				}
			}

			val expected = RegexNameMatcher().findMatches(text, entries, allCaps, plurals)
			val actual = WholeWordCaseSensitiveMatcher().findMatches(text, entries, allCaps, if (plurals) listOf("s", "es") else emptyList())
			assertEquals(
				expected,
				actual,
				"Iteration $iteration differs for text \"$text\", entries $entries, allCaps=$allCaps, plurals=$plurals",
			)
			if (expected.isNotEmpty()) withHits++
		}
		// Most texts should hit something, or the comparison proves little.
		assertTrue(withHits > 3_500, "Only $withHits of 5000 texts had any hits")
	}

	/** The regex matcher as it was before it was replaced, kept as the reference to compare against. */
	private class RegexNameMatcher {
		private class Owner(val entryId: Int, val form: String, val kind: MatchKind)

		fun findMatches(
			text: String,
			entries: List<MatchableEntry>,
			includeAllCaps: Boolean,
			includePlurals: Boolean,
		): List<MatchHit> {
			if (text.isEmpty() || entries.isEmpty()) return emptyList()

			val owners = mutableMapOf<String, MutableList<Owner>>()
			fun add(variant: String, owner: Owner) {
				owners.getOrPut(variant) { mutableListOf() }.add(owner)
			}
			for (entry in entries) {
				for (name in entry.names.map { it.trim() }.filter { it.isNotEmpty() }.distinct()) {
					add(name, Owner(entry.entryId, name, MatchKind.EXACT))
					if (includeAllCaps) {
						val caps = name.uppercase()
						if (caps != name) add(caps, Owner(entry.entryId, name, MatchKind.ALL_CAPS))
					}
					if (includePlurals && name.last().isLetter()) {
						for (suffix in listOf("s", "es")) add(name + suffix, Owner(entry.entryId, name, MatchKind.PLURAL))
					}
				}
			}
			val resolved = owners.mapValues { (_, list) ->
				val best = list.minOf { it.kind }
				list.filter { it.kind == best }.distinctBy { it.entryId }
			}
			if (resolved.isEmpty()) return emptyList()

			val wordChar = """[\p{L}\p{M}\p{N}_]"""
			val alternation = resolved.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
			val regex = Regex("(?<!$wordChar)(?:$alternation)(?!$wordChar)")

			val hits = mutableListOf<MatchHit>()
			for (match in regex.findAll(text)) {
				val matchOwners = resolved[match.value] ?: continue
				for (owner in matchOwners) {
					hits.add(MatchHit(owner.entryId, owner.form, match.range, owner.kind))
				}
			}
			return hits
		}
	}
}
