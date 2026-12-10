package operations

import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectSyncGateRepository
import com.darkrockstudios.apps.hammer.operations.Access
import com.darkrockstudios.apps.hammer.operations.Base64Bytes
import com.darkrockstudios.apps.hammer.operations.BodyOutput
import com.darkrockstudios.apps.hammer.operations.BytesSide
import com.darkrockstudios.apps.hammer.operations.OpenProject
import com.darkrockstudios.apps.hammer.operations.Operation
import com.darkrockstudios.apps.hammer.operations.OperationBytes
import com.darkrockstudios.apps.hammer.operations.OperationException
import com.darkrockstudios.apps.hammer.operations.OperationJson
import com.darkrockstudios.apps.hammer.operations.OperationRegistry
import com.darkrockstudios.apps.hammer.operations.OperationScope
import com.darkrockstudios.apps.hammer.operations.ProjectResolver
import com.darkrockstudios.apps.hammer.operations.cli.Dispatcher
import com.darkrockstudios.apps.hammer.operations.core.OperationDescriptor
import com.darkrockstudios.apps.hammer.operations.core.descriptor
import com.darkrockstudios.apps.hammer.operations.operation
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OperationRegistryTest {

	@Serializable
	data class Greeting(val name: String, val excited: Boolean = false)

	@Serializable
	data class Reply(val text: String)

	private val greet = operation<Greeting, Reply>("greet", "Says hello.", Access.Read, OperationScope.Content) {
		Reply("Hello, ${it.name}${if (it.excited) "!" else "."}")
	}

	private fun registry(vararg ops: Operation<*, *>) =
		OperationRegistry(ops.toList(), NoProjects, ::ProjectSyncGateRepository)

	@Test
	fun `dispatch decodes input and encodes output`() = runTest {
		val output = registry(greet).dispatch("greet", buildJsonObject { put("name", "Ada") })

		assertEquals(buildJsonObject { put("text", "Hello, Ada.") }, output)
	}

	@Test
	fun `unknown operations are not found`() = runTest {
		val error = assertFailsWith<OperationException> {
			registry(greet).dispatch("wave", buildJsonObject {})
		}
		assertEquals(OperationException.Kind.NotFound, error.kind)
	}

	@Test
	fun `unknown fields, missing fields, and wrong types are invalid input`() = runTest {
		val inputs = listOf(
			buildJsonObject {
				put("name", "Ada")
				put("volume", 11)
			},
			buildJsonObject { put("excited", true) },
			buildJsonObject { put("name", 3) },
		)
		inputs.forEach { input ->
			val error = assertFailsWith<OperationException> { registry(greet).dispatch("greet", input) }
			assertEquals(OperationException.Kind.InvalidInput, error.kind)
		}
	}

	@Test
	fun `operations are listed by name`() {
		val wave = operation<Greeting, Reply>("wave", "Waves.", Access.Read, OperationScope.Content) { Reply("~") }
		val apply = operation<Greeting, Reply>("a.b", "Nested.", Access.Read, OperationScope.Content) { Reply("") }

		assertEquals(listOf("a.b", "greet", "wave"), registry(wave, greet, apply).operations.map { it.name })
	}

	@Test
	fun `rejects duplicate and malformed names`() {
		assertThrows<IllegalArgumentException> { registry(greet, greet) }
		listOf("Greet", "greet.", ".greet", "greet..now", "greet now").forEach { name ->
			assertThrows<IllegalArgumentException> {
				registry(operation<Greeting, Reply>(name, "", Access.Read, OperationScope.Content) { Reply("") })
			}
		}
	}

	@Serializable
	class Upload(val name: String, @Serializable(with = Base64Bytes::class) val content: ByteArray)

	@Serializable
	class Download(val name: String, @Serializable(with = Base64Bytes::class) val content: ByteArray)

	private val upload = operation<Upload, Reply>(
		"upload",
		"Takes bytes.",
		Access.Write,
		OperationScope.Content,
		bytes = OperationBytes.Input { input, bytes -> Upload(input.name, bytes) },
	) { Reply("${it.name}: ${it.content.joinToString(",")}") }

	private val download = operation<Greeting, Download>(
		"download",
		"Gives bytes.",
		Access.Read,
		OperationScope.Content,
		bytes = OperationBytes.Output(of = { it.content }, without = { Download(it.name, ByteArray(0)) }),
	) { Download(it.name, byteArrayOf(0, 1, 2, 0)) }

	private val bytesRegistry = registry(greet, upload, download)

	// The default conversion through the JSON form, which must agree with the registry's own.
	private val jsonDispatcher = object : Dispatcher {
		override suspend fun dispatch(operation: String, input: JsonElement) = bytesRegistry.dispatch(operation, input)
		override suspend fun operations(): List<OperationDescriptor> = bytesRegistry.operations.map { it.descriptor() }
	}

	private val sides = mapOf("greet" to null, "upload" to BytesSide.Input, "download" to BytesSide.Output)

	private suspend fun bothWays(name: String, input: JsonElement, body: ByteArray?): List<BodyOutput> =
		listOf(bytesRegistry.dispatchBody(name, input, body), jsonDispatcher.dispatchBody(name, sides.getValue(name), input, body))

	private fun json(text: String) = OperationJson.parseToJsonElement(text)

	@Test
	fun `an operation taking bytes takes them after the request or as base64, the same either way`() = runTest {
		bothWays("upload", json("""{"name": "a"}"""), byteArrayOf(0, 7, 0)).forEach {
			assertEquals(json("""{"text": "a: 0,7,0"}"""), it.output)
			assertNull(it.body)
		}
		bothWays("upload", json("""{"name": "a"}"""), ByteArray(0)).forEach { assertEquals(json("""{"text": "a: "}"""), it.output) }
		bothWays("upload", json("""{"name": "a", "content": "AAcA"}"""), null).forEach { assertEquals(json("""{"text": "a: 0,7,0"}"""), it.output) }
		assertEquals(json("""{"text": "a: 0,7,0"}"""), bytesRegistry.dispatch("upload", json("""{"name": "a", "content": "AAcA"}""")))
	}

	@Test
	fun `an operation giving bytes gives them after its output, which leaves them out`() = runTest {
		bothWays("download", json("""{"name": "a"}"""), null).forEach {
			assertEquals(json("""{"name": "a"}"""), it.output)
			assertContentEquals(byteArrayOf(0, 1, 2, 0), it.body)
		}
		assertEquals(json("""{"name": "a", "content": "AAECAA=="}"""), bytesRegistry.dispatch("download", json("""{"name": "a"}""")))
	}

	@Test
	fun `bytes both ways at once, neither, or to an operation that takes none are invalid input`() = runTest {
		suspend fun refused(name: String, input: String, body: ByteArray?): List<String> =
			listOf<suspend () -> Unit>(
				{ bytesRegistry.dispatchBody(name, json(input), body) },
				{ jsonDispatcher.dispatchBody(name, sides.getValue(name), json(input), body) },
			).map { call ->
				val error = assertFailsWith<OperationException> { call() }
				assertEquals(OperationException.Kind.InvalidInput, error.kind)
				error.message.orEmpty()
			}

		refused("upload", """{"name": "a", "content": "AAcA"}""", byteArrayOf(1)).forEach {
			assertEquals("upload takes its content as base64 or as bytes after the request, not both", it)
		}
		refused("upload", """{"name": "a"}""", null).forEach { assertTrue("content" in it, it) }
		refused("upload", """["a"]""", byteArrayOf(1))
		refused("greet", """{"name": "a"}""", byteArrayOf(1)).forEach { assertEquals("greet takes no bytes", it) }
		refused("download", """{"name": "a"}""", ByteArray(0)).forEach { assertEquals("download takes no bytes", it) }
	}

	@Test
	fun `operations without bytes dispatch the same with no body`() = runTest {
		bothWays("greet", json("""{"name": "Ada"}"""), null).forEach {
			assertEquals(json("""{"text": "Hello, Ada."}"""), it.output)
			assertNull(it.body)
		}
	}

	@Test
	fun `a descriptor names the side carrying bytes, and has no bytes key otherwise`() {
		fun encoded(op: Operation<*, *>) = OperationJson.encodeToJsonElement(OperationDescriptor.serializer(), op.descriptor()) as JsonObject

		assertEquals(OperationJson.parseToJsonElement("\"input\""), encoded(upload)["bytes"])
		assertEquals(OperationJson.parseToJsonElement("\"output\""), encoded(download)["bytes"])
		assertTrue("bytes" !in encoded(greet))
		assertEquals(BytesSide.Output, OperationJson.decodeFromJsonElement(OperationDescriptor.serializer(), encoded(download)).bytes)
		assertNull(OperationJson.decodeFromJsonElement(OperationDescriptor.serializer(), encoded(greet)).bytes)
	}

	private object NoProjects : ProjectResolver {
		override fun resolve(project: String): ProjectDef = error("unused")
		override suspend fun <T> withProject(project: String, block: suspend (OpenProject) -> T): T = error("unused")
	}
}
