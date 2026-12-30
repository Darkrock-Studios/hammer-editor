import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectSyncGateRepository
import com.darkrockstudios.apps.hammer.common.dependencyinjection.DISPATCHER_IO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import org.koin.core.qualifier.named
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import kotlin.concurrent.thread
import com.darkrockstudios.apps.hammer.operations.Access
import com.darkrockstudios.apps.hammer.operations.Base64Bytes
import com.darkrockstudios.apps.hammer.operations.OperationBytes
import com.darkrockstudios.apps.hammer.operations.OpenProject
import com.darkrockstudios.apps.hammer.operations.OperationRegistry
import com.darkrockstudios.apps.hammer.operations.OperationScope
import com.darkrockstudios.apps.hammer.operations.ProjectResolver
import com.darkrockstudios.apps.hammer.operations.cli.Dispatcher
import com.darkrockstudios.apps.hammer.operations.core.OPS_LIST
import com.darkrockstudios.apps.hammer.operations.core.OperationDescriptor
import com.darkrockstudios.apps.hammer.operations.core.coreOperations
import com.darkrockstudios.apps.hammer.operations.core.descriptor
import com.darkrockstudios.apps.hammer.operations.notFound
import com.darkrockstudios.apps.hammer.operations.operation
import com.darkrockstudios.apps.hammer.plugins.wasmhost.DEFAULT_MAX_KERNEL_BYTES
import com.darkrockstudios.apps.hammer.plugins.wasmhost.PluginCache
import com.darkrockstudios.apps.hammer.plugins.wasmhost.PluginException
import com.darkrockstudios.apps.hammer.plugins.wasmhost.PluginManifest
import com.darkrockstudios.apps.hammer.plugins.wasmhost.WasmPlugin
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.koin.core.context.GlobalContext
import org.koin.dsl.module
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WasmPluginTest {

	@Serializable
	data class Greeting(val name: String)

	@Serializable
	data class Reply(val text: String)

	private val greet = operation<Greeting, Reply>("greet", "", Access.Read, OperationScope.Content) {
		if (it.name.isBlank()) notFound("Nobody to greet")
		Reply("Hello, ${it.name}")
	}
	private val wave = operation<Greeting, Reply>("wave", "", Access.Read, OperationScope.Content) { Reply("~") }

	@Serializable
	class Upload(val name: String, @Serializable(with = Base64Bytes::class) val content: ByteArray)

	@Serializable
	class Download(val name: String, @Serializable(with = Base64Bytes::class) val content: ByteArray)

	private val upload = operation<Upload, Reply>(
		"upload",
		"",
		Access.Write,
		OperationScope.Content,
		bytes = OperationBytes.Input { input, bytes -> Upload(input.name, bytes) },
	) { Reply("${it.name}: ${it.content.joinToString(",")}") }

	// Gives as many bytes as the name is long, times 1024 when it starts with "k".
	private val download = operation<Greeting, Download>(
		"download",
		"",
		Access.Read,
		OperationScope.Content,
		bytes = OperationBytes.Output(of = { it.content }, without = { Download(it.name, ByteArray(0)) }),
	) {
		if (it.name.isBlank()) notFound("Nothing to download")
		val size = if (it.name.startsWith("k")) it.name.length * 1024 else it.name.length
		Download(it.name, ByteArray(size) { i -> (i % 3).toByte() })
	}

	@BeforeEach
	fun setUp() {
		GlobalContext.startKoin {
			modules(
				module {
					single { OperationRegistry(listOf(greet, wave, upload, download) + coreOperations().filter { it.name == OPS_LIST }, NoProjects, ::ProjectSyncGateRepository) }
					single<CoroutineContext>(named(DISPATCHER_IO)) { Dispatchers.IO }
				}
			)
		}
	}

	@AfterEach
	fun tearDown() {
		GlobalContext.stopKoin()
	}

	private val plugin = WasmPlugin(
		PluginManifest.parse(
			"""
			id = "echo"
			name = "Echo"
			version = "1.0.0"
			api = 1

			[permissions]
			operations = ["greet"]
			""".trimIndent()
		),
		{ testPlugin("dispatch_echo") },
	)

	private fun dispatch(request: String): JsonObject =
		Json.parseToJsonElement(plugin.callBlocking("run", request.encodeToByteArray()).decodeToString()).jsonObject

	@Test
	fun `permitted operations run`() {
		val reply = dispatch("""{"operation":"greet","input":{"name":"Ada"}}""")

		assertEquals("Hello, Ada", reply["output"]!!.jsonObject["text"]!!.jsonPrimitive.content)
	}

	@Test
	fun `operations the manifest does not list are refused`() {
		val reply = dispatch("""{"operation":"wave","input":{"name":"Ada"}}""")

		assertEquals(WasmPlugin.PERMISSION_DENIED, reply.errorKind())
	}

	@Test
	fun `operation failures come back as errors`() {
		assertEquals("NotFound", dispatch("""{"operation":"greet","input":{"name":""}}""").errorKind())
		assertEquals("InvalidInput", dispatch("""{"operation":"greet","input":{}}""").errorKind())
	}

	@Test
	fun `malformed requests come back as invalid input`() {
		assertEquals("InvalidInput", dispatch("not json").errorKind())
	}

	@Test
	fun `a module cannot re-enter itself`() {
		GlobalContext.stopKoin()
		val reenter = operation<Greeting, Reply>("greet", "", Access.Read, OperationScope.Content) {
			Reply(plugin.callBlocking("run", "{}".encodeToByteArray()).decodeToString())
		}
		GlobalContext.startKoin {
			modules(module { single { OperationRegistry(listOf(reenter), NoProjects, ::ProjectSyncGateRepository) } })
		}

		val error = assertThrows<PluginException> { dispatch("""{"operation":"greet","input":{"name":"Ada"}}""") }
		assertTrue("called again" in error.message!!)
	}

	@Test
	fun `a scope grants its operations and ops list shows only those`() {
		val dispatcher = FakeDispatcher()
		val call = caller(pluginGranted("\"content:read\""), dispatcher)

		assertEquals("Hello", call("greet")["output"]!!.jsonObject["text"]!!.jsonPrimitive.content)
		assertEquals(WasmPlugin.PERMISSION_DENIED, call("wave").errorKind())
		assertEquals(WasmPlugin.PERMISSION_DENIED, call("status").errorKind())
		assertEquals("NotFound", call("nothing").errorKind())

		val listed = call("ops.list")["output"]!!.jsonObject["operations"]!!.jsonArray
		assertEquals(listOf("greet", "ops.list"), listed.map { it.jsonObject["name"]!!.jsonPrimitive.content })
		assertEquals(listOf("greet"), dispatcher.dispatched)
	}

	@Test
	fun `destructive operations must be named`() {
		assertEquals(WasmPlugin.PERMISSION_DENIED, caller(pluginGranted("\"content:write\""), FakeDispatcher())("zap").errorKind())
		assertEquals("Hello", caller(pluginGranted("\"zap\""), FakeDispatcher())("zap")["output"]!!.jsonObject["text"]!!.jsonPrimitive.content)
	}

	@Test
	fun `writing a scene's prose must be named`() {
		val core = coreOperations().map { it.descriptor() }
		val scoped = FakeDispatcher(operations = core)
		assertEquals(WasmPlugin.PERMISSION_DENIED, caller(pluginGranted("\"content:write\""), scoped)("scene.append").errorKind())
		assertEquals(emptyList(), scoped.dispatched)

		val named = FakeDispatcher(operations = core)
		assertEquals("Hello", caller(pluginGranted("\"scene.append\""), named)("scene.append")["output"]!!.jsonObject["text"]!!.jsonPrimitive.content)
		assertEquals(listOf("scene.append"), named.dispatched)
	}

	@Test
	fun `a plugin never logs in, logs out, or syncs, whatever it was granted`() {
		val dispatcher = FakeDispatcher(operations = coreOperations().map { it.descriptor() })
		// Built directly, since a package asking for these is refused.
		val call = caller(pluginGranted("\"ops.list\", \"account:write\", \"account.login\", \"account.logout\", \"sync.run\""), dispatcher)

		listOf("account.login", "account.logout", "sync.run").forEach { name ->
			assertEquals(WasmPlugin.PERMISSION_DENIED, call(name).errorKind(), name)
		}
		val listed = call("ops.list")["output"]!!.jsonObject["operations"]!!.jsonArray
		assertEquals(listOf("ops.list"), listed.map { it.jsonObject["name"]!!.jsonPrimitive.content })
		assertEquals(emptyList(), dispatcher.dispatched)
	}

	@Test
	fun `a plugin may read the account`() {
		val dispatcher = FakeDispatcher(operations = coreOperations().map { it.descriptor() })
		val call = caller(pluginGranted("\"account:read\""), dispatcher)

		assertEquals("Hello", call("account.status")["output"]!!.jsonObject["text"]!!.jsonPrimitive.content)
		assertEquals("Hello", call("sync.status")["output"]!!.jsonObject["text"]!!.jsonPrimitive.content)
		assertEquals(listOf("account.status", "sync.status"), dispatcher.dispatched)
	}

	@Test
	fun `a failure reaching Hammer comes back to the module`() {
		val reply = caller(pluginGranted("\"greet\""), FakeDispatcher(IllegalStateException("Hammer is busy")))("greet")

		assertEquals(WasmPlugin.FAILED, reply.errorKind())
		assertEquals("Hammer is busy", reply["error"]!!.jsonObject["message"]!!.jsonPrimitive.content)
	}

	@Test
	fun `a module keeps values in its cache`() {
		val cached = WasmPlugin(
			PluginManifest.parse("id = \"cache\"\nname = \"Cache\"\nversion = \"1\"\napi = 1"),
			{ testPlugin("cache") },
			cache = PluginCache(FakeFileSystem(), "/cache/plugins/cache".toPath()),
		)
		fun get(key: String) = cached.callBlocking("get", key.encodeToByteArray()).decodeToString()

		assertEquals("", get("scene-1"))
		cached.callBlocking("set", "scene-1=412 words".encodeToByteArray())
		assertEquals("412 words", get("scene-1"))
		cached.callBlocking("set", "scene-1=".encodeToByteArray())
		assertEquals("", get("scene-1"))
	}

	@Test
	fun `without a cache every get misses`() {
		val uncached = WasmPlugin(
			PluginManifest.parse("id = \"cache\"\nname = \"Cache\"\nversion = \"1\"\napi = 1"),
			{ testPlugin("cache") },
		)
		uncached.callBlocking("set", "scene-1=412 words".encodeToByteArray())
		assertEquals("", uncached.callBlocking("get", "scene-1".encodeToByteArray()).decodeToString())
	}

	@Test
	fun `cancelling a call stops the module at once, and the next call runs`() = runBlocking {
		val counter = WasmPlugin(
			PluginManifest.parse("id = \"count\"\nname = \"Count\"\nversion = \"1\"\napi = 1"),
			{ testPlugin("count") },
			fuelPerCall = Long.MAX_VALUE,
		)
		val endless = launch(Dispatchers.Default) { counter.call("run", Long.MAX_VALUE.toLittleEndian()) }
		delay(200)

		val stopping = measureTime { endless.cancelAndJoin() }
		assertTrue(stopping < 2.seconds, "took $stopping")
		assertEquals(0, counter.callBlocking("run", 1_000L.toLittleEndian()).size)
	}

	private class Borrow(fuelPerCall: Long = WasmPlugin.DEFAULT_FUEL_PER_CALL, loadDelayMillis: Long = 0) {
		val loads = AtomicInteger()
		val plugin = WasmPlugin(
			PluginManifest.parse("id = \"borrow\"\nname = \"Borrow\"\nversion = \"1\"\napi = 1"),
			{
				loads.incrementAndGet()
				Thread.sleep(loadDelayMillis)
				testPlugin("borrow")
			},
			fuelPerCall = fuelPerCall,
		)

		fun runOnce() = assertEquals(0, plugin.callBlocking("run", 1L.toLittleEndian()).size)
	}

	@Test
	fun `a call cancelled partway is loaded afresh for the next call`() = runBlocking {
		val borrow = Borrow(fuelPerCall = BOUNDED_FUEL)
		val endless = launch(Dispatchers.Default) { borrow.plugin.call("run", Long.MAX_VALUE.toLittleEndian()) }
		delay(200)
		endless.cancelAndJoin()

		borrow.runOnce()
		assertEquals(2, borrow.loads.get())
	}

	@Test
	fun `a call that runs out of fuel partway is loaded afresh for the next call`() {
		val borrow = Borrow(fuelPerCall = 1_000)
		val error = assertThrows<PluginException> { borrow.plugin.callBlocking("run", Long.MAX_VALUE.toLittleEndian()) }
		assertEquals("Plugin ran out of fuel in run", error.message)

		borrow.runOnce()
		assertEquals(2, borrow.loads.get())
	}

	@Test
	fun `a call that traps partway is loaded afresh for the next call`() {
		val borrow = Borrow()
		assertThrows<PluginException> { borrow.plugin.callBlocking("panic", ByteArray(0)) }

		borrow.runOnce()
		assertEquals(2, borrow.loads.get())
	}

	@Test
	fun `a module that returns a failure is kept for the next call`() {
		val borrow = Borrow()
		assertThrows<PluginException> { borrow.plugin.callBlocking("refuse", ByteArray(0)) }

		borrow.runOnce()
		assertEquals(1, borrow.loads.get())
	}

	@Test
	fun `a cancelled call that ends within its grace keeps the module`() = runBlocking {
		val borrow = Borrow(fuelPerCall = BOUNDED_FUEL)
		val call = launch(Dispatchers.Default) { borrow.plugin.call("run", GRACE_RUN.toLittleEndian(), grace = 30.seconds) }
		delay(100)
		assertTrue(call.isActive, "the call ended before it could be cancelled")
		call.cancelAndJoin()

		borrow.runOnce()
		assertEquals(1, borrow.loads.get())
	}

	@Test
	fun `a cancelled call still running when its grace ends is interrupted`() = runBlocking {
		val borrow = Borrow(fuelPerCall = BOUNDED_FUEL)
		val endless = launch(Dispatchers.Default) { borrow.plugin.call("run", Long.MAX_VALUE.toLittleEndian(), grace = 300.milliseconds) }
		delay(200)

		val stopping = measureTime { withTimeout(5.seconds) { endless.cancelAndJoin() } }
		assertTrue(stopping >= 300.milliseconds && stopping < 2.seconds, "took $stopping")
		borrow.runOnce()
		assertEquals(2, borrow.loads.get())
	}

	@Test
	fun `a call cancelled while its module loads never runs`() = runBlocking {
		val borrow = Borrow(fuelPerCall = BOUNDED_FUEL, loadDelayMillis = 500)
		val endless = launch(Dispatchers.Default) { borrow.plugin.call("run", Long.MAX_VALUE.toLittleEndian()) }
		delay(200)

		withTimeout(5.seconds) { endless.cancelAndJoin() }
		borrow.runOnce()
	}

	@Test
	fun `a module left holding a large guest heap is loaded afresh for the next call`() {
		var loads = 0
		fun heapPlugin(releaseAbove: Long) = WasmPlugin(
			PluginManifest.parse("id = \"heap\"\nname = \"Heap\"\nversion = \"1\"\napi = 1"),
			{ loads++; testPlugin("gc_heap") },
			releaseGuestHeapAbove = releaseAbove,
		)

		// churn leaves about 10 MiB of pages behind.
		val small = heapPlugin(releaseAbove = 1024L * 1024)
		repeat(3) { small.callBlocking("churn", ByteArray(0)) }
		assertEquals(3, loads)

		loads = 0
		val kept = heapPlugin(releaseAbove = WasmPlugin.DEFAULT_RELEASE_GUEST_HEAP_ABOVE)
		repeat(3) { kept.callBlocking("churn", ByteArray(0)) }
		assertEquals(1, loads)
	}

	@Test
	fun `a module that runs the host out of memory is dropped, and the next call loads it afresh`() {
		var loads = 0
		val plugin = WasmPlugin(
			PluginManifest.parse("id = \"echo\"\nname = \"Echo\"\nversion = \"1\"\napi = 1\n[permissions]\noperations = [\"greet\"]"),
			{ loads++; testPlugin("dispatch_echo") },
		)

		val error = assertThrows<PluginException> { caller(plugin, FakeDispatcher(OutOfMemoryError("Java heap space")))("greet") }
		assertEquals("Plugin ran out of memory in run", error.message)

		// From another thread, so a lock left held would block it.
		var reply: JsonObject? = null
		thread { reply = caller(plugin, FakeDispatcher())("greet") }.join(5_000)
		assertEquals("Hello", reply?.get("output")?.jsonObject?.get("text")?.jsonPrimitive?.content)
		assertEquals(2, loads)
	}

	@Test
	fun `a module that runs the host out of memory loading can load on the next try`() {
		var loads = 0
		val plugin = WasmPlugin(
			PluginManifest.parse("id = \"echo\"\nname = \"Echo\"\nversion = \"1\"\napi = 1"),
			{ if (loads++ == 0) throw OutOfMemoryError("Java heap space") else testPlugin("upper") },
		)

		val error = assertThrows<PluginException> { plugin.instantiate() }
		assertEquals("Plugin ran out of memory starting up", error.message)

		assertEquals("ABC", plugin.callBlocking("run", "abc".encodeToByteArray()).decodeToString())
	}

	private fun pluginGranted(operations: String) = WasmPlugin(
		PluginManifest.parse("id = \"echo\"\nname = \"Echo\"\nversion = \"1\"\napi = 1\n[permissions]\noperations = [$operations]"),
		{ testPlugin("dispatch_echo") },
	)

	private fun caller(plugin: WasmPlugin, dispatcher: Dispatcher): (String) -> JsonObject {
		val route = WasmPlugin.Route(dispatcher)
		return { operation ->
			val request = """{"operation":"$operation","input":{}}""".encodeToByteArray()
			Json.parseToJsonElement(plugin.callBlocking("run", request, route).decodeToString()).jsonObject
		}
	}

	private class FakeDispatcher(
		private val failure: Throwable? = null,
		private val operations: List<OperationDescriptor> = listOf(
			descriptor("greet", Access.Read),
			descriptor(OPS_LIST, Access.Read),
			descriptor("wave", Access.Write),
			descriptor("zap", Access.Destructive),
			descriptor("status", Access.Read, OperationScope.Account),
		),
	) : Dispatcher {
		val dispatched = mutableListOf<String>()

		override suspend fun operations() = operations

		override suspend fun dispatch(operation: String, input: JsonElement): JsonElement {
			dispatched += operation
			failure?.let { throw it }
			return buildJsonObject { put("text", "Hello") }
		}

		companion object {
			private fun descriptor(name: String, access: Access, scope: OperationScope = OperationScope.Content) =
				OperationDescriptor(name, "", access, scope, JsonObject(emptyMap()), JsonObject(emptyMap()))
		}
	}

	private fun bytesPlugin(maxKernelBytes: Long = DEFAULT_MAX_KERNEL_BYTES) = WasmPlugin(
		PluginManifest.parse("id = \"echo\"\nname = \"Echo\"\nversion = \"1\"\napi = 1\n[permissions]\noperations = [\"content:read\", \"upload\"]"),
		{ testPlugin("dispatch_echo") },
		maxKernelBytes = maxKernelBytes,
	)

	/** A reply split at its first 0 byte: its JSON, and its body if it has one. */
	private class Split(val json: JsonObject, val body: ByteArray?)

	private fun send(plugin: WasmPlugin, request: String, body: ByteArray? = null, route: WasmPlugin.Route? = null): Split {
		val message = request.encodeToByteArray() + (body?.let { byteArrayOf(0) + it } ?: ByteArray(0))
		val reply = plugin.callBlocking("run", message, route)
		val end = reply.indexOf(0)
		val json = Json.parseToJsonElement(reply.decodeToString(0, if (end < 0) reply.size else end)).jsonObject
		return Split(json, if (end < 0) null else reply.copyOfRange(end + 1, reply.size))
	}

	// The registry's own, and a front end's that only knows JSON, which converts through base64.
	private fun routes(): List<WasmPlugin.Route?> {
		val registry = GlobalContext.get().get<OperationRegistry>()
		val jsonOnly = object : Dispatcher {
			override suspend fun dispatch(operation: String, input: JsonElement) = registry.dispatch(operation, input)
			override suspend fun operations() = registry.operations.map { it.descriptor() }
		}
		return listOf(null, WasmPlugin.Route(jsonOnly))
	}

	@Test
	fun `bytes after a request's 0 byte are the content of an operation that takes bytes`() {
		routes().forEach { route ->
			val reply = send(bytesPlugin(), """{"operation":"upload","input":{"name":"a"}}""", byteArrayOf(0, 123, 0, 7), route)
			assertEquals("a: 0,123,0,7", reply.json["output"]!!.jsonObject["text"]!!.jsonPrimitive.content)
			assertNull(reply.body)

			val empty = send(bytesPlugin(), """{"operation":"upload","input":{"name":"a"}}""", ByteArray(0), route)
			assertEquals("a: ", empty.json["output"]!!.jsonObject["text"]!!.jsonPrimitive.content)

			val base64 = send(bytesPlugin(), """{"operation":"upload","input":{"name":"a","content":"AHsABw=="}}""", route = route)
			assertEquals("a: 0,123,0,7", base64.json["output"]!!.jsonObject["text"]!!.jsonPrimitive.content)
		}
	}

	@Test
	fun `an operation that gives bytes replies with them after its output, which leaves them out`() {
		routes().forEach { route ->
			val reply = send(bytesPlugin(), """{"operation":"download","input":{"name":"abcd"}}""", route = route)
			assertEquals(Json.parseToJsonElement("""{"output":{"name":"abcd"}}"""), reply.json)
			assertContentEquals(byteArrayOf(0, 1, 2, 0), reply.body)
		}
	}

	@Test
	fun `bytes both ways, neither, or to an operation that takes none are invalid input, and no error has a body`() {
		routes().forEach { route ->
			fun refused(request: String, body: ByteArray?): String {
				val reply = send(bytesPlugin(), request, body, route)
				assertNull(reply.body, request)
				assertEquals("InvalidInput", reply.json.errorKind(), request)
				return reply.json["error"]!!.jsonObject["message"]!!.jsonPrimitive.content
			}
			assertEquals(
				"upload takes its content as base64 or as bytes after the request, not both",
				refused("""{"operation":"upload","input":{"name":"a","content":"AA=="}}""", byteArrayOf(1)),
			)
			assertTrue("content" in refused("""{"operation":"upload","input":{"name":"a"}}""", null))
			assertEquals("greet takes no bytes", refused("""{"operation":"greet","input":{"name":"a"}}""", byteArrayOf(1)))
			assertEquals("download takes no bytes", refused("""{"operation":"download","input":{"name":"a"}}""", ByteArray(0)))
			assertEquals("ops.list takes no bytes", refused("""{"operation":"ops.list"}""", byteArrayOf(1)))
			assertTrue("Malformed dispatch request" in refused("""{"operation":"upload","input":{"name":"a"}} x""", byteArrayOf(1)))

			val missing = send(bytesPlugin(), """{"operation":"download","input":{"name":""}}""", route = route)
			assertEquals("NotFound", missing.json.errorKind())
			assertNull(missing.body)
		}
	}

	@Test
	fun `a request's JSON ends at its first 0 byte, and every byte after is the body`() {
		val body = byteArrayOf(0) + """{"operation":"greet"}""".encodeToByteArray() + byteArrayOf(0)
		val reply = send(bytesPlugin(), """{"operation":"upload","input":{"name":"a"}}""", body)
		assertEquals("a: ${body.joinToString(",")}", reply.json["output"]!!.jsonObject["text"]!!.jsonPrimitive.content)
	}

	@Test
	fun `bytes too large for the plugin's kernel come back as a failure, not a trap`() {
		val plugin = bytesPlugin(maxKernelBytes = 16 * 1024)
		val fits = send(plugin, """{"operation":"download","input":{"name":"kb"}}""")
		assertEquals(2048, fits.body?.size)

		val reply = send(plugin, """{"operation":"download","input":{"name":"kkkkkkkkkkkkkkkkk"}}""")
		assertNull(reply.body)
		assertEquals(WasmPlugin.FAILED, reply.json.errorKind())
		assertTrue("too large for this device" in reply.json["error"]!!.jsonObject["message"]!!.jsonPrimitive.content)
		assertEquals(2048, send(plugin, """{"operation":"download","input":{"name":"kb"}}""").body?.size)
	}

	@Test
	fun `ops list names the side carrying bytes, and leaves the key out for other operations`() {
		val listed = send(bytesPlugin(), """{"operation":"ops.list"}""").json["output"]!!.jsonObject["operations"]!!.jsonArray.map { it.jsonObject }
		val sides = listed.associate { it["name"]!!.jsonPrimitive.content to it["bytes"]?.jsonPrimitive?.content }
		assertEquals(mapOf("greet" to null, "wave" to null, "upload" to "input", "download" to "output"), sides - "ops.list")
		assertTrue(listed.none { "bytes" in it && it["bytes"]!!.jsonPrimitive.content !in setOf("input", "output") })
	}

	private fun JsonObject.errorKind() = this["error"]!!.jsonObject["kind"]!!.jsonPrimitive.content

	private object NoProjects : ProjectResolver {
		override fun resolve(project: String): ProjectDef = error("unused")
		override suspend fun <T> withProject(project: String, block: suspend (OpenProject) -> T): T = error("unused")
	}
}

/** Iterations of borrow's "run" that take well over 100 ms and well under 30 s. */
private const val GRACE_RUN = 100_000_000L

/** Over 10 s of borrow's loop: a call that is never interrupted fails its test rather than hanging it. */
private const val BOUNDED_FUEL = 1_000_000_000L
