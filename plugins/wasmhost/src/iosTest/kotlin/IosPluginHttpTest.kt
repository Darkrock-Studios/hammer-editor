import com.darkrockstudios.apps.hammer.plugins.wasmhost.PluginHttpRequest
import com.darkrockstudios.apps.hammer.plugins.wasmhost.PluginHttpResponse
import com.darkrockstudios.apps.hammer.plugins.wasmhost.platformPluginHttp
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The `NSURLSession` client, against a server on this machine. */
class IosPluginHttpTest {

	private fun send(
		port: Int,
		method: String = "GET",
		headers: Map<String, String> = emptyMap(),
		body: ByteArray? = null,
	): PluginHttpResponse =
		requireNotNull(platformPluginHttp).send(PluginHttpRequest("http://127.0.0.1:$port/v2/check", method, headers, body))

	@Test
	fun aRequestCarriesItsMethodHeadersAndBody() {
		val server = LocalHttpServer(httpResponse("200 OK", "checked".encodeToByteArray()))

		val response = send(server.port, "post", mapOf("X-Plugin" to "style"), "text=apple".encodeToByteArray())

		assertEquals(200, response.status)
		assertEquals("checked", response.body.decodeToString())
		server.await()
		val request = server.request
		assertTrue(request.startsWith("POST /v2/check HTTP/1.1\r\n"), request)
		assertContains(request, "X-Plugin: style\r\n", ignoreCase = true)
		assertTrue(request.endsWith("\r\n\r\ntext=apple"), request)
	}

	@Test
	fun anErrorStatusIsAResponse() {
		val server = LocalHttpServer(httpResponse("503 Service Unavailable"))

		val response = send(server.port)

		assertEquals(503, response.status)
		assertContentEquals(ByteArray(0), response.body)
	}

	@Test
	fun aRedirectIsReturnedRatherThanFollowed() {
		// Nothing listens on port 1, so following the redirect would fail the request.
		val server = LocalHttpServer(httpResponse("302 Found", ByteArray(0), "Location: http://127.0.0.1:1/"))

		val response = send(server.port)

		assertEquals(302, response.status)
		assertEquals("", response.body.decodeToString())
	}

	@Test
	fun aCookieSetForOnePluginIsNotSentWithAnothersRequest() {
		val first = LocalHttpServer(httpResponse("200 OK", ByteArray(0), "Set-Cookie: session=secret; Path=/"))
		send(first.port)

		// Cookies are kept by host, whatever the port.
		val second = LocalHttpServer(httpResponse("200 OK"))
		send(second.port)
		second.await()

		assertFalse(second.request.contains("Cookie:", ignoreCase = true), second.request)
	}

	@Test
	fun aCookieThePluginSendsItselfIsKept() {
		val server = LocalHttpServer(httpResponse("200 OK"))

		send(server.port, headers = mapOf("Cookie" to "session=own"))
		server.await()

		assertContains(server.request, "Cookie: session=own\r\n", ignoreCase = true)
	}

	@Test
	fun aResponseOverTheCapFails() {
		val server = LocalHttpServer(httpResponse("200 OK", ByteArray(8 * 1024 * 1024 + 1)))

		val error = assertFailsWith<IllegalStateException> { send(server.port) }

		assertContains(error.message.orEmpty(), "is over 8 MiB")
	}

	@Test
	fun aResponseFarOverTheCapIsCutShort() {
		val size = 128 * 1024 * 1024
		val server = LocalHttpServer(httpResponse("200 OK", padding = size), padding = size)

		val error = assertFailsWith<IllegalStateException> { send(server.port) }

		assertContains(error.message.orEmpty(), "is over 8 MiB")
		server.await()
		assertTrue(server.sentBytes < size / 2, "The client took ${server.sentBytes} bytes")
	}

	@Test
	fun aResponseAtTheCapArrivesWhole() {
		val body = ByteArray(8 * 1024 * 1024) { it.toByte() }
		val server = LocalHttpServer(httpResponse("200 OK", body))

		assertContentEquals(body, send(server.port).body)
	}

	@Test
	fun aHostThatRefusesTheConnectionFails() {
		val server = LocalHttpServer(httpResponse("200 OK"))
		send(server.port)
		server.await()

		val error = assertFailsWith<IllegalStateException> { send(server.port) }

		assertContains(error.message.orEmpty(), "failed")
	}
}
