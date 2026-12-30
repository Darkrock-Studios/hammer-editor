package com.darkrockstudios.apps.hammer.project

/**
 * Whether apps can use this as a name in the TOML files they keep. TOML changes a control character or half a
 * surrogate pair when it is written, so two names can become one, and then the file can't be read again.
 */
internal fun String.isTomlSafeName(): Boolean =
	none { it.isISOControl() } && encodeToByteArray().decodeToString() == this
