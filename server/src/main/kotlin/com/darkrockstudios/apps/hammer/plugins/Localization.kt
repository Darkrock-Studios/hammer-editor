package com.darkrockstudios.apps.hammer.plugins

import com.darkrockstudios.apps.hammer.utilities.ResUtils
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.util.*
import org.jetbrains.annotations.PropertyKey
import java.text.MessageFormat
import java.util.*

const val DEFAULT_RESOURCE_BUNDLE = "i18n.Messages"

/** A key into the default message bundle. */
class R(@PropertyKey(resourceBundle = DEFAULT_RESOURCE_BUNDLE) val key: String)

class Localization(
	private val supportedLocales: List<Locale>,
	private val defaultLocale: Locale,
	private val bundle: String = DEFAULT_RESOURCE_BUNDLE,
) {
	init {
		require(defaultLocale in supportedLocales) { "default locale must be one of the supported locales" }
	}

	fun negotiate(acceptLanguage: String?): Locale {
		val ranges = try {
			acceptLanguage?.let { Locale.LanguageRange.parse(it) }
		} catch (_: IllegalArgumentException) {
			null
		} ?: emptyList()

		// Zero-weight ranges (q=0) exclude locales, they never select one. The JDK matchers
		// mishandle them alongside other ranges, so matching is done here.
		val exclusions = ranges.filter { it.weight <= 0.0 }.map { it.range }
		val available = supportedLocales
			.map { it to it.toLanguageTag().lowercase() }
			.filter { (_, tag) -> exclusions.none { tag.isWithin(it) } }

		// Ranges are tried in priority order. A specific range (de-DE) falls back to its
		// parent (de), and a broad range (pt) matches a regional locale (pt_BR).
		for (range in ranges) {
			if (range.weight <= 0.0 || "*" in range.range) continue
			var prefix = range.range
			while (true) {
				available.firstOrNull { (_, tag) -> tag == prefix }?.let { return it.first }
				val cut = prefix.lastIndexOf('-')
				if (cut < 0) break
				prefix = prefix.substring(0, cut)
			}
			available.firstOrNull { (_, tag) -> tag.isWithin(range.range) }?.let { return it.first }
		}
		return defaultLocale
	}

	private fun String.isWithin(range: String) = this == range || startsWith("$range-")

	/** A locale bundle has no parent to inherit from, so keys its translation lacks resolve against English. */
	fun translate(locale: Locale, key: String, args: List<Any>): String {
		val message = try {
			ResourceBundle.getBundle(bundle, locale).getString(key)
		} catch (e: MissingResourceException) {
			if (locale.language == Locale.ENGLISH.language) throw e
			ResourceBundle.getBundle(bundle, Locale.ENGLISH).getString(key)
		}
		return if (args.isEmpty()) message else MessageFormat(message, locale).format(args.toTypedArray())
	}

	fun translate(locale: Locale, key: String, vararg args: Any): String = translate(locale, key, args.asList())
}

private val LocalizationKey = AttributeKey<Localization>("Localization")

fun Application.configureLocalization() {
	// ResourceBundle falls back to the JVM default locale for languages we don't ship.
	Locale.setDefault(Locale.ENGLISH)
	attributes.put(LocalizationKey, Localization(ResUtils.getTranslatedLocales(), Locale.ENGLISH))
}

val ApplicationCall.locale: Locale
	get() = application.attributes[LocalizationKey].negotiate(request.acceptLanguage())

fun ApplicationCall.t(r: R, args: List<Any>): String =
	application.attributes[LocalizationKey].translate(locale, r.key, args)

fun ApplicationCall.t(r: R, vararg args: Any): String = t(r, args.asList())
