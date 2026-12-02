package com.darkrockstudios.apps.hammer.frontend.utils

import com.darkrockstudios.apps.hammer.utilities.MarkdownPlainText
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.path

/**
 * Absolute canonical URL for [path]. Prefers the configured [publicBaseUrl]; falls back to the
 * request's own scheme/host ([requestBaseUrl]). The Host fallback is safe here — a canonical (or
 * OG) tag only affects the page's own response, unlike a link emailed to a third party — so the
 * tag still renders when `publicUrl` is unset.
 */
fun ApplicationCall.canonicalUrl(path: String = request.path()): String =
	buildCanonicalUrl(publicBaseUrl() ?: requestBaseUrl(), path)

internal fun buildCanonicalUrl(base: String, path: String): String {
	val normalizedPath = if (path.startsWith("/")) path else "/$path"
	return base.trimEnd('/') + normalizedPath
}

/**
 * A plain-text `<meta name="description">` value from free-form [source] (e.g. an author bio):
 * markdown syntax removed unless [markdown] is false, [firstLine] keeps only the first non-blank
 * line, whitespace collapsed, then truncated to [maxLength] on a word boundary with an ellipsis.
 * Returns null when [source] is null/blank so the tag is omitted rather than rendered empty.
 */
internal fun metaDescription(
	source: String?,
	maxLength: Int = 160,
	firstLine: Boolean = false,
	markdown: Boolean = true,
): String? {
	val plain = if (markdown) MarkdownPlainText.toPlainText(source.orEmpty()) else source.orEmpty()
	val text = if (firstLine) plain.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty() else plain
	val collapsed = text.replace(Regex("\\s+"), " ").trim()
	if (collapsed.isEmpty()) return null
	if (collapsed.length <= maxLength) return collapsed

	val truncated = collapsed.take(maxLength)
	val onWordBoundary = truncated.substringBeforeLast(' ', truncated).trimEnd()
	return "$onWordBoundary…"
}
