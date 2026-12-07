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
 * Plain string comparison, not a regex: on Kotlin/Native a lookbehind holding a Unicode property class
 * is quadratic in the text's length, which made a long scene take minutes to match on iOS. This stays
 * linear in the text.
 */
class WholeWordCaseSensitiveMatcher : NameMatcher {

	private class Owner(val entryId: Int, val form: String, val kind: MatchKind)

	/** A text to look for, and the entries a match of it counts for. */
	private class Form(val text: String, val owners: List<Owner>)

	private class Compiled(
		val entries: List<MatchableEntry>,
		val includeAllCaps: Boolean,
		val includePlurals: Boolean,
		/** Every form, keyed by its first character, longest first. */
		val formsByFirstChar: Map<Char, List<Form>>,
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

		val formsByFirstChar = compile(entries, includeAllCaps, includePlurals).formsByFirstChar

		val hits = mutableListOf<MatchHit>()
		var start = 0
		while (start < text.length) {
			val form = matchAt(text, start, formsByFirstChar)
			form?.owners?.forEach { owner ->
				hits.add(MatchHit(owner.entryId, owner.form, start until start + form.text.length, owner.kind))
			}
			start += form?.text?.length ?: 1
		}
		return hits
	}

	/** The longest form that starts at [start] as a whole word, or null. */
	private fun matchAt(text: String, start: Int, formsByFirstChar: Map<Char, List<Form>>): Form? {
		val candidates = formsByFirstChar[text[start]] ?: return null
		if (isWordCharBefore(text, start)) return null
		return candidates.firstOrNull { form ->
			text.startsWith(form.text, start) && !isWordCharAt(text, start + form.text.length)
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
		val forms = owners.map { (text, list) ->
			val best = list.minOf { it.kind }
			Form(text, list.filter { it.kind == best }.distinctBy { it.entryId })
		}

		val formsByFirstChar = forms
			.sortedByDescending { it.text.length }
			.groupBy { it.text.first() }
		return Compiled(entries, includeAllCaps, includePlurals, formsByFirstChar).also { cache = it }
	}

	companion object {
		private val PLURAL_SUFFIXES = listOf("s", "es")

		// Kotlin has no character category for a code point outside the basic plane, so a surrogate pair
		// is checked with this single-character class. It only runs beside a candidate match.
		private val SUPPLEMENTARY_WORD_CHAR = Regex("""[\p{L}\p{M}\p{N}]""")

		// A match may not touch a letter, combining mark, digit or underscore in any script on either
		// side; punctuation and whitespace are fine. This is more permissive than a regex `\b`, which
		// fails when the name itself starts or ends with a non-word character (e.g. an alias "Mr. Smith").
		private fun isWordChar(char: Char): Boolean = when (char.category.code[0]) {
			'L', 'M', 'N' -> true
			else -> char == '_'
		}

		/** Whether the code point ending just before [index] is a word character. */
		private fun isWordCharBefore(text: String, index: Int): Boolean {
			if (index == 0) return false
			val isPair = index >= 2 && text[index - 1].isLowSurrogate() && text[index - 2].isHighSurrogate()
			return isWordCharAt(text, if (isPair) index - 2 else index - 1)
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
