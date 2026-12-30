package com.darkrockstudios.apps.hammer.common

import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import io.github.aakira.napier.LogLevel
import io.github.aakira.napier.Napier

/**
 * Sends the logs of libraries that use Kermit to Napier, and so to the log file. Kermit's own
 * desktop writer prints to stdout, which carries JSON and MCP messages in the command line modes.
 */
fun routeKermitToNapier() = Logger.setLogWriters(NapierLogWriter)

private object NapierLogWriter : LogWriter() {
	override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) {
		Napier.log(severity.toNapierLevel(), tag, throwable, message)
	}
}

private fun Severity.toNapierLevel(): LogLevel = when (this) {
	Severity.Verbose -> LogLevel.VERBOSE
	Severity.Debug -> LogLevel.DEBUG
	Severity.Info -> LogLevel.INFO
	Severity.Warn -> LogLevel.WARNING
	Severity.Error -> LogLevel.ERROR
	Severity.Assert -> LogLevel.ASSERT
}
