import com.darkrockstudios.apps.hammer.plugins.wasmhost.ExtismPlugin
import com.darkrockstudios.apps.hammer.plugins.wasmhost.PluginException
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.posix.getenv
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/** The host and its limits hold on Kotlin/Native, where modules are always interpreted. */
class IosPluginTest {

	@Test
	fun aPluginTransformsItsInput() {
		val plugin = ExtismPlugin(fixture("upper"))

		assertFalse(plugin.compiled)
		assertEquals("CALL ME ISHMAEL.", plugin.call("run", "Call me Ishmael.".encodeToByteArray(), FUEL).decodeToString())
	}

	@Test
	fun aPluginCallsHostFunctions() {
		val reverse = ExtismPlugin.UserFunction("hammer_dispatch", params = 1, returnsValue = true) { args ->
			write(read(args[0]).reversedArray())
		}
		val plugin = ExtismPlugin(fixture("dispatch_echo"), listOf(reverse))

		assertEquals("cba", plugin.call("run", "abc".encodeToByteArray(), FUEL).decodeToString())
	}

	@Test
	fun aPluginThatNeverReturnsRunsOutOfFuel() {
		val plugin = ExtismPlugin(fixture("spin"))

		assertFailsWith<PluginException> { plugin.call("run", ByteArray(0), 100_000) }
	}

	@Test
	fun recursionRunsOutOfStackRatherThanCrashing() {
		val plugin = ExtismPlugin(fixture("recurse"))

		val error = assertFailsWith<PluginException> { plugin.call("run", ByteArray(0), Long.MAX_VALUE) }

		assertEquals("Plugin ran out of stack in run", error.message)
	}

	@Test
	fun gcObjectsCannotGrowPastTheCap() {
		val plugin = ExtismPlugin(fixture("gc_heap"), maxGuestHeapBytes = 4L * 1024 * 1024)

		val error = assertFailsWith<PluginException> { plugin.call("hoard", ByteArray(0), FUEL) }

		assertEquals("Plugin ran out of memory in hoard", error.message)
	}

	// Set by the test task, since native test binaries have no classpath.
	@OptIn(ExperimentalForeignApi::class)
	private fun fixture(name: String): ByteArray {
		val directory = requireNotNull(getenv("HAMMER_TEST_PLUGINS")?.toKString()) { "HAMMER_TEST_PLUGINS is not set" }
		return FileSystem.SYSTEM.read(directory.toPath() / "$name.wasm") { readByteArray() }
	}

	private companion object {
		const val FUEL = 10_000_000L
	}
}
