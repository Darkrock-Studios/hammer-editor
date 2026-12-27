package data.export

import com.darkrockstudios.apps.hammer.base.markdown.ProseAlign
import com.darkrockstudios.apps.hammer.common.data.export.ProseBlock
import com.darkrockstudios.apps.hammer.common.data.export.ProseSpan
import com.darkrockstudios.apps.hammer.common.data.export.argbHexToPdfColor
import com.darkrockstudios.apps.hammer.common.data.export.parseProseMarkdown
import com.darkrockstudios.apps.hammer.common.data.export.pdfAlign
import com.conamobile.pdfkmp.style.TextAlign
import com.conamobile.pdfkmp.style.TextDirection
import org.junit.jupiter.api.Test
import com.darkrockstudios.apps.hammer.common.data.references.ImageAlign
import com.darkrockstudios.apps.hammer.common.data.references.ImageLayout
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PdfProseMarkdownTest {

	private fun List<ProseSpan>.plain(): String = joinToString("") { it.text }

	private fun paragraph(block: ProseBlock): ProseBlock.Paragraph = assertIs(block)

	@Test
	fun `blank input produces no blocks`() {
		assertTrue(parseProseMarkdown("").isEmpty())
		assertTrue(parseProseMarkdown("   \n\n  ").isEmpty())
	}

	@Test
	fun `every authored line becomes its own paragraph`() {
		val blocks = parseProseMarkdown("First line.\nSecond line.\nThird line.")

		assertEquals(3, blocks.size)
		assertEquals("First line.", paragraph(blocks[0]).spans.plain())
		assertEquals("Second line.", paragraph(blocks[1]).spans.plain())
		assertEquals("Third line.", paragraph(blocks[2]).spans.plain())
	}

	@Test
	fun `a blank line between passages survives as a blank block`() {
		val blocks = parseProseMarkdown("First passage.\n\nSecond passage.")

		assertEquals(3, blocks.size)
		assertEquals("First passage.", paragraph(blocks[0]).spans.plain())
		assertIs<ProseBlock.Blank>(blocks[1])
		assertEquals("Second passage.", paragraph(blocks[2]).spans.plain())
	}

	@Test
	fun `a lone blank line is dropped when not kept`() {
		val blocks = parseProseMarkdown("First passage.\n\nSecond passage.", keepBlankLines = false)

		assertEquals(2, blocks.size)
		assertEquals("First passage.", paragraph(blocks[0]).spans.plain())
		assertEquals("Second passage.", paragraph(blocks[1]).spans.plain())
	}

	@Test
	fun `a run of blank lines leaves one break when not kept`() {
		val blocks = parseProseMarkdown(
			"First.\n\nSecond.\n\n\n\n\nNew scene.",
			keepBlankLines = false,
		)

		assertEquals(4, blocks.size)
		assertEquals("Second.", paragraph(blocks[1]).spans.plain())
		assertIs<ProseBlock.Blank>(blocks[2])
		assertEquals("New scene.", paragraph(blocks[3]).spans.plain())
	}

	@Test
	fun `each blank line of a run counts`() {
		val blocks = parseProseMarkdown("First passage.\n\n\n\nSecond passage.")

		assertEquals(3, blocks.count { it is ProseBlock.Blank })
	}

	@Test
	fun `a blank line beside a heading is left to the heading's own spacing`() {
		val blocks = parseProseMarkdown("## Chapter One\n\nThe prose.\n\n\n## Chapter Two")

		assertEquals(0, blocks.count { it is ProseBlock.Blank })
	}

	@Test
	fun `Windows line endings lay out like any other`() {
		val unix = parseProseMarkdown("First line.\nSecond line.\n\nAfter a blank line.")
		val windows = parseProseMarkdown("First line.\r\nSecond line.\r\n\r\nAfter a blank line.")

		assertEquals(unix, windows)
	}

	@Test
	fun `emphasis produces styled spans`() {
		val blocks = parseProseMarkdown("Plain **bold** and *italic* and ***both***.")

		val spans = paragraph(blocks.single()).spans
		assertEquals("Plain bold and italic and both.", spans.plain())

		val bold = spans.single { it.text == "bold" }
		assertTrue(bold.bold)
		assertTrue(!bold.italic)

		val italic = spans.single { it.text == "italic" }
		assertTrue(italic.italic)
		assertTrue(!italic.bold)

		val both = spans.single { it.text == "both" }
		assertTrue(both.bold)
		assertTrue(both.italic)
	}

	@Test
	fun `strikethrough produces styled spans`() {
		val blocks = parseProseMarkdown("This is ~~gone~~ now.")

		val spans = paragraph(blocks.single()).spans
		assertEquals("This is gone now.", spans.plain())
		assertTrue(spans.single { it.text == "gone" }.strikethrough)
	}

	@Test
	fun `the inline HTML the editor writes for stacked styles is read as those styles`() {
		val blocks = parseProseMarkdown("<strong><em>---A few weeks later---</em></strong>\n# <EM>Part</EM> One")

		assertEquals(listOf(ProseSpan("---A few weeks later---", bold = true, italic = true)), paragraph(blocks[0]).spans)
		assertEquals(
			listOf(ProseSpan("Part", italic = true), ProseSpan(" One")),
			assertIs<ProseBlock.Heading>(blocks[1]).spans,
		)
	}

	@Test
	fun `each styled tag sets its style, and one prose has no style for keeps just its text`() {
		val blocks = parseProseMarkdown(
			"""<b>b</b> <i>i</i> <del>d</del> <s>s</s> <strike>k</strike> <code>c</code> """ +
				"""<u>u</u> <mark>m</mark> <span style="color:#f00">r</span> <ins>n</ins> <font color="red">f</font>""",
		)

		assertEquals(
			listOf(
				ProseSpan("b", bold = true),
				ProseSpan(" "),
				ProseSpan("i", italic = true),
				ProseSpan(" "),
				ProseSpan("d", strikethrough = true),
				ProseSpan(" "),
				ProseSpan("s", strikethrough = true),
				ProseSpan(" "),
				ProseSpan("k", strikethrough = true),
				ProseSpan(" "),
				ProseSpan("c", code = true),
				ProseSpan(" u m r n f"),
			),
			paragraph(blocks.single()).spans,
		)
	}

	@Test
	fun `tags mix with markdown emphasis in alternating runs`() {
		val blocks = parseProseMarkdown("<em>one</em> plain <em>two</em> plain *three* and **<em>both</em>**")

		assertEquals(
			listOf(
				ProseSpan("one", italic = true),
				ProseSpan(" plain "),
				ProseSpan("two", italic = true),
				ProseSpan(" plain "),
				ProseSpan("three", italic = true),
				ProseSpan(" and "),
				ProseSpan("both", bold = true, italic = true),
			),
			paragraph(blocks.single()).spans,
		)
	}

	@Test
	fun `a tag left open ends with its line, and stray, unknown, escaped or coded tags stay text`() {
		val blocks = parseProseMarkdown("<em>open\nnext <q>q</q> x</strong>\n\\<em>escaped\\</em> `<em>code</em>`")

		assertEquals(listOf(ProseSpan("open", italic = true)), paragraph(blocks[0]).spans)
		assertEquals(listOf(ProseSpan("next <q>q</q> x</strong>")), paragraph(blocks[1]).spans)
		assertEquals(
			listOf(ProseSpan("<em>escaped</em> "), ProseSpan("<em>code</em>", code = true)),
			paragraph(blocks[2]).spans,
		)
	}

	@Test
	fun `backslash escapes resolve to bare punctuation without styling`() {
		val blocks = parseProseMarkdown("""Keep \*these\* literal \(and these\).""")

		val spans = paragraph(blocks.single()).spans
		assertEquals("Keep *these* literal (and these).", spans.plain())
		assertTrue(spans.none { it.italic || it.bold })
	}

	@Test
	fun `atx headings carry their level`() {
		val blocks = parseProseMarkdown("# Title\n\n### Sub\n\nBody.")

		val h1 = assertIs<ProseBlock.Heading>(blocks[0])
		assertEquals(1, h1.level)
		assertEquals("Title", h1.spans.plain())

		val h3 = assertIs<ProseBlock.Heading>(blocks[1])
		assertEquals(3, h3.level)
		assertEquals("Sub", h3.spans.plain())

		paragraph(blocks[2])
	}

	@Test
	fun `horizontal rule becomes a rule block`() {
		val blocks = parseProseMarkdown("Before.\n\n---\n\nAfter.")

		assertEquals(3, blocks.size)
		assertIs<ProseBlock.Rule>(blocks[1])
	}

	@Test
	fun `unordered list keeps inline styling per item`() {
		val blocks = parseProseMarkdown("- plain item\n- **bold** item")

		val list = assertIs<ProseBlock.Listing>(blocks.single())
		assertTrue(!list.ordered)
		assertEquals(2, list.items.size)
		assertEquals("plain item", list.items[0].spans.plain())
		assertEquals("bold item", list.items[1].spans.plain())
		assertTrue(list.items[1].spans.first { it.text == "bold" }.bold)
	}

	@Test
	fun `ordered list is marked ordered`() {
		val blocks = parseProseMarkdown("1. first\n2. second")

		val list = assertIs<ProseBlock.Listing>(blocks.single())
		assertTrue(list.ordered)
		assertEquals(listOf("first", "second"), list.items.map { it.spans.plain() })
	}

	@Test
	fun `a numbered line inside a passage stays prose unless it numbers from 1`() {
		val blocks = parseProseMarkdown("The flood came.\n2026. It rained.")

		assertEquals(listOf("The flood came.", "2026. It rained."), blocks.map { paragraph(it).spans.plain() })
	}

	@Test
	fun `nested list items carry their nesting level in reading order`() {
		val blocks = parseProseMarkdown("- parent\n    - child\n- sibling")

		val list = assertIs<ProseBlock.Listing>(blocks.single())
		assertEquals(listOf("parent", "child", "sibling"), list.items.map { it.spans.plain() })
		assertEquals(listOf(0, 1, 0), list.items.map { it.level })
	}

	@Test
	fun `inline link is styled with its destination`() {
		val blocks = parseProseMarkdown("See [the site](https://example.com) today.")

		val spans = paragraph(blocks.single()).spans
		assertEquals("See the site today.", spans.plain())
		assertEquals("https://example.com", spans.single { it.text == "the site" }.link)
		assertNull(spans.first().link)
	}

	@Test
	fun `standalone link paragraph is a single linked span`() {
		val blocks = parseProseMarkdown("[the site](https://example.com)")

		val spans = paragraph(blocks.single()).spans
		val span = spans.single()
		assertEquals("the site", span.text)
		assertEquals("https://example.com", span.link)
	}

	@Test
	fun `bracketed text with no definition stays as typed`() {
		val blocks = parseProseMarkdown("word1[word2] and [word3] and [a][b] and [*styled*].")

		assertEquals(
			listOf(
				ProseSpan("word1[word2] and [word3] and [a][b] and ["),
				ProseSpan("styled", italic = true),
				ProseSpan("]."),
			),
			paragraph(blocks.single()).spans,
		)
	}

	@Test
	fun `a reference link with a definition links to its destination`() {
		val blocks = parseProseMarkdown("See [the site], [it][The  SITE] and [the site][].\n\n[The Site]: https://example.com")

		val spans = paragraph(blocks.single()).spans
		assertEquals("See the site, it and the site.", spans.plain())
		assertEquals(
			listOf("https://example.com"),
			spans.filter { it.text == "the site" || it.text == "it" }.map { it.link }.distinct(),
		)
		assertEquals(3, spans.count { it.link != null })
	}

	@Test
	fun `a link's destination has its character references and escapes decoded`() {
		val blocks = parseProseMarkdown(
			"See [this](https://example.com/?a=1&amp;b=\\_2&lt;) and [that][ref].\n\n" +
				"[ref]: <https://example.com/?c=&quot;3&quot;&amp;lt;>"
		)

		val spans = paragraph(blocks.single()).spans
		assertEquals("https://example.com/?a=1&b=_2<", spans.single { it.text == "this" }.link)
		assertEquals("https://example.com/?c=\"3\"&lt;", spans.single { it.text == "that" }.link)
	}

	@Test
	fun `inline code is flagged and keeps its text verbatim`() {
		val blocks = parseProseMarkdown("Run `the *command*` now.")

		val spans = paragraph(blocks.single()).spans
		val code = spans.single { it.code }
		assertEquals("the *command*", code.text)
	}

	@Test
	fun `hard line break parts the lines just as a plain newline does`() {
		val blocks = parseProseMarkdown("line one  \nline two")

		assertEquals(2, blocks.size)
		assertEquals("line one", paragraph(blocks[0]).spans.plain())
		assertEquals("line two", paragraph(blocks[1]).spans.plain())
	}

	@Test
	fun `a quoted passage keeps its lines`() {
		val blocks = parseProseMarkdown("> quote line one\n> quote line two")

		val quote = assertIs<ProseBlock.Quote>(blocks.single())
		assertEquals(2, quote.paragraphs.size)
		assertEquals("quote line one", quote.paragraphs[0].plain())
		assertEquals("quote line two", quote.paragraphs[1].plain())
	}

	@Test
	fun `fenced code block keeps lines including blank ones`() {
		val blocks = parseProseMarkdown("```\nfirst\n\nsecond\n```")

		val code = assertIs<ProseBlock.CodeBlock>(blocks.single())
		assertEquals("first\n\nsecond", code.code)
	}

	@Test
	fun `blockquote collects its paragraphs`() {
		val blocks = parseProseMarkdown("> quoted text\n>\n> more quoted")

		val quote = assertIs<ProseBlock.Quote>(blocks.single())
		assertEquals(listOf("quoted text", "more quoted"), quote.paragraphs.map { it.plain() })
	}

	@Test
	fun `pipe table parses header and rows`() {
		val blocks = parseProseMarkdown("| a | b |\n|---|---|\n| one | **two** |")

		val table = assertIs<ProseBlock.Table>(blocks.single())
		assertEquals(listOf("a", "b"), table.header.map { it.plain() })
		assertEquals(listOf("one", "two"), table.rows.single().map { it.plain() })
		assertTrue(table.rows.single()[1].single().bold)
	}

	@Test
	fun `argb hex theme colors convert to pdf colors`() {
		val color = argbHexToPdfColor("#FF3366CC")
		assertEquals(0x33 / 255f, color!!.red)
		assertEquals(0x66 / 255f, color.green)
		assertEquals(0xCC / 255f, color.blue)

		assertEquals(color, argbHexToPdfColor("3366CC"))
		assertNull(argbHexToPdfColor("not-a-color"))
		assertNull(argbHexToPdfColor("#12345"))
	}

	@Test
	fun `a line holding only a project image is an image block, any other image its alt text`() {
		val names = mapOf(3 to "Cheshire Cat")
		val blocks = parseProseMarkdown(
			"![image](hammer://image/3)\n![Map *one*](https://e.com/m.png)",
			imageName = names::get,
		)

		assertEquals(ProseBlock.Image(3, "Cheshire Cat"), blocks[0])
		assertEquals("Map one", paragraph(blocks[1]).spans.plain())
		assertEquals(2, blocks.size)
	}

	@Test
	fun `a project image with layout settings is still an image block`() {
		val names = mapOf(3 to "Cheshire Cat")
		val blocks = parseProseMarkdown("![image](hammer://image/3?w=25&align=right)", imageName = names::get)

		assertEquals(listOf<ProseBlock>(ProseBlock.Image(3, "Cheshire Cat", ImageLayout(25, ImageAlign.RIGHT))), blocks)
	}

	@Test
	fun `an image block keeps the blank lines around it`() {
		val blocks = parseProseMarkdown(
			"Before.\n\n  ![image](hammer://image/3)  \n\nAfter.",
			imageName = mapOf(3 to "Cat")::get,
		)

		assertEquals(5, blocks.size, blocks.toString())
		assertIs<ProseBlock.Blank>(blocks[1])
		assertEquals(ProseBlock.Image(3, "Cat"), blocks[2])
		assertIs<ProseBlock.Blank>(blocks[3])
	}

	@Test
	fun `an image block's name is tidied the way the line's text is`() {
		val blocks = parseProseMarkdown("![image](hammer://image/3)", imageName = { "  Cheshire   Cat " })

		assertEquals(listOf(ProseBlock.Image(3, "Cheshire Cat")), blocks)
		assertEquals(listOf(ProseSpan("Cheshire Cat")), (blocks.single() as ProseBlock.Image).spans)
	}

	@Test
	fun `a project image inside other text stays its name`() {
		val names = mapOf(3 to "Cheshire Cat")
		val blocks = parseProseMarkdown(
			"See ![image](hammer://image/3) here.\n*![image](hammer://image/3)*\n> ![image](hammer://image/3)",
			imageName = names::get,
		)

		assertEquals("See Cheshire Cat here.", paragraph(blocks[0]).spans.plain())
		assertEquals(listOf(ProseSpan("Cheshire Cat", italic = true)), paragraph(blocks[1]).spans)
		assertEquals(listOf(listOf(ProseSpan("Cheshire Cat"))), assertIs<ProseBlock.Quote>(blocks[2]).paragraphs)
	}

	@Test
	fun `a project image without a name becomes nothing`() {
		val blocks = parseProseMarkdown("Before ![Old *name*](hammer://image/9) after\n![image](hammer://image/3)")

		assertEquals(
			listOf("Before after"),
			blocks.map { (it as ProseBlock.Paragraph).spans.joinToString("") { span -> span.text } },
		)
	}

	@Test
	fun `an aligned line keeps its alignment and the blocks around it`() {
		val wrapped = parseProseMarkdown("before\n<div align=\"center\">\n\n# Title\n\ncentred\n\n</div>\n\nafter")
		val plain = parseProseMarkdown("before\n# Title\n\ncentred\nafter")

		assertEquals(plain, wrapped.map {
			when (it) {
				is ProseBlock.Paragraph -> it.copy(align = null)
				is ProseBlock.Heading -> it.copy(align = null)
				else -> it
			}
		})
		assertEquals(ProseAlign.CENTER, assertIs<ProseBlock.Heading>(wrapped[1]).align)
		assertEquals(ProseAlign.CENTER, paragraph(wrapped.first { it is ProseBlock.Paragraph && it.spans.plain() == "centred" }).align)
		assertNull(paragraph(wrapped.first()).align)
		assertNull(paragraph(wrapped.last()).align)
	}

	@Test
	fun `left and right stay on their side in a right-to-left paragraph`() {
		assertEquals(TextAlign.End, ProseAlign.RIGHT.pdfAlign { TextDirection.Ltr })
		assertEquals(TextAlign.Start, ProseAlign.RIGHT.pdfAlign { TextDirection.Rtl })
		assertEquals(TextAlign.Start, ProseAlign.LEFT.pdfAlign { TextDirection.Ltr })
		assertEquals(TextAlign.End, ProseAlign.LEFT.pdfAlign { TextDirection.Rtl })
		assertEquals(TextAlign.Start, null.pdfAlign { TextDirection.Rtl })
	}
}
