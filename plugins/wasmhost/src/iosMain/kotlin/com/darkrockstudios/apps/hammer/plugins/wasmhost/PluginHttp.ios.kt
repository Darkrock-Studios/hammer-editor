package com.darkrockstudios.apps.hammer.plugins.wasmhost

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableData
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionTask
import platform.Foundation.appendData
import platform.Foundation.create
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.setHTTPBody
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.darwin.DISPATCH_TIME_FOREVER
import platform.darwin.NSObject
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.posix.memcpy

private const val IDLE_TIMEOUT_SECONDS = 30.0
private const val TOTAL_TIMEOUT_SECONDS = 60.0
private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024

/**
 * Collects one request's response, cancelling it once its body passes [MAX_RESPONSE_BYTES], so a server cannot
 * fill the app's memory. Called on the session's queue; read it only once [await] returns.
 */
private class Exchange : NSObject(), NSURLSessionDataDelegateProtocol {
	private val done = dispatch_semaphore_create(0)
	val body = NSMutableData()
	var tooLarge = false
		private set
	var failure: String? = null
		private set

	// A redirect is returned to the plugin rather than followed, as on the JVM, since it could lead to a
	// host the plugin may not reach.
	@ObjCSignatureOverride
	override fun URLSession(
		session: NSURLSession,
		task: NSURLSessionTask,
		willPerformHTTPRedirection: NSHTTPURLResponse,
		newRequest: NSURLRequest,
		completionHandler: (NSURLRequest?) -> Unit,
	) {
		completionHandler(null)
	}

	// Data comes decompressed, so a small compressed body is counted at its full size.
	@ObjCSignatureOverride
	override fun URLSession(session: NSURLSession, dataTask: NSURLSessionDataTask, didReceiveData: NSData) {
		if (tooLarge) return
		if (body.length + didReceiveData.length > MAX_RESPONSE_BYTES.toULong()) {
			tooLarge = true
			body.setLength(0u)
			dataTask.cancel()
		} else {
			body.appendData(didReceiveData)
		}
	}

	@ObjCSignatureOverride
	override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
		failure = didCompleteWithError?.localizedDescription
		dispatch_semaphore_signal(done)
	}

	fun await() {
		dispatch_semaphore_wait(done, DISPATCH_TIME_FOREVER)
	}
}

// Nothing carries from one plugin's request to another's. Ephemeral alone would still share cookies and
// credentials in memory. A Cookie header the plugin sets itself is sent.
private val session: NSURLSession by lazy {
	val configuration = NSURLSessionConfiguration.ephemeralSessionConfiguration.apply {
		HTTPCookieStorage = null
		HTTPShouldSetCookies = false
		URLCredentialStorage = null
		timeoutIntervalForRequest = IDLE_TIMEOUT_SECONDS
		timeoutIntervalForResource = TOTAL_TIMEOUT_SECONDS
	}
	NSURLSession.sessionWithConfiguration(configuration)
}

// The host calls this off the main thread, so waiting on the task blocks only the plugin's call.
internal actual val platformPluginHttp: PluginHttp? = PluginHttp { request ->
	val url = NSURL.URLWithString(request.url) ?: error("Invalid URL: ${request.url}")
	val urlRequest = NSMutableURLRequest.requestWithURL(url, NSURLRequestReloadIgnoringLocalCacheData, IDLE_TIMEOUT_SECONDS)
	urlRequest.setHTTPMethod(request.method.uppercase())
	request.headers.forEach { (name, value) -> urlRequest.setValue(value, forHTTPHeaderField = name) }
	request.body?.let { urlRequest.setHTTPBody(it.toNSData()) }

	val exchange = Exchange()
	val task = session.dataTaskWithRequest(urlRequest)
	task.setDelegate(exchange)
	task.resume()
	exchange.await()

	if (exchange.tooLarge) error("Response from ${request.url} is over ${MAX_RESPONSE_BYTES / 1024 / 1024} MiB")
	exchange.failure?.let { error("Request to ${request.url} failed: $it") }
	val status = (task.response as? NSHTTPURLResponse)?.statusCode?.toInt() ?: error("No HTTP response from ${request.url}")
	PluginHttpResponse(status, exchange.body.toByteArray())
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
	val size = length.toInt()
	val out = ByteArray(size)
	if (size == 0) return out
	out.usePinned { pinned -> memcpy(pinned.addressOf(0), bytes, length.convert()) }
	return out
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun ByteArray.toNSData(): NSData {
	if (isEmpty()) return NSData()
	return usePinned { pinned -> NSData.create(bytes = pinned.addressOf(0), length = size.convert()) }
}
