package com.darkrockstudios.apps.hammer.common.data.references

import kotlin.concurrent.Volatile

enum class MatchKind {
	EXACT,
	ALL_CAPS,
	PLURAL,
}

/**
 * [matchedText] is the form as declared on the entry; [range] covers the text actually matched,
 * which differs from it for [MatchKind.ALL_CAPS] and [MatchKind.PLURAL].
 */
data class MatchHit(
	val entryId: Int,
	val matchedText: String,
	val range: IntRange,
	val kind: MatchKind,
)

data class MatchableEntry(
	val entryId: Int,
	val names: List<String>,
)

interface NameMatcher {
	fun findMatches(
		text: String,
		entries: List<MatchableEntry>,
		includeAllCaps: Boolean = false,
		includePlurals: Boolean = false,
	): List<MatchHit>
}

/**
 * Matches every form of every entry in one pass, longest form first, so where forms overlap
 * ("Martha Tallow" and "Tallow") the text is attributed only to the longest. A form declared by
 * several entries hits each of them.
 *
 * Plain string comparison, not a regex: Kotlin/Native runs a regex lookbehind by scanning back from
 * every position, which made a long scene take minutes to match on iOS. This stays linear in the text.
 */
class WholeWordCaseSensitiveMatcher : NameMatcher {

	private class Owner(val entryId: Int, val form: String, val kind: MatchKind)

	private class Compiled(
		val entries: List<MatchableEntry>,
		val includeAllCaps: Boolean,
		val includePlurals: Boolean,
		/** Every form, keyed by its first character, longest first. */
		val formsByFirstChar: Map<Char, List<String>>,
		val owners: Map<String, List<Owner>>,
	)

	@Volatile
	private var cache: Compiled? = null

	override fun findMatches(
		text: String,
		entries: List<MatchableEntry>,
		includeAllCaps: Boolean,
		includePlurals: Boolean,
	): List<MatchHit> {
		if (text.isEmpty() || entries.isEmpty()) return emptyList()

		val compiled = compile(entries, includeAllCaps, includePlurals)
		if (compiled.formsByFirstChar.isEmpty()) return emptyList()

		val hits = mutableListOf<MatchHit>()
		var start = 0
		while (start < text.length) {
			val form = matchAt(text, start, compiled.formsByFirstChar)
			if (form == null) {
				start++
				continue
			}
			val range = start until start + form.length
			for (owner in compiled.owners.getValue(form)) {
				hits.add(MatchHit(owner.entryId, owner.form, range, owner.kind))
			}
			start += form.length
		}
		return hits
	}

	/** The longest form that starts at [start] as a whole word, or null. */
	private fun matchAt(text: String, start: Int, formsByFirstChar: Map<Char, List<String>>): String? {
		val candidates = formsByFirstChar[text[start]] ?: return null
		if (isWordCharBefore(text, start)) return null
		return candidates.firstOrNull { form ->
			text.startsWith(form, start) && !isWordCharAt(text, start + form.length)
		}
	}

	private fun compile(entries: List<MatchableEntry>, includeAllCaps: Boolean, includePlurals: Boolean): Compiled {
		cache?.let {
			if (it.entries === entries && it.includeAllCaps == includeAllCaps && it.includePlurals == includePlurals) return it
		}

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
					for (suffix in PLURAL_SUFFIXES) add(name + suffix, Owner(entry.entryId, name, MatchKind.PLURAL))
				}
			}
		}
		// Where one text is several kinds of variant (an entry named "BOB" and the caps of "Bob"),
		// only its most literal owners count.
		val resolved = owners.mapValues { (_, list) ->
			val best = list.minOf { it.kind }
			list.filter { it.kind == best }.distinctBy { it.entryId }
		}

		val formsByFirstChar = resolved.keys
			.sortedByDescending { it.length }
			.groupBy { it.first() }
		return Compiled(entries, includeAllCaps, includePlurals, formsByFirstChar, resolved).also { cache = it }
	}

	companion object {
		private val PLURAL_SUFFIXES = listOf("s", "es")

		// A match may not touch a letter, combining mark, digit or underscore in any script on either
		// side; punctuation and whitespace are fine. This is more permissive than a regex `\b`, which
		// fails when the name itself starts or ends with a non-word character (e.g. an alias "Mr. Smith").
		private val WORD_CATEGORY_GROUPS = setOf('L', 'M', 'N')

		// Kotlin has no character category for a code point outside the basic plane, so a surrogate pair
		// is checked with this single-character class. It only runs beside a candidate match.
		private val SUPPLEMENTARY_WORD_CHAR = Regex("""[\p{L}\p{M}\p{N}]""")

		private fun isWordChar(char: Char): Boolean =
			char == '_' || char.category.code[0] in WORD_CATEGORY_GROUPS

		/** Whether the code point ending just before [index] is a word character. */
		private fun isWordCharBefore(text: String, index: Int): Boolean {
			if (index == 0) return false
			val char = text[index - 1]
			if (char.isLowSurrogate() && index >= 2 && text[index - 2].isHighSurrogate()) {
				return SUPPLEMENTARY_WORD_CHAR.matches(text.substring(index - 2, index))
			}
			return isWordChar(char)
		}

		/** Whether the code point starting at [index] is a word character. */
		private fun isWordCharAt(text: String, index: Int): Boolean {
			if (index >= text.length) return false
			val char = text[index]
			if (char.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()) {
				return SUPPLEMENTARY_WORD_CHAR.matches(text.substring(index, index + 2))
			}
			return isWordChar(char)
		}
	}
}
