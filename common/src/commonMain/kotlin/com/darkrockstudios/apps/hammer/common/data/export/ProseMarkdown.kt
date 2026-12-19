package com.darkrockstudios.apps.hammer.common.data.export

import com.darkrockstudios.apps.hammer.base.markdown.AlignedProse
import com.darkrockstudios.apps.hammer.base.markdown.ProseAlign
import com.darkrockstudios.apps.hammer.base.markdown.ProseHtml
import com.darkrockstudios.apps.hammer.base.markdown.stripAlignmentWrappers
import com.darkrockstudios.apps.hammer.common.data.references.ImageLayout
import com.darkrockstudios.apps.hammer.common.data.references.ImageReferenceSyntax
import com.darkrockstudios.apps.hammer.common.data.search.unescapeMarkdown
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.parser.MarkdownParser

/** One contiguous styled run of paragraph text. */
data class ProseSpan(
	val text: String,
	val bold: Boolean = false,
	val italic: Boolean = false,
	val strikethrough: Boolean = false,
	val code: Boolean = false,
	val link: String? = null,
)

/**
 * One item of a [ProseBlock.Listing]. Nested lists are flattened into the parent's [items] in reading
 * order, but each item keeps its own [level] (0-based nesting depth) and [ordered] flag so consumers
 * can reconstruct indentation and markers.
 */
data class ProseListItem(
	val spans: List<ProseSpan>,
	val level: Int,
	val ordered: Boolean,
)

/** A block-level markdown element, reduced to what the prose layout renders. */
sealed interface ProseBlock {
	/** One line of prose as the author typed it. */
	data class Paragraph(val spans: List<ProseSpan>, val align: ProseAlign? = null) : ProseBlock

	/** A blank line the author left between two passages. */
	data object Blank : ProseBlock

	data class Heading(val level: Int, val spans: List<ProseSpan>, val align: ProseAlign? = null) : ProseBlock
	data class Listing(val ordered: Boolean, val items: List<ProseListItem>) : ProseBlock
	data class Quote(val paragraphs: List<List<ProseSpan>>) : ProseBlock
	data class CodeBlock(val code: String) : ProseBlock
	data object Rule : ProseBlock
	data class Table(val header: List<List<ProseSpan>>, val rows: List<List<List<ProseSpan>>>) : ProseBlock

	/**
	 * A line that holds only a project image. It sits in running prose like a [Paragraph], so a
	 * format that cannot draw it writes [spans] in its place.
	 */
	data class Image(val imageId: Int, val name: String, val layout: ImageLayout = ImageLayout.DEFAULT) : ProseBlock {
		/** The image's name as a line of prose. */
		val spans: List<ProseSpan> get() = listOf(ProseSpan(name))
	}
}

/**
 * Parses [markdown] into renderable blocks using the GFM flavour, so `~~strike~~`, pipe tables, and
 * autolinks are recognized. Unknown syntax degrades to paragraph text.
 *
 * Prose keeps the shape the author gave it, which is what the editor shows them: every newline
 * starts a new [ProseBlock.Paragraph] and every blank line becomes a [ProseBlock.Blank]. CommonMark
 * would reflow both away, turning a page of dialogue into one packed block.
 *
 * With [keepBlankLines] off a lone blank line is dropped, leaving paragraphs to run together, and a
 * run of two or more is reduced to one: the break between passages or scenes.
 *
 * A line holding nothing but a project image that [imageName] names becomes a [ProseBlock.Image].
 * Any other image becomes text: a project image the name [imageName] gives it, or nothing when it
 * gives none, since its alt text carries no meaning; any other image its alt text.
 */
fun parseProseMarkdown(
	markdown: String,
	keepBlankLines: Boolean = true,
	imageName: (imageId: Int) -> String? = { null },
): List<ProseBlock> {
	val aligned = stripAlignmentWrappers(ProseHtml.normalizeLineEndings(markdown))
	val source = aligned.markdown
	val root = MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(source)
	val blocks = ProseWalker(source, aligned, imageName, linkDefinitions(root, source)).blocks(root)
	return if (keepBlankLines) blocks else blocks.withoutParagraphGaps()
}

/**
 * The images the prose formats lay out in one parsed document of [text]: each inline image that is the
 * only thing on its line of a top-level paragraph. One in a list or a quote, or used through a
 * reference, is written as its name.
 */
internal class StandaloneImages(val text: CharSequence) {
	private val loneImages = mutableMapOf<ASTNode, List<ASTNode>>()

