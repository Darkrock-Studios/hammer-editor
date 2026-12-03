package com.darkrockstudios.apps.hammer.utilities

import com.darkrockstudios.apps.hammer.base.markdown.ProseHtml
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.html.GeneratingProvider
import org.intellij.markdown.html.HtmlGenerator
import org.intellij.markdown.parser.LinkMap
import org.intellij.markdown.parser.MarkdownParser
import org.owasp.html.ElementPolicy
import org.owasp.html.HtmlPolicyBuilder
import org.owasp.html.PolicyFactory
import java.util.function.Predicate
import java.util.regex.Pattern

/**
 * Service for converting Markdown to sanitized HTML.
 *
 * This service uses the JetBrains Markdown library for parsing and
 * OWASP HTML Sanitizer to prevent XSS attacks by only allowing
 * safe HTML elements and attributes.
 *
 * The flavour is GitHub Flavored Markdown, matching the editor that writes the
 * content: CommonMark has no strikethrough, so `~~struck~~` reached the page as
 * literal tildes.
 */
class MarkdownRenderer {
	private val markdownFlavour = GFMFlavourDescriptor()
	private val markdownParser = MarkdownParser(markdownFlavour)

	/**
	 * HTML sanitizer policy that allows only safe elements commonly used in markdown output.
	 * - Strips all script tags and event handlers
	 * - Only allows http/https URLs in links
	 * - Adds rel="nofollow" to all links for security
	 *
	 * An element the parser can produce but the policy drops does not vanish: its text survives
	 * unwrapped, so a stripped table reads as its cells run together. Everything GFM emits is
	 * either allowed here or, like an image or a task-list checkbox, deliberately left out.
	 */
	private val sanitizer: PolicyFactory = basePolicy()
		.allowUrlProtocols("http", "https")
		.toFactory()

	/**
	 * [sanitizer] plus the project's own images. An image's source must be exactly a
	 * `hammer://image/<id>` reference, which the page resolves to a URL when it is served; anything
	 * else, an external URL above all, is dropped, so an author can neither track readers nor show
	 * an image that is not part of the project. The reference may carry layout settings
	 * (`hammer://image/<id>?w=50&float=left`), which become a style built from known values; an
	 * author's own `style` is never kept.
	 */
	private val imageSanitizer: PolicyFactory = basePolicy()
		// The protocol guard covers every URL attribute, so `hammer` is let through here and
		// narrowed per attribute: to image references on `src`, and out of `href` entirely.
		.allowUrlProtocols("http", "https", HAMMER_PROTOCOL)
		.allowAttributes("href").matching(NOT_HAMMER_URL).onElements("a")
		.allowElements(IMAGE_LAYOUT, "img")
		.allowAttributes("src").matching(IMAGE_REFERENCE).onElements("img")
		.allowAttributes("alt").onElements("img")
		.toFactory()

	private fun basePolicy(): HtmlPolicyBuilder = HtmlPolicyBuilder()
		.allowElements(
			"p", "br", "strong", "em", "b", "i", "u", "del",
			"ul", "ol", "li",
			"h1", "h2", "h3", "h4", "h5", "h6",
			"blockquote", "code", "pre",
			"table", "thead", "tbody", "tr", "th", "td",
			"a", "hr"
		)
		.allowAttributes("href").onElements("a")
		// A list that starts at 5 has to say so, or it renders as 1.
		.allowAttributes("start").matching(ORDERED_LIST_START).onElements("ol")
		.allowAttributes("align").matching(COLUMN_ALIGNMENT).onElements("th", "td")
		// An aligned paragraph or heading of story prose (ProseHtml).
		.allowAttributes("class").matching(PROSE_ALIGNMENT).onElements("p", "h1", "h2", "h3", "h4", "h5", "h6")
		.requireRelNofollowOnLinks()

