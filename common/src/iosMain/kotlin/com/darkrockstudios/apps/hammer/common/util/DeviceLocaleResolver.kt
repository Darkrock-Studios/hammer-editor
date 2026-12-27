package com.darkrockstudios.apps.hammer.common.util

import platform.Foundation.NSLocale
import platform.Foundation.preferredLanguages

actual class DeviceLocaleResolver {
	actual fun getCurrentLocale(): Locale {
		// Not currentLocale, whose language is one the app bundle declares, rather than the one the UI shows.
		return Locale.forLanguageTag(NSLocale.preferredLanguages.firstOrNull() as? String ?: "en")
	}
}