	/** [image]'s layout when it is one of these images, else null. */
	fun layoutOf(image: ASTNode): ImageLayout? {
		val paragraph = image.parent?.takeIf { it.type == MarkdownElementTypes.PARAGRAPH } ?: return null
		if (paragraph.parent?.type != MarkdownElementTypes.MARKDOWN_FILE) return null
		val lone = loneImages.getOrPut(paragraph) { lineNodes(paragraph).mapNotNull(::loneImage) }
		return if (lone.any { it === image }) imageLayout(image, text) else null
	}
}

/** Where in [markdown] each image [StandaloneImages] lays out starts, with its layout. */
internal fun standaloneImageLayouts(markdown: String): Map<Int, ImageLayout> =
	MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(markdown).children
		.filter { it.type == MarkdownElementTypes.PARAGRAPH }
		.flatMap { paragraph -> lineNodes(paragraph).mapNotNull(::loneImage) }
		.associate { it.startOffset to imageLayout(it, markdown) }

private fun imageLayout(image: ASTNode, text: CharSequence): ImageLayout =
	image.findChildOfType(MarkdownElementTypes.INLINE_LINK)
		?.let { linkDestination(it, text) }
		?.let(ImageReferenceSyntax::parseLayout)
		?: ImageLayout.DEFAULT

/** The destination [link], an inline link, gives in [text], unescaped. */
private fun linkDestination(link: ASTNode, text: CharSequence): String? =
	link.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)
		?.getTextInNode(text)?.toString()
		?.removeSurrounding("<", ">")
		?.let { unescapeMarkdown(it) }
		?.takeIf { it.isNotBlank() }

/** The destination each link reference definition in [root] gives its label, by [referenceLabel]; the first of a label wins. */
private fun linkDefinitions(root: ASTNode, text: CharSequence): Map<String, String> {
	val definitions = mutableMapOf<String, String>()
	fun visit(node: ASTNode) {
		if (node.type != MarkdownElementTypes.LINK_DEFINITION) {
			node.children.forEach { visit(it) }
			return
		}
		val label = node.findChildOfType(MarkdownElementTypes.LINK_LABEL) ?: return
		val destination = linkDestination(node, text) ?: return
		definitions.getOrPut(referenceLabel(label, text)) { destination }
	}
	visit(root)
	return definitions
}

/** A link label as CommonMark matches it: without its brackets, case-folded, its whitespace collapsed. */
private fun referenceLabel(label: ASTNode, text: CharSequence): String =
	label.getTextInNode(text).toString()
		.removePrefix("[").removeSuffix("]")
		.trim().replace(WHITESPACE_RUN, " ").lowercase()

/** The inline image [line] holds with nothing else but whitespace, if any. */
private fun loneImage(line: List<ASTNode>): ASTNode? =
	line.filter { it.type != MarkdownTokenTypes.WHITE_SPACE }.singleOrNull()
		?.takeIf { it.type == MarkdownElementTypes.IMAGE && it.findChildOfType(MarkdownElementTypes.INLINE_LINK) != null }

/** [holder]'s inline nodes, cut into the lines the author typed. */
private fun lineNodes(holder: ASTNode): List<List<ASTNode>> {
	val lines = mutableListOf<List<ASTNode>>()
	var current = mutableListOf<ASTNode>()
	for (child in holder.children) {
		when (child.type) {
			MarkdownTokenTypes.EOL -> {
				lines += current
				current = mutableListOf()
			}

			// The trailing spaces of a hard break are redundant: the newline itself breaks here.
			MarkdownTokenTypes.HARD_LINE_BREAK -> Unit

			// A quote's own '>' markers sit inside the paragraph, on every line but the first.
			MarkdownTokenTypes.BLOCK_QUOTE -> Unit

			else -> current += child
		}
	}
	lines += current
	return lines
}

private fun List<ProseBlock>.withoutParagraphGaps(): List<ProseBlock> {
	val out = mutableListOf<ProseBlock>()
	var blanks = 0
	for (block in this) {
		if (block == ProseBlock.Blank) {
			blanks++
			continue
		}
		if (blanks >= 2) out += ProseBlock.Blank
		blanks = 0
		out += block
	}
	return out
}

/** True for the block kinds that make up running prose, as opposed to a structural block. */
internal val ProseBlock.isProseLine: Boolean
	get() = this is ProseBlock.Paragraph || this is ProseBlock.Blank || this is ProseBlock.Image

