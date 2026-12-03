package com.darkrockstudios.apps.hammer.utilities

import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class MarkdownPlainTextTest {

	private fun plain(markdown: String) = MarkdownPlainText.toPlainText(markdown)

	@Test
	fun `inline emphasis markers are removed`() {
		assertEquals("bold and it and gone", plain("**bold** and *it* and ~~gone~~"))
	}

	@Test
	fun `a link keeps its text and drops the url`() {
		assertEquals("See my site.", plain("See [my site](https://example.com)."))
	}

	@Test
	fun `an image keeps its alt text`() {
		assertEquals("a cat", plain("![a cat](https://example.com/c.png)"))
	}

	@Test
	fun `blocks are separated by a newline`() {
		assertEquals("Title\nBody text", plain("# Title\n\nBody text"))
	}

	@Test
	fun `list markers are removed`() {
		assertEquals("one\ntwo", plain("- one\n- two"))
		assertEquals("one\ntwo", plain("1. one\n2. two"))
	}

	@Test
	fun `a quote marker is removed`() {
		assertEquals("quoted", plain("> quoted"))
	}

	@Test
	fun `code span and fenced code contents are kept`() {
		assertEquals("Use code here", plain("Use `code` here"))
		assertEquals("val x = 1", plain("```kotlin\nval x = 1\n```"))
	}

	@Test
	fun `table cells are joined by spaces`() {
		val result = plain("| a | b |\n|---|---|\n| 1 | 2 |")
		for (cell in listOf("a", "b", "1", "2")) assertContains(result, cell)
		assertFalse(result.contains("|"))
		assertFalse(result.contains("---"))
	}

	@Test
	fun `raw html is kept verbatim`() {
		assertEquals("I like <b>x</b>", plain("I like <b>x</b>"))
	}

	@Test
	fun `entities are decoded`() {
		assertEquals("Fish & chips", plain("Fish &amp; chips"))
		assertEquals("it's a b", plain("it&#39;s a&#x20;b"))
	}

	@Test
	fun `an escaped ampersand keeps the entity text`() {
		assertEquals("&amp;", plain("\\&amp;"))
	}

	@Test
	fun `entities stay literal in code`() {
		assertEquals("&amp;", plain("`&amp;`"))
	}

	@Test
	fun `autolinks lose their angle brackets`() {
		assertEquals("Visit https://x.test today", plain("Visit <https://x.test> today"))
		assertEquals("Mail me@x.test now", plain("Mail <me@x.test> now"))
	}

	@Test
	fun `a bare url is kept as written`() {
		assertEquals("Go https://x.test now", plain("Go https://x.test now"))
	}

	@Test
	fun `parentheses and brackets in prose survive`() {
		assertEquals("a (b) [c]", plain("a (b) [c]"))
	}

	@Test
	fun `exclamation marks in prose survive`() {
		assertEquals("Hello! Wow!", plain("Hello! Wow!"))
		assertEquals("Look! a cat", plain("Look! ![a cat](https://example.com/c.png)"))
	}

	@Test
	fun `a resolved reference link keeps its text and drops the definition`() {
		assertEquals("See the Sea here.", plain("See the [Sea][site] [here].\n\n[site]: https://x.test\n[here]: https://y.test"))
	}

	@Test
	fun `an unresolved reference link keeps its brackets`() {
		assertEquals("See [Sea][site] and [c].", plain("See [Sea][site] and [c]."))
		assertEquals("[bold][missing]", plain("[**bold**][missing]"))
	}

	@Test
	fun `unpadded table cells are separated`() {
		assertEquals("a b\n1 2", plain("|a|b|\n|---|---|\n|1|2|"))
	}

	@Test
	fun `empty input gives empty output`() {
		assertEquals("", plain(""))
	}

	@Test
	fun `backslash escapes show the escaped character`() {
		assertEquals("2*3*4", plain("2\\*3\\*4"))
		assertEquals("snake_case", plain("snake\\_case"))
		assertEquals("#hashtag", plain("\\#hashtag"))
		assertEquals("[x]", plain("\\[x\\]"))
	}

	@Test
	fun `backslashes stay literal in code`() {
		assertEquals("a\\*b", plain("`a\\*b`"))
		assertEquals("a\\*b", plain("```\na\\*b\n```"))
	}

	@Test
	fun `a backslash before a letter is kept`() {
		assertEquals("C:\\dir", plain("C:\\dir"))
	}

	@Test
	fun `hard line breaks leave no marker`() {
		assertEquals("a\nb", plain("a\\\nb"))
		assertEquals("a\nb", plain("a  \nb"))
	}
}
