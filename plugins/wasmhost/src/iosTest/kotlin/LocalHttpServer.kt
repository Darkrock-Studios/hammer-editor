import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.darwin.DISPATCH_QUEUE_PRIORITY_DEFAULT
import platform.darwin.DISPATCH_TIME_FOREVER
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.posix.AF_INET
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_NOSIGPIPE
import platform.posix.accept
import platform.posix.bind
import platform.posix.close
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.recv
import platform.posix.send
import platform.posix.setsockopt
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar

/** Answers one request on a loopback port with [response], sent as is, and keeps what was [received]. */
@OptIn(ExperimentalForeignApi::class)
class LocalHttpServer(private val response: ByteArray) {
	private val listener = socket(AF_INET, SOCK_STREAM, 0)
	private val done = dispatch_semaphore_create(0)
	private var request = ""

	val port: Int = memScoped {
		val address = alloc<sockaddr_in>()
		address.sin_family = AF_INET.convert()
		// 127.0.0.1 in network byte order.
		address.sin_addr.s_addr = 0x0100007Fu
		address.sin_port = 0u
		check(bind(listener, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0) { "Could not bind" }
		check(listen(listener, 1) == 0) { "Could not listen" }
		val length = alloc<socklen_tVar>()
		length.value = sizeOf<sockaddr_in>().convert()
		getsockname(listener, address.ptr.reinterpret(), length.ptr)
		val networkOrder = address.sin_port.toInt()
		((networkOrder and 0xFF) shl 8) or (networkOrder shr 8)
	}

	init {
		dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT.convert(), 0u)) {
			val client = accept(listener, null, null)
			memScoped {
				val on = alloc<kotlinx.cinterop.IntVar>()
				on.value = 1
				setsockopt(client, SOL_SOCKET, SO_NOSIGPIPE, on.ptr, sizeOf<kotlinx.cinterop.IntVar>().convert())
			}
			request = readRequest(client)
			sendAll(client)
			close(client)
			close(listener)
			dispatch_semaphore_signal(done)
		}
	}

	/** The request's head and body, once it has been answered. */
	fun received(): String {
		dispatch_semaphore_wait(done, DISPATCH_TIME_FOREVER)
		return request
	}

	private fun readRequest(client: Int): String {
		var text = ""
		val buffer = ByteArray(4096)
		while (true) {
			val count = buffer.usePinned { recv(client, it.addressOf(0), buffer.size.convert(), 0) }.toInt()
			if (count <= 0) return text
			text += buffer.decodeToString(0, count)
			val head = text.substringBefore("\r\n\r\n", missingDelimiterValue = "")
			if (head.isEmpty()) continue
			val length = head.lines()
				.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
				?.substringAfter(':')?.trim()?.toInt() ?: 0
			if (text.length - head.length - 4 >= length) return text
		}
	}

	private fun sendAll(client: Int) {
		var sent = 0
		while (sent < response.size) {
			val count = response.usePinned { send(client, it.addressOf(sent), (response.size - sent).convert(), 0) }.toInt()
			if (count <= 0) return
			sent += count
		}
	}
}

/** An HTTP/1.1 response that closes the connection after [body]. */
fun httpResponse(status: String, body: ByteArray = ByteArray(0), vararg headers: String): ByteArray {
	val head = listOf("HTTP/1.1 $status", "Content-Length: ${body.size}", "Connection: close") + headers
	return (head.joinToString("\r\n") + "\r\n\r\n").encodeToByteArray() + body
}
