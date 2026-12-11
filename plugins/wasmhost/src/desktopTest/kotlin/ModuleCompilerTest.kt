import com.darkrockstudios.apps.hammer.plugins.wasmhost.CompiledLoad
import com.darkrockstudios.apps.hammer.plugins.wasmhost.ExtismPlugin
import com.darkrockstudios.apps.hammer.plugins.wasmhost.ModuleCompiler
import com.darkrockstudios.apps.hammer.plugins.wasmhost.PluginException
import com.darkrockstudios.apps.hammer.plugins.wasmhost.platformCompiler
import io.github.charlietap.chasm.embedding.module
import io.github.charlietap.chasm.embedding.shapes.expect
import io.github.charlietap.chasm.embedding.store
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.days
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** How ExtismPlugin uses a compiler, with the interpreter standing in for one, and chasm's own on the JVM. */
class ModuleCompilerTest {

	private val logged = mutableListOf<String>()
	private val logging: (ExtismPlugin.LogLevel, String) -> Unit = { _, message -> logged += message }

	private val interpreting = ModuleCompiler { wasm, config ->
		CompiledLoad.Loaded(runBlocking { module(wasm) }.expect("decodes"), store(config))
	}

	@Test
	fun `a module the compiler loads runs as compiled`() {
		val plugin = ExtismPlugin(testPlugin("upper"), log = logging, compiler = interpreting)

		assertTrue(plugin.compiled)
		assertEquals("CALL ME.", plugin.call("run", "Call me.".encodeToByteArray(), FUEL).decodeToString())
		assertEquals(emptyList(), logged)
	}

	@Test
	fun `a module the compiler refuses runs interpreted, with a warning`() {
		val refusing = ModuleCompiler { _, _ -> CompiledLoad.Refused("test") }
		val plugin = ExtismPlugin(testPlugin("upper"), log = logging, compiler = refusing)

		assertFalse(plugin.compiled)
		assertEquals(listOf("Running interpreted, as its code could not be compiled: test"), logged)
		assertEquals("CALL ME.", plugin.call("run", "Call me.".encodeToByteArray(), FUEL).decodeToString())
	}

	@Test
	fun `a compiled module failing to start for its own reasons is not retried interpreted`() {
		val error = assertThrows<PluginException> { ExtismPlugin(testPlugin("start_spin"), log = logging, compiler = interpreting) }

		assertEquals("Plugin ran out of fuel starting up", error.message)
		assertEquals(emptyList(), logged)
	}

	@Test
	fun `without a compiler a module is interpreted`() {
		assertFalse(ExtismPlugin(testPlugin("upper"), compiler = null).compiled)
	}

	@Test
	fun `the JVM compiler runs a module as class files`() {
		val plugin = ExtismPlugin(testPlugin("upper"), log = logging, compiler = platformCompiler())

		assertTrue(plugin.compiled, logged.joinToString())
		assertEquals("CALL ME.", plugin.call("run", "Call me.".encodeToByteArray(), FUEL).decodeToString())
	}

	@Test
	fun `a cached module loads from its jar without compiling again`(@TempDir cache: File) {
		val compiler = platformCompiler(cache.toOkioPath())
		ExtismPlugin(testPlugin("upper"), log = logging, compiler = compiler)
		val jars = cache.listFiles()!!.filter { it.extension == "jar" }
		val written = jars.single().lastModified()

		val plugin = ExtismPlugin(testPlugin("upper"), log = logging, compiler = compiler)

		assertTrue(plugin.compiled, logged.joinToString())
		assertEquals(written, jars.single().lastModified())
		assertEquals("CALL ME.", plugin.call("run", "Call me.".encodeToByteArray(), FUEL).decodeToString())
	}

	@Test
	fun `compiling removes code compiled long before`(@TempDir cache: File) {
		val compiler = platformCompiler(cache.toOkioPath())
		ExtismPlugin(testPlugin("upper"), log = logging, compiler = compiler)
		val old = cache.listFiles()!!.single { it.extension == "jar" }
		old.setLastModified(System.currentTimeMillis() - 8.days.inWholeMilliseconds)

		ExtismPlugin(testPlugin("count"), log = logging, compiler = compiler)

		assertFalse(old.exists())
		assertEquals(1, cache.listFiles()!!.count { it.extension == "jar" })
	}

	@Test
	fun `compiling keeps recent code, which another process may be using`(@TempDir cache: File) {
		val compiler = platformCompiler(cache.toOkioPath())
		ExtismPlugin(testPlugin("upper"), log = logging, compiler = compiler)

		ExtismPlugin(testPlugin("count"), log = logging, compiler = compiler)

		assertEquals(2, cache.listFiles()!!.count { it.extension == "jar" })
	}

	private companion object {
		const val FUEL = 100_000_000L
	}
}