	/**
	 * Converts markdown text to sanitized HTML.
	 *
	 * The output HTML is safe to render in a browser without risk of XSS attacks.
	 * All script tags, event handlers, and javascript: URLs are stripped.
	 *
	 * @param markdown The markdown text to convert
	 * @param preserveLineBreaks Lay the text out the way the author typed it: every newline starts a
	 * new line and every blank line is a blank line, which is what the editor shows them. Story prose
	 * opts in; anywhere the markdown is a short piece of writing rather than a story, such as a bio or
	 * a policy page, wants CommonMark's usual reflowing.
	 * @param images Keep embedded project images as `<img src="hammer://image/<id>">`. Only story
	 * prose opts in; the caller must resolve those sources before the HTML reaches a browser.
	 * @param escapeHtml Show raw HTML the author typed as text instead of passing it to the sanitizer.
	 * For fields written in a markdown editor, where a literal `<b>` is not markup. Cannot be
	 * combined with [preserveLineBreaks].
	 * @return Sanitized HTML string safe for rendering
	 */
	fun markdownToSafeHtml(
		markdown: String,
		preserveLineBreaks: Boolean = false,
		images: Boolean = false,
		escapeHtml: Boolean = false,
	): String {
		require(!(escapeHtml && preserveLineBreaks)) { "escapeHtml does not apply to preserveLineBreaks rendering" }
		if (markdown.isBlank()) return ""

		val unsafeHtml = if (preserveLineBreaks) {
			val prose = if (images) ProseHtml.normalizeLineEndings(markdown).joinFloatedImages() else markdown
			ProseHtml.toHtml(prose, markdownFlavour)
		} else {
			val source = ProseHtml.normalizeLineEndings(markdown)
			val parsedTree = markdownParser.buildMarkdownTreeFromString(source)
			val linkMap = LinkMap.buildLinkMap(parsedTree, source)
			val providers = markdownFlavour.createHtmlGeneratingProviders(linkMap, null)
			val effective = if (escapeHtml) providers + RAW_HTML_AS_TEXT else providers
			HtmlGenerator(source, parsedTree, effective).generateHtml()
		}
		val policy = if (images) imageSanitizer else sanitizer
		return policy.sanitize(unsafeHtml.strikethroughAsDel())
	}

	/**
	 * A floated image belongs to the text it is set into: its line joins the prose lines directly
	 * above and below it (no blank line between), so it renders inside that paragraph and the text
	 * wraps around it. The editor keeps every image on a line of its own, so this is where a picture
	 * placed mid-paragraph rejoins it. A centered image keeps its own line.
	 */
	private fun String.joinFloatedImages(): String {
		val lines = split('\n')
		if (lines.none { FLOATED_IMAGE_LINE.matches(it) }) return this
		val joined = mutableListOf<String>()
		var afterFloat = false
		for (line in lines) {
			val floated = FLOATED_IMAGE_LINE.matches(line)
			val joinsAbove = joined.isNotEmpty() && (afterFloat && isProse(line) || floated && isProse(joined.last()))
			if (joinsAbove) joined[joined.lastIndex] = joined.last().trimEnd() + " " + line.trim() else joined += line
			afterFloat = floated
		}
		return joined.joinToString("\n")
	}

	private fun isProse(line: String): Boolean = line.isNotBlank() && !BLOCK_START.containsMatchIn(line)

	/**
	 * The GFM generator emits strikethrough as `<span class="user-del">`. Rewrite it
	 * to `<del>` so the sanitizer, which allows no attributes on a `span` and so
	 * would unwrap it, can keep the element.
	 */
	private fun String.strikethroughAsDel(): String =
		replace(STRIKETHROUGH_SPAN, "<del>$1</del>")

