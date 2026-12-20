package com.darkrockstudios.apps.hammer.common.spellcheck

import com.darkrockstudios.apps.hammer.common.util.DeviceLocaleResolver
import com.darkrockstudios.apps.hammer.common.util.Locale

actual class LanguageUtil {
	actual fun getCurrentLocale(): Locale = DeviceLocaleResolver().getCurrentLocale()
}
