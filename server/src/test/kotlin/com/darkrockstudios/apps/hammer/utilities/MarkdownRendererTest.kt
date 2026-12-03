package com.darkrockstudios.apps.hammer.utilities

import com.darkrockstudios.apps.hammer.base.markdown.ProseHtml
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MarkdownRendererTest {

	private val markdownRenderer = MarkdownRenderer()

	@Test
	fun `markdownToSafeHtml converts basic markdown correctly`() {
		val markdown = "**bold** and *italic*"
		val result = markdownRenderer.markdownToSafeHtml(markdown)

		assertTrue(result.contains("<strong>bold</strong>"))
		assertTrue(result.contains("<em>italic</em>"))
	}

	@Test
	fun `markdownToSafeHtml renders strikethrough`() {
		val result = markdownRenderer.markdownToSafeHtml("He was ~~dead~~ alive.")

		assertTrue(result.contains("<del>dead</del>"), result)
		assertFalse(result.contains("~~"), result)
	}

	@Test
	fun `markdownToSafeHtml renders strikethrough alongside other emphasis`() {
		val result = markdownRenderer.markdownToSafeHtml("**bold** *italic* ~~struck~~")

		assertTrue(result.contains("<strong>bold</strong>"), result)
		assertTrue(result.contains("<em>italic</em>"), result)
		assertTrue(result.contains("<del>struck</del>"), result)
	}

	@Test
	fun `markdownToSafeHtml keeps strikethrough nested inside emphasis`() {
		val result = markdownRenderer.markdownToSafeHtml("He said *hello ~~there~~* now.")

		assertTrue(result.contains("<del>there</del>"), result)
		assertFalse(result.contains("~~"), result)
	}

	@Test
	fun `markdownToSafeHtml does not let authored markup forge a del element`() {
		val result = markdownRenderer.markdownToSafeHtml(
			"<span class=\"user-del\" onclick=\"alert('xss')\">x</span>"
		)

		assertFalse(result.contains("onclick"), result)
		assertFalse(result.contains("alert"), result)
	}

	@Test
	fun `markdownToSafeHtml renders headings`() {
		val markdown = "# Heading 1\n## Heading 2"
		val result = markdownRenderer.markdownToSafeHtml(markdown)

		assertTrue(result.contains("<h1>"))
		assertTrue(result.contains("<h2>"))
	}

	@Test
	fun `markdownToSafeHtml renders lists`() {
		val markdown = "- item 1\n- item 2"
		val result = markdownRenderer.markdownToSafeHtml(markdown)

		assertTrue(result.contains("<ul>"))
		assertTrue(result.contains("<li>"))
	}

	@Test
	fun `markdownToSafeHtml renders links with safe href`() {
		val markdown = "[link text](https://example.com)"
		val result = markdownRenderer.markdownToSafeHtml(markdown)

		assertTrue(result.contains("<a"))
		assertTrue(result.contains("href=\"https://example.com\""))
		assertTrue(result.contains("link text"))
	}

	@Test
	fun `markdownToSafeHtml strips script tags`() {
		val markdown = "<script>alert('xss')</script>"
		val result = markdownRenderer.markdownToSafeHtml(markdown)

		assertFalse(result.contains("<script>"))
		assertFalse(result.contains("alert"))
	}

	@Test
	fun `markdownToSafeHtml strips event handlers from img tags`() {
		val markdown = "<img src=x onerror=\"alert('xss')\">"
		val result = markdownRenderer.markdownToSafeHtml(markdown)

		assertFalse(result.contains("onerror"))
		assertFalse(result.contains("alert"))
	}

	@Test
	fun `markdownToSafeHtml strips javascript URLs from links`() {
		val markdown = "[click me](javascript:alert('xss'))"
		val result = markdownRenderer.markdownToSafeHtml(markdown)

		assertFalse(result.contains("javascript:"))
		assertFalse(result.contains("alert"))
	}

	@Test
	fun `markdownToSafeHtml strips inline event handlers`() {
		val markdown = "<div onclick=\"alert('xss')\">content</div>"
		val result = markdownRenderer.markdownToSafeHtml(markdown)

		assertFalse(result.contains("onclick"))
		assertFalse(result.contains("alert"))
	}

	@Test
	fun `markdownToSafeHtml strips iframe tags`() {
		val markdown = "<iframe src=\"https://evil.com\"></iframe>"
		val result = markdownRenderer.markdownToSafeHtml(markdown)

		assertFalse(result.contains("<iframe"))
	}

	@Test
	fun `markdownToSafeHtml strips object tags`() {
		val markdown = "<object data=\"malicious.swf\"></object>"
		val result = markdownRenderer.markdownToSafeHtml(markdown)

		assertFalse(result.contains("<object"))
	}

	@Test
	fun `markdownToSafeHtml strips embed tags`() {
		val markdown = "<embed src=\"malicious.swf\">"
		val result = markdownRenderer.markdownToSafeHtml(markdown)

		assertFalse(result.contains("<embed"))
	}

	@Test
	fun `markdownToSafeHtml handles empty input`() {
		val result = markdownRenderer.markdownToSafeHtml("")
		assertEquals("", result)
	}

	@Test
	fun `markdownToSafeHtml handles blank input`() {
		val result = markdownRenderer.markdownToSafeHtml("   ")
		assertEquals("", result)
	}

	@Test
	fun `markdownToSafeHtml adds rel nofollow to links`() {
		val markdown = "[link](https://example.com)"
		val result = markdownRenderer.markdownToSafeHtml(markdown)

		assertTrue(result.contains("rel=\"nofollow\""))
	}

	@Test
	fun `markdownToSafeHtml renders blockquotes`() {
		val markdown = "> This is a quote"
		val result = markdownRenderer.markdownToSafeHtml(markdown)

		assertTrue(result.contains("<blockquote>"))
	}

	@Test
	fun `markdownToSafeHtml renders code blocks`() {
		val markdown = "```\ncode here\n```"
		val result = markdownRenderer.markdownToSafeHtml(markdown)

		assertTrue(result.contains("<code>") || result.contains("<pre>"))
	}

	@Test
	fun `markdownToSafeHtml strips SVG with onload handler`() {
		val markdown = "<svg onload=\"alert('xss')\"></svg>"
		val result = markdownRenderer.markdownToSafeHtml(markdown)

		assertFalse(result.contains("onload"))
		assertFalse(result.contains("alert"))
		assertFalse(result.contains("<svg"))
	}

	@Test
	fun `markdownToSafeHtml strips data URLs`() {
		val markdown = "<a href=\"data:text/html,<script>alert('xss')</script>\">click</a>"
		val result = markdownRenderer.markdownToSafeHtml(markdown)

		assertFalse(result.contains("data:"))
	}

	@Test
	fun `markdownToSafeHtml reflows single newlines unless asked to preserve them`() {
		val markdown = "First line.\nSecond line."
		val result = markdownRenderer.markdownToSafeHtml(markdown)

		assertEquals(1, countTag(result, "p"))
		assertEquals(0, countBreaks(result))
	}

	@Test
	fun `markdownToSafeHtml collapses extra blank lines unless asked to preserve them`() {
		val markdown = "First paragraph.\n\n\n\nSecond paragraph."
		val result = markdownRenderer.markdownToSafeHtml(markdown)

		assertEquals(0, countBreaks(result))
		assertTrue(result.contains("First paragraph."))
		assertTrue(result.contains("Second paragraph."))
	}

	@Test
	fun `markdownToSafeHtml gives every authored line its own paragraph`() {
		// An en dash: French dialogue opens with one, and unlike "- " it is not a list marker.
		val dash = "–"
		val markdown = "$dash Bonsoir madame.\n$dash Ne vous inquietez pas.\n$dash Tres bien."
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertEquals(3, countTag(result, "p"))
		assertTrue(result.contains("<p>$dash Bonsoir madame.</p>"), result)
		assertTrue(result.contains("<p>$dash Ne vous inquietez pas.</p>"), result)
		assertTrue(result.contains("<p>$dash Tres bien.</p>"), result)
	}

	@Test
	fun `markdownToSafeHtml keeps emphasis whole when it spans an authored line break`() {
		val markdown = "He said *hello\nthere* now."
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		// Splitting mid-emphasis would cross the tags; the line stays joined instead.
		assertEquals(1, countTag(result, "p"))
		assertTrue(result.contains("<em>hello"), result)
		assertFalse(result.contains("*"), result)
	}

	@Test
	fun `markdownToSafeHtml splits a line that is emphasized end to end`() {
		val markdown = "*First line.*\n*Second line.*"
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertEquals(2, countTag(result, "p"))
		assertEquals(2, countTag(result, "em"))
	}

	@Test
	fun `markdownToSafeHtml renders a hard line break as a single line break`() {
		val markdown = "First line.  \nSecond line."
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertEquals(2, countTag(result, "p"))
		assertEquals(0, countBreaks(result))
	}

	@Test
	fun `markdownToSafeHtml renders a single blank line as a break`() {
		val markdown = "First paragraph.\n\nSecond paragraph."
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertEquals(1, countBreaks(result))
		assertTrue(result.contains("First paragraph."))
		assertTrue(result.contains("Second paragraph."))
	}

	@Test
	fun `markdownToSafeHtml renders each blank line as a break`() {
		val markdown = "First paragraph.\n\n\n\nSecond paragraph."
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertEquals(3, countBreaks(result))
		assertTrue(result.contains("First paragraph."))
		assertTrue(result.contains("Second paragraph."))
	}

	@Test
	fun `markdownToSafeHtml caps a runaway run of blank lines`() {
		val markdown = "First paragraph." + "\n".repeat(40) + "Second paragraph."
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertEquals(ProseHtml.MAX_CONSECUTIVE_BREAKS, countBreaks(result))
	}

	@Test
	fun `markdownToSafeHtml ignores blank lines before the first paragraph`() {
		val markdown = "\n\n\n\nFirst paragraph."
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertEquals(0, countBreaks(result))
	}

	@Test
	fun `markdownToSafeHtml ignores trailing blank lines`() {
		val markdown = "First paragraph." + "\n".repeat(6)
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertEquals(0, countBreaks(result))
	}

	@Test
	fun `markdownToSafeHtml leaves blank lines around a heading to the heading's own spacing`() {
		val markdown = "## Chapter One\n\nFirst paragraph.\n\n\n## Chapter Two"
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertEquals(0, countBreaks(result))
		assertEquals(2, countTag(result, "h2"))
	}

	@Test
	fun `markdownToSafeHtml leaves lines and blank lines inside fenced code untouched`() {
		val markdown = "```\nfirst\n\n\n\nsecond\n```"
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertEquals(0, countBreaks(result))
		assertEquals(0, countTag(result, "p"))
		assertTrue(result.contains("first"))
		assertTrue(result.contains("second"))
	}

	@Test
	fun `markdownToSafeHtml leaves blank lines inside an indented code block untouched`() {
		val markdown = "Intro:\n\n    code line one\n\n\n    code line two\n\nOutro."
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertEquals(0, countBreaks(result))
		assertEquals(1, countTag(result, "pre"))
	}

	@Test
	fun `markdownToSafeHtml keeps a list intact`() {
		val markdown = "- item 1\n- item 2\n\n\nAfter the list."
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertEquals(1, countTag(result, "ul"))
		assertEquals(2, countTag(result, "li"))
		assertEquals(0, countBreaks(result))
		assertTrue(result.contains("After the list."))
	}

	@Test
	fun `markdownToSafeHtml keeps a wrapped list item as one item`() {
		val markdown = "- item one\n  continued\n- item two"
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertEquals(2, countTag(result, "li"))
		assertEquals(0, countTag(result, "p"))
	}

	@Test
	fun `markdownToSafeHtml gives a quoted line its own paragraph`() {
		val markdown = "> quote line one\n> quote line two"
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertEquals(1, countTag(result, "blockquote"))
		assertEquals(2, countTag(result, "p"))
		assertEquals(0, countBreaks(result))
	}

	@Test
	fun `markdownToSafeHtml renders a blank line inside a quote as a break`() {
		val markdown = "> quote line one\n>\n> quote line two"
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertEquals(1, countTag(result, "blockquote"))
		assertEquals(2, countTag(result, "p"))
		assertEquals(1, countBreaks(result))
	}

	@Test
	fun `markdownToSafeHtml keeps a table intact`() {
		val markdown = "| a | b |\n| --- | --- |\n| 1 | 2 |\n\nAfter."
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertEquals(0, countBreaks(result))
		assertEquals(1, countTag(result, "table"))
		assertEquals(2, countTag(result, "th"))
		assertEquals(2, countTag(result, "td"))
		assertTrue(result.contains("After."))
	}

	@Test
	fun `markdownToSafeHtml keeps a table's column alignment`() {
		val markdown = "| a | b | c |\n| :--- | :---: | ---: |\n| 1 | 2 | 3 |"
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertTrue(result.contains("""align="center""""), result)
		assertTrue(result.contains("""align="right""""), result)
	}

	@Test
	fun `markdownToSafeHtml keeps the number an ordered list starts at`() {
		val markdown = "5. Fifth\n6. Sixth"
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertTrue(result.contains("""<ol start="5">"""), result)
	}

	@Test
	fun `markdownToSafeHtml lays out Windows line endings like any other`() {
		val unix = "First line.\nSecond line.\n\nAfter a blank line."
		val windows = unix.replace("\n", "\r\n")

		assertEquals(
			markdownRenderer.markdownToSafeHtml(unix, preserveLineBreaks = true),
			markdownRenderer.markdownToSafeHtml(windows, preserveLineBreaks = true),
		)
	}

	@Test
	fun `markdownToSafeHtml keeps blocks apart across Windows line endings`() {
		val markdown = "- one\r\n- two\r\n\r\nAfter the list."
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertEquals(2, countTag(result, "li"))
		assertTrue(result.contains("<p>After the list.</p>"), result)
	}

	@Test
	fun `markdownToSafeHtml keeps a project image reference when images are on`() {
		val result = renderImages("![Map](hammer://image/5)")

		assertTrue(result.contains("""src="hammer://image/5""""), result)
		assertTrue(result.contains("""alt="Map""""), result)
		assertEquals(1, countTag(result, "img"), result)
	}

	@Test
	fun `markdownToSafeHtml keeps an image on its own prose line`() {
		val result = markdownRenderer.markdownToSafeHtml(
			"Before.\n\n![Map](hammer://image/12)\n\nAfter.",
			preserveLineBreaks = true,
			images = true,
		)

		assertTrue(result.contains("""src="hammer://image/12""""), result)
		assertTrue(result.contains("Before."), result)
		assertTrue(result.contains("After."), result)
	}

	@Test
	fun `markdownToSafeHtml drops any image source but a project image`() {
		for (source in listOf(
			"https://evil.example/t.png",
			"http://evil.example/t.png",
			"//evil.example/t.png",
			"data:image/png;base64,iVBORw0KGgo=",
			"hammer://image/abc",
			"hammer://image/5/extra",
			"hammer://image/1234567890",
			"hammer://other/5",
			"images/map.png",
			"/assets/images/og-story.png",
		)) {
			val result = renderImages("![x]($source)")

			assertFalse(result.contains("<img"), "$source rendered as $result")
			assertFalse(result.contains("evil.example"), "$source rendered as $result")
		}
	}

	@Test
	fun `markdownToSafeHtml escapes markup in image alt text`() {
		val result = renderImages("![<b>Map</b>](hammer://image/5)")

		assertTrue(result.contains("""src="hammer://image/5""""), result)
		assertFalse(result.contains("<b>"), result)
	}

	@Test
	fun `markdownToSafeHtml strips raw image markup even with images on`() {
		val result = renderImages("""<img src=x onerror="alert('xss')">""")

		assertFalse(result.contains("<img"), result)
		assertFalse(result.contains("onerror"), result)
		assertFalse(result.contains("alert"), result)
	}

	@Test
	fun `markdownToSafeHtml strips event handlers from an allowed image`() {
		val result = renderImages("""<img src="hammer://image/5" alt="Map" onerror="alert('xss')">""")

		assertFalse(result.contains("onerror"), result)
		assertFalse(result.contains("alert"), result)
	}

	@Test
	fun `markdownToSafeHtml never links to a project image reference`() {
		for (markdown in listOf(
			"[link](hammer://image/5)",
			"[link](HAMMER://image/5)",
			"""<a href="hammer://image/5">link</a>""",
		)) {
			val result = renderImages(markdown)

			assertFalse(result.contains("href"), "$markdown rendered as $result")
			assertTrue(result.contains("link"), result)
		}
	}

	@Test
	fun `markdownToSafeHtml still links over http with images on`() {
		val result = renderImages("[site](https://example.com)")

		assertTrue(result.contains("""href="https://example.com""""), result)
	}

	@Test
	fun `markdownToSafeHtml drops images by default`() {
		val plain = markdownRenderer.markdownToSafeHtml("![Map](hammer://image/5)")
		val prose = markdownRenderer.markdownToSafeHtml("![Map](hammer://image/5)", preserveLineBreaks = true)

		assertFalse(plain.contains("<img"), plain)
		assertFalse(prose.contains("<img"), prose)
		assertFalse(plain.contains("hammer://"), plain)
	}

	@Test
	fun `markdownToSafeHtml sizes and floats an image from its settings`() {
		val result = renderImages("![Map](hammer://image/12?w=50&float=left)")

		assertTrue(result.contains("""src="hammer://image/12""""), result)
		assertTrue(result.contains("width:50%"), result)
		assertTrue(result.contains("float:left"), result)
	}

	@Test
	fun `markdownToSafeHtml floats an image right without sizing it`() {
		val result = renderImages("![Map](hammer://image/12?float=RIGHT)")

		assertTrue(result.contains("""src="hammer://image/12""""), result)
		assertTrue(result.contains("float:right"), result)
		assertFalse(result.contains("width"), result)
	}

	@Test
	fun `markdownToSafeHtml sizes a centered image without floating it`() {
		val result = renderImages("![Map](hammer://image/12?w=40)")

		assertTrue(result.contains("""src="hammer://image/12""""), result)
		assertTrue(result.contains("width:40%"), result)
		assertFalse(result.contains("float"), result)
	}

	@Test
	fun `markdownToSafeHtml leaves an image without settings unstyled`() {
		val result = renderImages("![Map](hammer://image/12)")

		assertTrue(result.contains("""src="hammer://image/12""""), result)
		assertFalse(result.contains("style"), result)
	}

	@Test
	fun `markdownToSafeHtml ignores image settings it does not understand`() {
		val result = renderImages("![Map](hammer://image/12?w=500&float=up&zoom=2)")

		assertTrue(result.contains("""src="hammer://image/12""""), result)
		assertFalse(result.contains("style"), result)
	}

	@Test
	fun `markdownToSafeHtml never keeps a style an author wrote on an image`() {
		for (markdown in listOf(
			"""<img src="hammer://image/5" alt="Map" style="position:fixed;top:0">""",
			"""<img src="hammer://image/5?w=50" alt="Map" style="background:url(https://evil.example/t.png)">""",
		)) {
			val result = renderImages(markdown)

			assertFalse(result.contains("position"), result)
			assertFalse(result.contains("evil.example"), result)
		}
	}

	@Test
	fun `markdownToSafeHtml drops an image whose settings hold anything but letters, digits, = and &`() {
		val result = renderImages("""<img src="hammer://image/5?w=50;background:red" alt="Map">""")

		assertFalse(result.contains("<img"), result)
		assertFalse(result.contains("background"), result)
	}

	@Test
	fun `markdownToSafeHtml keeps a floated image inside the paragraph it splits`() {
		val result = renderImages("First half\n![a](hammer://image/7?w=30&float=left)\nsecond half.")

		val paragraph = paragraphWithImage(result)
		assertTrue(paragraph.startsWith("<p>First half <img"), result)
		assertTrue(paragraph.endsWith("second half.</p>"), result)
	}

	@Test
	fun `markdownToSafeHtml starts the following paragraph with a floated image after a blank line`() {
		val result = renderImages("End of one.\n\n![a](hammer://image/5?float=right)\nStart of the next.")

		val paragraph = paragraphWithImage(result)
		assertTrue(paragraph.startsWith("<p><img"), result)
		assertTrue(paragraph.endsWith("Start of the next.</p>"), result)
		assertFalse(paragraph.contains("End of one."), result)
	}

	@Test
	fun `markdownToSafeHtml keeps a centered image a paragraph of its own`() {
		val result = renderImages("Above\n![a](hammer://image/5?w=40)\nBelow")

		val paragraph = paragraphWithImage(result)
		assertFalse(paragraph.contains("Above"), result)
		assertFalse(paragraph.contains("Below"), result)
	}

	@Test
	fun `markdownToSafeHtml leaves a floated image between blank lines on its own`() {
		val result = renderImages("Above\n\n![a](hammer://image/5?float=left)\n\nBelow")

		val paragraph = paragraphWithImage(result)
		assertFalse(paragraph.contains("Above"), result)
		assertFalse(paragraph.contains("Below"), result)
	}

	@Test
	fun `markdownToSafeHtml does not join a floated image to a heading or list item`() {
		val result = renderImages("# Title\n![a](hammer://image/5?float=left)\n- an item")

		val paragraph = paragraphWithImage(result)
		assertFalse(paragraph.contains("Title"), result)
		assertFalse(paragraph.contains("an item"), result)
		assertTrue(result.contains("<h1>Title</h1>"), result)
		assertTrue(result.contains("<li>an item</li>"), result)
	}

	@Test
	fun `markdownToSafeHtml keeps an alignment wrapper just below a floated image working`() {
		val result = renderImages("Before\n![a](hammer://image/5?float=left)\n<div align=\"center\">\nCentred text\n</div>")

		assertFalse(result.contains("div"), result)
		assertTrue(result.contains("float:left"), result)
		assertTrue(result.contains("align-center"), result)
	}

	@Test
	fun `markdownToSafeHtml leaves floated images alone outside story prose`() {
		val result = markdownRenderer.markdownToSafeHtml("First\n![a](hammer://image/7?float=left)\nsecond")

		assertFalse(result.contains("<img"), result)
		assertTrue(result.contains("First"), result)
	}

	private fun paragraphWithImage(html: String): String =
		Regex("<p[^>]*>(?:(?!</p>).)*<img(?:(?!</p>).)*</p>", RegexOption.DOT_MATCHES_ALL).find(html)?.value
			?: error("No paragraph holds the image: $html")

	private fun renderImages(markdown: String) =
		markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true, images = true)

	private fun countBreaks(html: String) = Regex("<br\\s*/?>").findAll(html).count()

	private fun countTag(html: String, tag: String) = Regex("<$tag[\\s>]").findAll(html).count()

	@Test
	fun `markdownToSafeHtml gives aligned story prose its alignment class`() {
		val markdown = "before\n<div align=\"center\">\n\n# Title\n\ncentred\n\n</div>\n\nafter"
		val result = markdownRenderer.markdownToSafeHtml(markdown, preserveLineBreaks = true)

		assertTrue(result.contains("<h1 class=\"align-center\">Title</h1>"), result)
		assertTrue(result.contains("<p class=\"align-center\">centred</p>"), result)
		assertTrue(result.contains("<p>before</p>"), result)
		assertTrue(result.contains("<p>after</p>"), result)
		assertFalse(result.contains("div"), result)
	}

	@Test
	fun `markdownToSafeHtml keeps no other class an author writes`() {
		val result = markdownRenderer.markdownToSafeHtml("<p class=\"evil\">x</p>", preserveLineBreaks = true)

		assertFalse(result.contains("evil"), result)
	}

	private fun renderEscaped(markdown: String) = markdownRenderer.markdownToSafeHtml(markdown, escapeHtml = true)

	@Test
	fun `escapeHtml shows inline HTML as text`() {
		val result = renderEscaped("Hi <b>there</b>")

		assertContains(result, "&lt;b&gt;there&lt;/b&gt;")
		assertFalse(result.contains("<b>"))
	}

	@Test
	fun `escapeHtml shows an HTML block as text`() {
		val result = renderEscaped("<div>\nblock\n</div>")

		assertContains(result, "&lt;div&gt;")
		assertFalse(result.contains("<div"))
	}

	@Test
	fun `escapeHtml keeps markdown formatting`() {
		val result = renderEscaped("**bold** [x](https://example.com)")

		assertContains(result, "<strong>bold</strong>")
		assertContains(result, "href=\"https://example.com\"")
	}

	@Test
	fun `escapeHtml cannot smuggle a script`() {
		val result = renderEscaped("<script>alert(1)</script>")

		assertFalse(result.contains("<script"))
		assertContains(result, "&lt;script&gt;")
	}

	@Test
	fun `escapeHtml leaves entities alone`() {
		val result = renderEscaped("Fish &amp; chips")

		assertContains(result, "Fish &amp; chips")
		assertFalse(result.contains("&amp;amp;"))
	}

	@Test
	fun `default rendering still passes allowlisted HTML`() {
		val result = markdownRenderer.markdownToSafeHtml("<b>x</b>")

		assertContains(result, "<b>x</b>")
	}
}
