package com.darkrockstudios.apps.hammer.common.data.references

import com.darkrockstudios.apps.hammer.common.util.Locale

/**
 * Endings that make a plural when added to a name, by language. A language missing here matches
 * names and aliases exactly; one whose plurals change the stem rather than add to it belongs nowhere here.
 */
private val PLURAL_ENDINGS: Map<String, List<String>> = mapOf(
	"en" to listOf("s", "es"),
)

/** The plural endings for a project written in [languageTag] (BCP 47); none when the language is unset. */
fun pluralEndingsFor(languageTag: String?): List<String> {
	if (languageTag.isNullOrBlank()) return emptyList()
	val language = Locale.forLanguageTag(languageTag).language ?: return emptyList()
	return PLURAL_ENDINGS[language].orEmpty()
}