// ---------------------------------------------------------------------------
// AST walking
// ---------------------------------------------------------------------------

private val HEADING_LEVELS: Map<IElementType, Int> = mapOf(
	MarkdownElementTypes.ATX_1 to 1,
	MarkdownElementTypes.ATX_2 to 2,
	MarkdownElementTypes.ATX_3 to 3,
	MarkdownElementTypes.ATX_4 to 4,
	MarkdownElementTypes.ATX_5 to 5,
	MarkdownElementTypes.ATX_6 to 6,
	MarkdownElementTypes.SETEXT_1 to 1,
	MarkdownElementTypes.SETEXT_2 to 2,
)

private class ProseWalker(
	private val source: String,
	private val alignments: AlignedProse,
	private val imageName: (imageId: Int) -> String?,
	private val linkDefinitions: Map<String, String>,
) {
	private class OpenTag(val name: String, val style: TagStyle)

	/** The styled inline HTML tags open at the node being collected, and where each enclosing element's own begin. */
	private val openTags = ArrayList<OpenTag>()
	private val scopeBases = ArrayList<Int>()

	/**
	 * Walks the top level, keeping the blank lines between prose passages. A run of newlines
	 * separating two paragraphs is one more than the blank lines it contains; only prose gets them,
	 * because a heading, list or rule carries its own spacing already.
	 */
	fun blocks(root: ASTNode): List<ProseBlock> {
		val out = mutableListOf<ProseBlock>()
		var newlines = 0
		var afterProse = false

		for (child in root.children) {
			if (child.type == MarkdownTokenTypes.EOL) {
				newlines++
				continue
			}
			if (child.type == MarkdownTokenTypes.WHITE_SPACE) continue

			val produced = block(child)
			if (produced.isEmpty()) continue

			if (afterProse && produced.first().isProseLine) {
				val blanks = (newlines - 1).coerceIn(0, ProseHtml.MAX_CONSECUTIVE_BREAKS)
				repeat(blanks) { out += ProseBlock.Blank }
			}
			out += produced
			afterProse = produced.last().isProseLine
			newlines = 0
		}

		return out
	}

	private fun block(node: ASTNode): List<ProseBlock> = when (node.type) {
		MarkdownElementTypes.PARAGRAPH -> paragraphs(node)

		in HEADING_LEVELS -> listOfNotNull(heading(node))

		MarkdownElementTypes.UNORDERED_LIST ->
			listOf(ProseBlock.Listing(ordered = false, items = listItems(node, level = 0, ordered = false)))

		MarkdownElementTypes.ORDERED_LIST ->
			listOf(ProseBlock.Listing(ordered = true, items = listItems(node, level = 0, ordered = true)))

		MarkdownElementTypes.BLOCK_QUOTE ->
			listOfNotNull(quoteParagraphs(node).ifEmpty { null }?.let { ProseBlock.Quote(it) })

		MarkdownElementTypes.CODE_FENCE -> listOf(ProseBlock.CodeBlock(fenceContent(node)))
		MarkdownElementTypes.CODE_BLOCK -> listOf(ProseBlock.CodeBlock(indentedCode(node)))

		MarkdownTokenTypes.HORIZONTAL_RULE -> listOf(ProseBlock.Rule)

		GFMElementTypes.TABLE -> listOfNotNull(table(node))

		// Reference-link definitions produce no output.
		MarkdownElementTypes.LINK_DEFINITION -> emptyList()

		else -> paragraphs(node)
	}

	/** A paragraph node, split into one block per line the author typed. */
	private fun paragraphs(node: ASTNode): List<ProseBlock> =
		if (node.children.isEmpty()) {
			listOfNotNull(inline(node).ifEmpty { null }?.let { ProseBlock.Paragraph(it, alignments.alignmentAt(node.startOffset)) })
		} else {
			lineNodes(node).mapNotNull { line ->
				imageLine(line) ?: lineSpans(line).ifEmpty { null }?.let {
					ProseBlock.Paragraph(it, line.firstOrNull()?.let { first -> alignments.alignmentAt(first.startOffset) })
				}
			}
		}

	/** The inline content of [holder], cut at every newline the author typed. */
	private fun lines(holder: ASTNode): List<List<ProseSpan>> =
		lineNodes(holder).mapNotNull { lineSpans(it).ifEmpty { null } }

	private fun lineSpans(line: List<ASTNode>): List<ProseSpan> {
		val spans = mutableListOf<ProseSpan>()
		collectAll(line, Flags(), spans)
		return normalise(spans)
	}

	/**
	 * The [ProseBlock.Image] for a line that is one named project image and nothing else. Its name
	 * is normalised as the line's text would be, so [ProseBlock.Image.spans] match that text exactly.
	 */
	private fun imageLine(line: List<ASTNode>): ProseBlock.Image? {
		val image = loneImage(line) ?: return null
		val source = image.findChildOfType(MarkdownElementTypes.INLINE_LINK)?.let(::linkDestination) ?: return null
		val imageId = ImageReferenceSyntax.parseId(source) ?: return null
		val name = imageName(imageId)
			?.let { normalise(listOf(ProseSpan(it))).singleOrNull()?.text }
			?: return null
		return ProseBlock.Image(imageId, name, ImageReferenceSyntax.parseLayout(source))
	}

	private fun heading(node: ASTNode): ProseBlock? {
		val content = node.findChildOfType(MarkdownTokenTypes.ATX_CONTENT)
			?: node.findChildOfType(MarkdownTokenTypes.SETEXT_CONTENT)
			?: return null
		val spans = inline(content).ifEmpty { return null }
		return ProseBlock.Heading(
			level = HEADING_LEVELS.getValue(node.type),
			spans = spans,
			align = alignments.alignmentAt(node.startOffset),
		)
	}

	private fun listItems(listNode: ASTNode, level: Int, ordered: Boolean): List<ProseListItem> {
		val items = mutableListOf<ProseListItem>()
		for (item in listNode.children) {
			if (item.type != MarkdownElementTypes.LIST_ITEM) continue
			val spans = mutableListOf<ProseSpan>()
			fun flush() {
				if (spans.isNotEmpty()) {
					items += ProseListItem(spans.toList(), level = level, ordered = ordered)
					spans.clear()
				}
			}
			for (child in item.children) {
				when (child.type) {
					MarkdownElementTypes.PARAGRAPH -> {
						if (spans.isNotEmpty()) spans += ProseSpan("\n")
						spans += inline(child)
					}
					// Nested lists keep reading order: emit this item's text, then the deeper items.
					MarkdownElementTypes.UNORDERED_LIST -> {
						flush()
						items += listItems(child, level = level + 1, ordered = false)
					}
					MarkdownElementTypes.ORDERED_LIST -> {
						flush()
						items += listItems(child, level = level + 1, ordered = true)
					}
					else -> Unit
				}
			}
			flush()
		}
		return items
	}

	private fun quoteParagraphs(node: ASTNode): List<List<ProseSpan>> {
		val paragraphs = mutableListOf<List<ProseSpan>>()
		for (child in node.children) {
			when (child.type) {
				MarkdownElementTypes.BLOCK_QUOTE -> paragraphs += quoteParagraphs(child)
				MarkdownTokenTypes.BLOCK_QUOTE,
				MarkdownTokenTypes.EOL,
				MarkdownTokenTypes.WHITE_SPACE,
				-> Unit

				// A quoted passage keeps its lines, the same as prose outside the quote.
				else -> paragraphs += lines(child)
			}
		}
		return paragraphs
	}

	private fun fenceContent(node: ASTNode): String {
		val lines = mutableListOf<String>()
		var current: String? = null
		var pastOpeningLine = false
		for (child in node.children) {
			when (child.type) {
				MarkdownTokenTypes.CODE_FENCE_END -> break
				MarkdownTokenTypes.EOL -> {
					if (pastOpeningLine) lines += current.orEmpty()
					pastOpeningLine = true
					current = null
				}

				MarkdownTokenTypes.CODE_FENCE_CONTENT ->
					current = current.orEmpty() + child.getTextInNode(source)

				else -> Unit
			}
		}
		current?.let { lines += it }
		return lines.joinToString("\n")
	}

	private fun indentedCode(node: ASTNode): String =
		node.children
			.filter { it.type == MarkdownTokenTypes.CODE_LINE }
			.joinToString("\n") {
				it.getTextInNode(source).toString().removePrefix("    ").removePrefix("\t")
			}

	private fun table(node: ASTNode): ProseBlock.Table? {
		val header = node.children.firstOrNull { it.type == GFMElementTypes.HEADER }
			?.let { cells(it) } ?: return null
		val rows = node.children
			.filter { it.type == GFMElementTypes.ROW }
			.map { row -> cells(row) }
		return ProseBlock.Table(header = header, rows = rows)
	}

	private fun cells(row: ASTNode): List<List<ProseSpan>> =
		row.children.filter { it.type == GFMTokenTypes.CELL }.map { inline(it) }

	// -- inline content ------------------------------------------------------

	private data class Flags(
		val bold: Boolean = false,
		val italic: Boolean = false,
		val strikethrough: Boolean = false,
		val link: String? = null,
	)

	private fun inline(holder: ASTNode): List<ProseSpan> {
		val raw = mutableListOf<ProseSpan>()
		collectAll(holder.children.ifEmpty { listOf(holder) }, Flags(), raw)
		return normalise(raw)
	}

	/** Collects [nodes] as one element's content: an inline HTML tag left open in it closes at its end, as in the editor. */
	private fun collectAll(nodes: List<ASTNode>, flags: Flags, out: MutableList<ProseSpan>) {
		scopeBases += openTags.size
		nodes.forEach { collect(it, flags, out) }
		val base = scopeBases.removeAt(scopeBases.lastIndex)
		while (openTags.size > base) openTags.removeAt(openTags.lastIndex)
	}

	/**
	 * Applies [tag] to the text after it, when it is one the editor writes for a style its markdown
	 * cannot place there (ComposeTextEditor's `InlineHtml.kt`), and says whether it did. Any other tag,
	 * and a closing tag that closes nothing open, is text. One closing a tag opened outside the current
	 * element is dropped; that tag closes with its element.
	 */
	private fun applyHtmlTag(tag: String): Boolean {
		val match = HTML_TAG_REGEX.matchEntire(tag) ?: return false
		val name = match.groupValues[2].lowercase()
		val style = TAG_STYLES[name] ?: return false
		if (match.groupValues[1].isEmpty()) {
			openTags += OpenTag(name, style)
			return true
		}
		val base = scopeBases.lastOrNull() ?: 0
		if (openTags.size > base && openTags.last().name == name) {
			openTags.removeAt(openTags.lastIndex)
			return true
		}
		return openTags.any { it.name == name }
	}

	private fun collect(node: ASTNode, flags: Flags, out: MutableList<ProseSpan>) {
		when (node.type) {
			MarkdownElementTypes.EMPH ->
				collectAll(node.children.drop(1).dropLast(1), flags.copy(italic = true), out)

			MarkdownElementTypes.STRONG ->
				collectAll(node.children.drop(2).dropLast(2), flags.copy(bold = true), out)

			GFMElementTypes.STRIKETHROUGH ->
				collectAll(trimEqualDelimiters(node.children, GFMTokenTypes.TILDE), flags.copy(strikethrough = true), out)

			MarkdownElementTypes.CODE_SPAN -> {
				val text = node.children
					.drop(1).dropLast(1)
					.joinToString("") { it.getTextInNode(source) }
					.replace('\n', ' ')
					.trim()
				if (text.isNotEmpty()) out += span(text, flags).copy(code = true)
			}

			MarkdownElementTypes.INLINE_LINK -> {
				val url = linkDestination(node)
				linkText(node)?.let { collect(it, flags.copy(link = url ?: flags.link), out) }
			}

			MarkdownElementTypes.FULL_REFERENCE_LINK,
			MarkdownElementTypes.SHORT_REFERENCE_LINK,
			-> referenceLink(node, flags, out)

			MarkdownElementTypes.IMAGE -> {
				val link = node.findChildOfType(MarkdownElementTypes.INLINE_LINK)
				val imageId = link?.let(::linkDestination)?.let(ImageReferenceSyntax::parseId)
				if (imageId != null) {
					imageName(imageId)?.let { out += span(it, flags) }
				} else {
					link?.let(::linkText)?.let { collect(it, flags, out) }
				}
			}

			MarkdownElementTypes.LINK_TEXT ->
				collectAll(node.children.drop(1).dropLast(1), flags, out)

			MarkdownElementTypes.AUTOLINK -> {
				val url = node.getTextInNode(source).toString().removeSurrounding("<", ">")
				out += span(url, flags.copy(link = url))
			}

			GFMTokenTypes.GFM_AUTOLINK -> {
				val url = node.getTextInNode(source).toString()
				out += span(url, flags.copy(link = url))
			}

			MarkdownTokenTypes.HARD_LINE_BREAK -> out += span("\n", flags)

			MarkdownTokenTypes.HTML_TAG -> {
				val tag = node.getTextInNode(source).toString()
				if (!applyHtmlTag(tag)) out += span(tag, flags)
			}

			MarkdownTokenTypes.EOL,
			MarkdownTokenTypes.WHITE_SPACE,
			-> out += span(" ", flags)

			else -> if (node.children.isEmpty()) {
				out += span(unescapeMarkdown(node.getTextInNode(source)), flags)
			} else {
				collectAll(node.children, flags, out)
			}
		}
	}

	/**
	 * A reference link is a link to the destination its label is defined with. With no definition it
	 * is no link, so it stays as typed, brackets and all.
	 */
	private fun referenceLink(node: ASTNode, flags: Flags, out: MutableList<ProseSpan>) {
		val label = node.findChildOfType(MarkdownElementTypes.LINK_LABEL)
		val destination = label?.let { linkDefinitions[referenceLabel(it, source)] }
		val text = node.findChildOfType(MarkdownElementTypes.LINK_TEXT) ?: label
		if (destination != null && text != null) {
			collectAll(text.children.drop(1).dropLast(1), flags.copy(link = destination), out)
		} else {
			node.children.forEach { collectAll(it.children.ifEmpty { listOf(it) }, flags, out) }
		}
	}

	private fun span(text: String, flags: Flags): ProseSpan {
		val tags = openTags.map { it.style }
		return ProseSpan(
			text = text,
			bold = flags.bold || TagStyle.BOLD in tags,
			italic = flags.italic || TagStyle.ITALIC in tags,
			strikethrough = flags.strikethrough || TagStyle.STRIKETHROUGH in tags,
			code = TagStyle.CODE in tags,
			link = flags.link,
		)
	}

	private fun linkText(node: ASTNode): ASTNode? =
		node.findChildOfType(MarkdownElementTypes.LINK_TEXT)

	private fun linkDestination(node: ASTNode): String? = linkDestination(node, source)

	private fun trimEqualDelimiters(children: List<ASTNode>, delimiter: IElementType): List<ASTNode> {
		var left = 0
		var right = children.lastIndex
		while (left < right && children[left].type == delimiter && children[right].type == delimiter) {
			left++
			right--
		}
		return children.subList(left, right + 1)
	}

	/** Merges adjacent same-style runs, collapses doubled spaces, trims the paragraph edges. */
	private fun normalise(spans: List<ProseSpan>): List<ProseSpan> {
		val merged = mutableListOf<ProseSpan>()
		for (s in spans) {
			val last = merged.lastOrNull()
			if (last != null && !last.code && !s.code && last.copy(text = "") == s.copy(text = "")) {
				merged[merged.lastIndex] = last.copy(text = last.text + s.text)
			} else {
				merged += s
			}
		}
		// A hard break lexes as the trailing spaces plus a separate EOL, so spaces can
		// straddle the newline we emit; strip them rather than render a stray indent.
		val collapsed = merged.map { s ->
			if (s.code) s
			else s.copy(text = s.text.replace(SPACE_AROUND_NEWLINE, "\n").replace(MULTI_SPACE, " "))
		}
		return collapsed
			.mapIndexed { index, s ->
				var text = s.text
				if (index == 0) text = text.trimStart()
				if (index == collapsed.lastIndex) text = text.trimEnd()
				s.copy(text = text)
			}
			.filter { it.text.isNotEmpty() }
	}
}

/** What an inline HTML tag the editor writes does to prose. NONE is a style prose has no field for: underline, highlight, colour, size. */
private enum class TagStyle { BOLD, ITALIC, STRIKETHROUGH, CODE, NONE }

private val TAG_STYLES: Map<String, TagStyle> = mapOf(
	"em" to TagStyle.ITALIC,
	"i" to TagStyle.ITALIC,
	"strong" to TagStyle.BOLD,
	"b" to TagStyle.BOLD,
	"del" to TagStyle.STRIKETHROUGH,
	"s" to TagStyle.STRIKETHROUGH,
	"strike" to TagStyle.STRIKETHROUGH,
	"code" to TagStyle.CODE,
	"u" to TagStyle.NONE,
	"ins" to TagStyle.NONE,
	"mark" to TagStyle.NONE,
	"span" to TagStyle.NONE,
	"font" to TagStyle.NONE,
)

private val HTML_TAG_REGEX = Regex("""^<(/?)([A-Za-z][A-Za-z0-9]*)(?:\s[^>]*)?/?>$""")
private val WHITESPACE_RUN = Regex("""\s+""")
private val MULTI_SPACE = Regex(" {2,}")
private val SPACE_AROUND_NEWLINE = Regex(" *\n *")