	companion object {
		// A line holding only a project image floated left or right.
		private val FLOATED_IMAGE_LINE =
			Regex("""[ \t]*!\[[^\]\n]*]\(<?hammer://image/[0-9]{1,9}\?[A-Za-z0-9=&]*float=(?i:left|right)[A-Za-z0-9=&]*>?\)[ \t]*""")

		// Lines that start a heading, quote, list item, table row, code fence or HTML tag (such as an
		// alignment wrapper): not prose to join.
		private val BLOCK_START = Regex("""^[ \t]*(#{1,6}[ \t]|>|<|[-*+][ \t]|[0-9]+[.)][ \t]|```|~~~|\|)""")

		// `&` stays as written so entities such as `&amp;` keep working.
		private fun String.escapeAngleBrackets() = replace("<", "&lt;").replace(">", "&gt;")

		private val RAW_HTML_AS_TEXT: Map<IElementType, GeneratingProvider> = mapOf(
			MarkdownTokenTypes.HTML_TAG to object : GeneratingProvider {
				override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
					visitor.consumeHtml(node.getTextInNode(text).toString().escapeAngleBrackets())
				}
			},
			MarkdownElementTypes.HTML_BLOCK to object : GeneratingProvider {
				override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
					for (child in node.children) {
						if (child.type == MarkdownTokenTypes.EOL || child.type == MarkdownTokenTypes.HTML_BLOCK_CONTENT) {
							visitor.consumeHtml(child.getTextInNode(text).toString().escapeAngleBrackets())
						}
					}
					visitor.consumeHtml("\n")
				}
			},
		)

		private val STRIKETHROUGH_SPAN =
			Regex("""<span class="user-del">(.*?)</span>""", RegexOption.DOT_MATCHES_ALL)

		private val ORDERED_LIST_START: Pattern = Pattern.compile("[0-9]{1,9}")
		private val COLUMN_ALIGNMENT: Pattern = Pattern.compile("left|center|right")

		private const val HAMMER_PROTOCOL = "hammer"
		private val IMAGE_REFERENCE: Pattern = Pattern.compile("hammer://image/[0-9]{1,9}(\\?[A-Za-z0-9=&]*)?")
		private val NOT_HAMMER_URL = Predicate<String> { !it.trim().startsWith("$HAMMER_PROTOCOL:", ignoreCase = true) }

		// The policy runs after the attributes are filtered, so this sees whether `src` survived.
		// An image without one would otherwise still render as a broken image with its alt text.
		// A `src` that did survive is a project image reference; its layout settings move into a
		// style built here, leaving the plain reference for the page to resolve.
		private val IMAGE_LAYOUT = ElementPolicy { name, attrs ->
			val src = (attrs.indices step 2).firstOrNull { attrs[it] == "src" } ?: return@ElementPolicy null
			val settings = attrs[src + 1].substringAfter('?', "")
			attrs[src + 1] = attrs[src + 1].substringBefore('?')
			imageStyle(settings)?.let { attrs += listOf("style", it) }
			name
		}

		/**
		 * The style for an image's layout settings (`w=50&float=left`): a width as a share of the text,
		 * and a float with room between the image and the text wrapping around it. Null when there's
		 * nothing to lay out. Settings it doesn't understand, or values out of range, are ignored.
		 */
		private fun imageStyle(settings: String): String? {
			var width: Int? = null
			var float: String? = null
			for (setting in settings.split('&')) {
				val value = setting.substringAfter('=', "")
				when (setting.substringBefore('=')) {
					"w" -> width = value.toIntOrNull()?.takeIf { it in 1..100 }
					"float" -> float = value.lowercase().takeIf { it == "left" || it == "right" }
				}
			}
			val style = buildList {
				width?.let { add("width:$it%") }
				when (float) {
					"left" -> add("float:left;margin:0.25rem 1.25rem 0.75rem 0")
					"right" -> add("float:right;margin:0.25rem 0 0.75rem 1.25rem")
				}
			}
			return style.joinToString(";").ifEmpty { null }
		}

		private val PROSE_ALIGNMENT: Pattern = Pattern.compile("align-(?:left|center|right|justify)")
	}
}
