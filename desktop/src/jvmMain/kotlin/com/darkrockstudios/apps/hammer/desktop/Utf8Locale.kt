package com.darkrockstudios.apps.hammer.desktop

import com.darkrockstudios.apps.hammer.common.HostOs
import com.darkrockstudios.apps.hammer.common.hostOs
import com.sun.jna.Native

/**
 * Java fixes the encoding of file names from the locale as it starts, and nothing set later changes
 * it (`-Dsun.jnu.encoding` is ignored). Started without a UTF-8 locale, as MCP clients start stdio
 * servers and as systemd and cron start jobs, every path with a non-ASCII character is unreadable,
 * including the `꞉` that stands in for a colon in chapter folder names. So on Linux, Hammer replaces
 * itself with a fresh start under a UTF-8 `LC_CTYPE`.
 */
internal fun relaunchUnderUtf8LocaleIfNeeded() {
	if (!needsUtf8Relaunch(hostOs, System.getProperty("sun.jnu.encoding"), System.getenv(RELAUNCHED_ENV) != null)) return
	@Suppress("TooGenericExceptionCaught") // any failure leaves Hammer running as it is, which is no worse
	try {
		val libc = Native.load("c", LibC::class.java)
		val locale = UTF8_LOCALES.firstOrNull { libc.hasLocale(it) } ?: return
		val env = buildMap {
			put("LC_CTYPE", locale)
			// LC_ALL outranks LC_CTYPE. Left unset, the user's LANG keeps the language and formats.
			if (!System.getenv("LC_ALL").isNullOrEmpty()) put("LC_ALL", locale)
			put(RELAUNCHED_ENV, "1")
		}
		val failure = execSelf(env, libc)
		System.err.println("Hammer could not restart under $locale ($failure)")
	} catch (t: Throwable) {
		System.err.println("Hammer could not restart under a UTF-8 locale: $t")
	}
}

/** [alreadyRelaunched] stops a loop if the restart is somehow no better off. */
internal fun needsUtf8Relaunch(os: HostOs, fileNameEncoding: String?, alreadyRelaunched: Boolean): Boolean =
	os == HostOs.Linux &&
		!alreadyRelaunched &&
		fileNameEncoding != null &&
		!fileNameEncoding.equals("UTF-8", ignoreCase = true)

/** Whether [name] is installed, found by switching to it and back. */
private fun LibC.hasLocale(name: String): Boolean {
	val current = setlocale(LC_CTYPE, null) ?: return false
	val found = setlocale(LC_CTYPE, name) != null
	setlocale(LC_CTYPE, current)
	return found
}

// C.UTF-8 is missing from glibc before 2.35 on some distributions, such as RHEL.
private val UTF8_LOCALES = listOf("C.UTF-8", "en_US.UTF-8")
private const val LC_CTYPE = 0
private const val RELAUNCHED_ENV = "HAMMER_UTF8_RELAUNCHED"
