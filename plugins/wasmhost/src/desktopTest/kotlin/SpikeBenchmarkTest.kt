import com.darkrockstudios.apps.hammer.plugins.wasmhost.DEFAULT_MAX_MEMORY_PAGES
import com.darkrockstudios.apps.hammer.plugins.wasmhost.ExtismPlugin
import com.darkrockstudios.apps.hammer.plugins.wasmhost.PAGES_PER_MIB
import com.darkrockstudios.apps.hammer.plugins.wasmhost.PluginException
import com.darkrockstudios.apps.hammer.plugins.wasmhost.platformCompiler
import io.github.charlietap.chasm.embedding.dsl.imports
import io.github.charlietap.chasm.embedding.instance
import io.github.charlietap.chasm.embedding.invoke
import io.github.charlietap.chasm.embedding.module
import io.github.charlietap.chasm.embedding.shapes.expect
import io.github.charlietap.chasm.embedding.store
import io.github.charlietap.chasm.host.HostFunction
import io.github.charlietap.chasm.host.writeI64
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.io.File
import kotlin.random.Random
import kotlin.time.measureTime

/**
 * Timings for the runtime plugin spike. Runs only with HAMMER_WASM_BENCH=1; the plugins built in a
 * hammer-plugins checkout and the hammer-plugin-development beside it are used when HAMMER_PLUGINS
 * points at the first.
 */
@EnabledIfEnvironmentVariable(named = "HAMMER_WASM_BENCH", matches = "1")
class SpikeBenchmarkTest {

	private val novel: String = buildNovel()
	private val official = System.getenv("HAMMER_PLUGINS")?.let(::File)
	private val development = official?.resolveSibling("hammer-plugin-development")

	@Test
	fun `interpreter speed with and without fuel checks`() {
		val iterations = 20_000_000L
		val instrumented = ExtismPlugin(testPlugin("count"), compiler = null)
		instrumented.call("run", iterations.toLittleEndian(), Long.MAX_VALUE)
		val fuelled = measureTime { instrumented.call("run", iterations.toLittleEndian(), Long.MAX_VALUE) }

		val store = store()
		val raw = runBlocking {
			instance(
				store,
				module(testPlugin("count")).expect("decode"),
			imports(store) {
				function {
					moduleName = "extism:host/env"
					entityName = "input_load_u64"
					type {
						params { i64() }
						results { i64() }
					}
					reference(HostFunction { _, results -> results.writeI64(0, iterations) })
				}
			},
			)
		}.expect("instantiate")
		invoke(raw, "run")
		val bare = measureTime { invoke(raw, "run") }

		println("count to $iterations: bare $bare, with fuel $fuelled")
	}

	@Test
	fun `a novel through a WAT plugin a byte at a time`() {
		listOf(false, true).forEach { compile ->
			val plugin = ExtismPlugin(testPlugin("upper"), compiler = platformCompiler().takeIf { compile })
			val input = novel.encodeToByteArray()
			plugin.call("run", "warm up".encodeToByteArray(), FUEL)

			val time = measureTime { plugin.call("run", input, FUEL) }
			println("upper.wat ${engine(plugin)} on ${input.size} bytes: $time")
		}
	}

	@Test
	fun `upper-casing a novel`() {
		val input = novel.encodeToByteArray()
		compare(
			"upper", input, "run",
			dev(
				"c/upper/build/upper.wasm",
				"assemblyscript/upper/build/upper.wasm",
				"rust/upper/build/upper.wasm",
				"go/upper/build/upper.wasm",
				"zig/upper/build/upper.wasm",
				"kotlin/upper/build/compileSync/wasmWasi/main/developmentExecutable/kotlin/upper.wasm",
				"kotlin/upper/build/compileSync/wasmWasi/main/productionExecutable/optimized/upper.wasm",
			),
		)
	}

	@Test
	fun `a word count export of a novel`() {
		val scenes = novel.chunked(novel.length / SCENES).joinToString(",") { "\"${it.replace("\n", "\\n")}\"" }
		val request = """{"format":"x","projectName":"Novel","language":"en","chapters":[{"name":"One","scenes":[$scenes]}],""" +
			""""settings":{"perScene":true,"heading":"Word count"}}"""
		compare(
			"word count", request.encodeToByteArray(), "export",
			dev(
				"c/wordfreq/build/wordfreq.wasm",
				"assemblyscript/wordfreq/build/wordfreq.wasm",
				"rust/wordfreq/build/wordfreq.wasm",
				"go/wordfreq/build/wordfreq.wasm",
				"zig/wordfreq/build/wordfreq.wasm",
				"kotlin/wordfreq/build/compileSync/wasmWasi/main/productionExecutable/optimized/wordfreq.wasm",
				"assemblyscript/wordcount/build/wordcount.wasm",
				"rust/wordcount/build/wordcount.wasm",
				"go/wordcount/build/wordcount.wasm",
				"zig/wordcount/build/wordcount.wasm",
				"kotlin/wordcount/build/compileSync/wasmWasi/main/developmentExecutable/kotlin/wordcount.wasm",
				"kotlin/wordcount/build/compileSync/wasmWasi/main/productionExecutable/optimized/wordcount.wasm",
			),
		)
	}

