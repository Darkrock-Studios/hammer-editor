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

		// Ranges are tried in priority order. Lookup matches a more specific range
		// (de-DE) to a broader locale (de), filtering a broader range (pt) to a regional one (pt_BR).
		// Zero-weight ranges (q=0) are exclusions, so they take part in every match.
		val exclusions = ranges.filter { it.weight <= 0.0 }
		for (range in ranges) {
			if (range.weight <= 0.0 || range.range == "*") continue
			val candidates = listOf(range) + exclusions
			val match = Locale.lookup(candidates, supportedLocales) ?: Locale.filter(candidates, supportedLocales).firstOrNull()
			if (match != null) return match
		}
		return defaultLocale
	}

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
