package com.darkrockstudios.apps.hammer.utilities

import com.darkrockstudios.apps.hammer.base.markdown.ProseHtml
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.parser.LinkMap
import org.intellij.markdown.parser.MarkdownParser
import org.owasp.html.Encoding

/**
 * Markdown reduced to the text a reader sees, for places that cannot render it (meta tags, card
 * previews). Raw HTML is kept verbatim and entities are decoded; callers escape on output.
 */
object MarkdownPlainText {
	private val parser = MarkdownParser(GFMFlavourDescriptor())

	fun toPlainText(markdown: String): String {
		if (markdown.isBlank()) return ""
		val source = ProseHtml.normalizeLineEndings(markdown)
		val out = StringBuilder()
		val tree = parser.buildMarkdownTreeFromString(source)
		walk(tree, source, LinkMap.buildLinkMap(tree, source), out, inCode = false)
		return out.toString()
			.replace(Regex("[ \t]*\n[ \t\n]*"), "\n")
			.trim()
	}

	private fun walk(node: ASTNode, text: String, links: LinkMap, out: StringBuilder, inCode: Boolean) {
		val type = node.type
		when {
			type == MarkdownElementTypes.INLINE_LINK -> {
				// Drop the brackets around the text, and the destination and title entirely.
				node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_TEXT }
					?.children?.drop(1)?.dropLast(1)?.forEach { walk(it, text, links, out, inCode) }
			}

			// A reference link without a matching definition is just bracketed prose, so its brackets stay.
			type == MarkdownElementTypes.FULL_REFERENCE_LINK || type == MarkdownElementTypes.SHORT_REFERENCE_LINK -> {
				val label = node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_LABEL }
				if (label == null || links.getLinkInfo(label.getTextInNode(text)) == null) {
					node.children.forEach { walk(it, text, links, out, inCode) }
				} else {
					val shown = node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_TEXT } ?: label
					shown.children.drop(1).dropLast(1).forEach { walk(it, text, links, out, inCode) }
				}
			}

			type == MarkdownElementTypes.LINK_DEFINITION -> Unit

			node.children.isEmpty() -> {
				val raw = node.getTextInNode(text)
				when {
					type == MarkdownTokenTypes.HARD_LINE_BREAK -> out.append('\n')
					type in SKIPPED_LEAVES -> Unit
					inCode || type in LITERAL_LEAVES -> out.append(raw)
					else -> out.append(raw.decoded())
				}
				if (type == GFMTokenTypes.CELL) out.append(' ')
			}

			else -> {
				val markers = MARKERS_BY_PARENT[type]
				val childInCode = inCode || type == MarkdownElementTypes.CODE_SPAN
				node.children.forEachIndexed { i, child ->
					if (markers != null && child.type in markers) return@forEachIndexed
					if (child.isEmailAutolinkBracket(node.children, i)) return@forEachIndexed
					walk(child, text, links, out, childInCode)
				}
				when (type) {
					in BLOCKS, GFMElementTypes.ROW, GFMElementTypes.HEADER -> out.append('\n')
					GFMTokenTypes.CELL -> out.append(' ')
				}
			}
		}
	}

	// The parser puts an email autolink's brackets beside it rather than inside an AUTOLINK node.
	private fun ASTNode.isEmailAutolinkBracket(siblings: List<ASTNode>, index: Int): Boolean = when (type) {
		MarkdownTokenTypes.LT -> siblings.getOrNull(index + 1)?.type == MarkdownTokenTypes.EMAIL_AUTOLINK
		MarkdownTokenTypes.GT -> siblings.getOrNull(index - 1)?.type == MarkdownTokenTypes.EMAIL_AUTOLINK
		else -> false
	}

	// A backslash before ASCII punctuation is an escape; elsewhere it is literal. One pass, so an escaped `&` stays literal.
	private fun CharSequence.decoded(): String = replace(ESCAPE_OR_ENTITY) { match ->
		match.groups[1]?.value ?: Encoding.decodeHtml(match.value, false)
	}

	private val ESCAPE_OR_ENTITY =
		Regex("\\\\([!-/:-@\\[-`{-~])|&(?:#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[A-Za-z][A-Za-z0-9]{1,31});")

	private val LITERAL_LEAVES: Set<IElementType> = setOf(
		MarkdownTokenTypes.HTML_TAG,
		MarkdownTokenTypes.HTML_BLOCK_CONTENT,
		MarkdownTokenTypes.CODE_FENCE_CONTENT,
		MarkdownTokenTypes.CODE_LINE,
	)

	private val BLOCKS = setOf(
		MarkdownElementTypes.PARAGRAPH,
		MarkdownElementTypes.ATX_1, MarkdownElementTypes.ATX_2, MarkdownElementTypes.ATX_3,
		MarkdownElementTypes.ATX_4, MarkdownElementTypes.ATX_5, MarkdownElementTypes.ATX_6,
		MarkdownElementTypes.SETEXT_1, MarkdownElementTypes.SETEXT_2,
		MarkdownElementTypes.CODE_FENCE, MarkdownElementTypes.CODE_BLOCK,
		MarkdownElementTypes.HTML_BLOCK, MarkdownElementTypes.BLOCK_QUOTE,
		MarkdownElementTypes.LIST_ITEM,
	)

	private val SKIPPED_LEAVES: Set<IElementType> = setOf(
		MarkdownTokenTypes.ATX_HEADER,
		MarkdownTokenTypes.SETEXT_1,
		MarkdownTokenTypes.SETEXT_2,
		MarkdownTokenTypes.LIST_BULLET,
		MarkdownTokenTypes.LIST_NUMBER,
		MarkdownTokenTypes.BLOCK_QUOTE,
		MarkdownTokenTypes.CODE_FENCE_START,
		MarkdownTokenTypes.CODE_FENCE_END,
		MarkdownTokenTypes.FENCE_LANG,
		MarkdownTokenTypes.HORIZONTAL_RULE,
		GFMTokenTypes.TABLE_SEPARATOR,
		GFMTokenTypes.CHECK_BOX,
	)

	// Delimiters sit directly under the node they delimit.
	private val MARKERS_BY_PARENT: Map<IElementType, Set<IElementType>> = mapOf(
		MarkdownElementTypes.EMPH to setOf(MarkdownTokenTypes.EMPH),
		MarkdownElementTypes.STRONG to setOf(MarkdownTokenTypes.EMPH),
		MarkdownElementTypes.CODE_SPAN to setOf(MarkdownTokenTypes.BACKTICK),
		MarkdownElementTypes.IMAGE to setOf(MarkdownTokenTypes.EXCLAMATION_MARK),
		MarkdownElementTypes.AUTOLINK to setOf(MarkdownTokenTypes.LT, MarkdownTokenTypes.GT),
		GFMElementTypes.STRIKETHROUGH to setOf(GFMTokenTypes.TILDE),
	)
}