	@Test
	fun `a style report on a novel, counted afresh`() {
		val scenes = novel.chunked(novel.length / SCENES)
		val nodes = scenes.indices.joinToString(",") { """{"id":${it + 1},"name":"Scene ${it + 1}","kind":"scene","children":[]}""" }
		val dispatch = ExtismPlugin.UserFunction("hammer_dispatch", params = 1, returnsValue = true) { args ->
			val request = read(args[0]).decodeToString()
			val reply = if ("scene.tree" in request) {
				"""{"output":{"nodes":[$nodes]}}"""
			} else if ("project.info" in request) {
				"""{"output":{"language":"en"}}"""
			} else {
				val id = Regex("\"id\":(\\d+)").find(request)!!.groupValues[1].toInt()
				"""{"output":{"markdown":"${scenes[id - 1].replace("\n", "\\n")}"}}"""
			}
			write(reply.encodeToByteArray())
		}
		compare(
			"style", """{"action":"report","project":"Novel","settings":{}}""".encodeToByteArray(), "action",
			listOfNotNull(official?.resolve("style/build/style.wasm")) + dev(
				"assemblyscript/style/build/style.wasm",
				"rust/style/build/style.wasm",
				"go/style/build/style.wasm",
				"zig/style/build/style.wasm",
				"kotlin/style/build/compileSync/wasmWasi/main/productionExecutable/optimized/style.wasm",
			),
			userFunctions = listOf(dispatch, noCacheGet, noCacheSet, styleResources, noProgress),
			size = novel.length,
		)
	}

	@Test
	fun `a grammar check of a chapter`() {
		val paragraphs = novel.split("\n\n").take(PARAGRAPHS).joinToString(",") { "\"${it.trim()}\"" }
		val request = """{"diagnostics":"grammar","paragraphs":[$paragraphs],"language":"en","project":"Novel","settings":{},"locale":null}"""
		compare(
			"grammar", request.encodeToByteArray(), "diagnose",
			listOfNotNull(official?.resolve("harper-grammar/build/package/plugin.wasm")),
			userFunctions = listOf(noDispatch, noCacheGet, noCacheSet, noProgress, noResource),
			maxMemoryPages = HARPER_MEMORY_PAGES,
		)
	}

	/**
	 * Loads each built plugin, warms it up, and prints its load time and best of three runs, or how it
	 * failed.
	 */
	private fun compare(
		task: String,
		input: ByteArray,
		function: String,
		builds: List<File>,
		userFunctions: List<ExtismPlugin.UserFunction> = listOf(noDispatch, noCacheGet, noCacheSet),
		size: Int = input.size,
		maxMemoryPages: Int = DEFAULT_MAX_MEMORY_PAGES,
	) {
		builds.forEach { build ->
			val wasm = build.takeIf { it.exists() } ?: return@forEach println("$build not built; skipped")
			listOf(false, true).forEach { compile ->
				lateinit var plugin: ExtismPlugin
				val load = measureTime {
					plugin = ExtismPlugin(
						wasm.readBytes(), userFunctions, maxMemoryPages = maxMemoryPages, compiler = platformCompiler().takeIf { compile },
						log = { _, message -> println("  $build says: $message") },
					)
				}
				val first: kotlin.time.Duration
				val best = try {
					first = measureTime { plugin.call(function, input, FUEL) }
					(1..3).minOf { measureTime { plugin.call(function, input, FUEL) } }
				} catch (e: PluginException) {
					return@forEach println("$task, $build ${engine(plugin)} failed: ${e.message}")
				}
				println("$task, $build (${wasm.length() / 1024} KB) ${engine(plugin)}: load $load, first $first, best $best on ${size / 1024} KB")
			}
		}
	}

	private fun engine(plugin: ExtismPlugin) = if (plugin.compiled) "compiled" else "interpreted"

	/** Builds in hammer-plugin-development, none when HAMMER_PLUGINS is not set. */
	private fun dev(vararg paths: String): List<File> = development?.let { root -> paths.map(root::resolve) }.orEmpty()

	/** Plugins that call back into Hammer get an error reply, which they are written to tolerate. */
	private val noDispatch = ExtismPlugin.UserFunction("hammer_dispatch", params = 1, returnsValue = true) {
		write("""{"error":{"kind":"NotFound","message":"benchmark"}}""".encodeToByteArray())
	}

	/** The C style report's word lists, read from its resources/ in hammer-plugins; 0 for a missing one. */
	private val styleResources = ExtismPlugin.UserFunction("hammer_resource", params = 1, returnsValue = true) { args ->
		val file = File(official, "style/resources/" + read(args[0]).decodeToString())
		if (file.isFile) write(file.readBytes()) else 0
	}

	private val noProgress = ExtismPlugin.UserFunction("hammer_progress", params = 1, returnsValue = false) { 0 }
	private val noResource = ExtismPlugin.UserFunction("hammer_resource", params = 1, returnsValue = true) { 0 }

	private val noCacheGet = ExtismPlugin.UserFunction("hammer_cache_get", params = 1, returnsValue = true) { 0 }
	private val noCacheSet = ExtismPlugin.UserFunction("hammer_cache_set", params = 2, returnsValue = false) { 0 }

	private fun buildNovel(): String {
		val words = listOf(
			"the", "storm", "came", "early", "that", "year", "and", "Alice", "ran", "for", "lighthouse",
			"keeper", "of", "salt", "wind", "harbor", "boats", "night", "she", "said", "nothing", "sea",
		)
		val random = Random(42)
		return buildString {
			repeat(NOVEL_WORDS) { i ->
				append(words[random.nextInt(words.size)])
				append(if (i % 17 == 16) ".\n\n" else " ")
			}
		}
	}

	private companion object {
		const val NOVEL_WORDS = 100_000
		const val SCENES = 60
		const val FUEL = 5_000_000_000L
		const val PARAGRAPHS = 300

		// Harper's manifest asks for 256 MiB of linear memory.
		const val HARPER_MEMORY_PAGES = 256 * PAGES_PER_MIB
	}
}
