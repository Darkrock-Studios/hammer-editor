package com.darkrockstudios.apps.hammer.desktop

import kotlin.system.exitProcess
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * `java.util.prefs` syncs its backing files on its own timer and again in a shutdown hook. When the
 * home directory isn't writable the sync throws on those JDK threads, which costs us nothing: Hammer
 * keeps its settings elsewhere.
 */
internal fun isPrefsSyncFailure(throwable: Throwable): Boolean =
	throwable is SecurityException && throwable.stackTrace.firstOrNull()?.className?.startsWith("java.util.prefs.") == true

/**
 * Ends the process with [code]. A normal exit blocks forever when this runs on a shutdown hook thread
 * or while a hook is already running, which leaves a windowless process holding the app lock, so the
 * watchdog halts if [exit] hasn't ended the process within [haltAfter].
 */
internal fun terminate(
	code: Int,
	haltAfter: Duration = HALT_AFTER,
	exit: (Int) -> Unit = { exitProcess(it) },
	halt: (Int) -> Unit = { Runtime.getRuntime().halt(it) },
) {
	val watchdog = Thread {
		try {
			Thread.sleep(haltAfter.inWholeMilliseconds)
			halt(code)
		} catch (_: InterruptedException) {
		}
	}.apply {
		name = "Fatal exit watchdog"
		isDaemon = true
		start()
	}
	exit(code)
	watchdog.interrupt()
}

private val HALT_AFTER = 5.seconds
