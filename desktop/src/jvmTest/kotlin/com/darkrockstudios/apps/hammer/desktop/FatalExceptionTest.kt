package com.darkrockstudios.apps.hammer.desktop

import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class FatalExceptionTest {

	private fun failureAt(className: String, cause: Throwable = SecurityException("Could not lock User prefs.")) =
		cause.apply { stackTrace = arrayOf(StackTraceElement(className, "lockFile", null, -1)) }

	@Test
	fun `a failed prefs sync is not fatal`() {
		assertTrue(isPrefsSyncFailure(failureAt("java.util.prefs.FileSystemPreferences")))
	}

	@Test
	fun `other security failures are fatal`() {
		assertFalse(isPrefsSyncFailure(failureAt("com.example.Thing")))
	}

	@Test
	fun `other exceptions from prefs are fatal`() {
		assertFalse(isPrefsSyncFailure(failureAt("java.util.prefs.FileSystemPreferences", IllegalStateException("boom"))))
	}

	@Test
	fun `exits normally when exit returns`() {
		var exitCode: Int? = null
		var halted = false

		terminate(1, haltAfter = 50.milliseconds, exit = { exitCode = it }, halt = { halted = true })
		Thread.sleep(200)

		assertEquals(1, exitCode)
		assertFalse(halted)
	}

	@Test
	fun `halts when exit never returns`() {
		val halted = CountDownLatch(1)
		val neverReturns = CountDownLatch(1)

		val caller = Thread {
			terminate(1, haltAfter = 50.milliseconds, exit = { neverReturns.await() }, halt = { halted.countDown() })
		}.apply { isDaemon = true; start() }

		assertTrue(halted.await(2, TimeUnit.SECONDS), "halt was never called")
		neverReturns.countDown()
		caller.join(1000)
	}
}
