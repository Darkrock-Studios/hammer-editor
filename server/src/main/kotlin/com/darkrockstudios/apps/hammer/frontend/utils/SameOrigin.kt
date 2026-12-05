package com.darkrockstudios.apps.hammer.frontend.utils

import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import java.net.URI

private const val SEC_FETCH_SITE = "Sec-Fetch-Site"

/**
 * Whether a plain form post came from one of this site's own pages, for routes that can't require
 * HX-Request. Current browsers send Sec-Fetch-Site; older ones still send Origin on a POST. A request
 * with neither didn't come from a browser page, so it rides no visitor's cookies.
 */
fun ApplicationCall.isSameOriginPost(): Boolean {
	request.headers[SEC_FETCH_SITE]?.let { return it.equals("same-origin", ignoreCase = true) }
	val origin = request.headers[HttpHeaders.Origin] ?: return true
	val originHost = runCatching { URI(origin).host }.getOrNull() ?: return false
	// Host only: behind a proxy the request's port is the upstream's, not the one the browser used.
	return originHost.equals(request.origin.serverHost, ignoreCase = true)
}
