package com.darkrockstudios.apps.hammer.common

import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import io.github.aakira.napier.Antilog
import io.github.aakira.napier.LogLevel
import io.github.aakira.napier.Napier
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class KermitToNapierTest {
	private data class Entry(val level: LogLevel, val tag: String?, val throwable: Throwable?, val message: String?)

	private val entries = mutableListOf<Entry>()
	private val antilog = object : Antilog() {
		override fun performLog(priority: LogLevel, tag: String?, throwable: Throwable?, message: String?) {
			entries += Entry(priority, tag, throwable, message)
		}
	}
	private val originalWriters = Logger.config.logWriterList

	@BeforeTest
	fun install() {
		Napier.base(antilog)
		routeKermitToNapier()
	}

	@AfterTest
	fun restore() {
		Napier.takeLogarithm(antilog)
		Logger.setLogWriters(originalWriters)
	}

	@Test
	fun `A Kermit message reaches Napier with its level and tag and throwable`() {
		val error = IllegalStateException("no provider")

		Logger.withTag("PlatformSpellChecker").w("timed out", error)

		assertEquals(listOf(Entry(LogLevel.WARNING, "PlatformSpellChecker", error, "timed out")), entries)
	}

	@Test
	fun `Every Kermit severity keeps its level`() {
		val levels = mapOf(
			Severity.Verbose to LogLevel.VERBOSE,
			Severity.Debug to LogLevel.DEBUG,
			Severity.Info to LogLevel.INFO,
			Severity.Warn to LogLevel.WARNING,
			Severity.Error to LogLevel.ERROR,
			Severity.Assert to LogLevel.ASSERT,
		)

		Severity.entries.forEach { Logger.log(it, "tag", null, it.name) }

		assertEquals(levels, entries.associate { Severity.valueOf(it.message!!) to it.level })
	}

	@Test
	fun `Kermit no longer writes to its default writers`() {
		assertEquals(emptyList(), originalWriters.filter { it in Logger.config.logWriterList })
	}
}
