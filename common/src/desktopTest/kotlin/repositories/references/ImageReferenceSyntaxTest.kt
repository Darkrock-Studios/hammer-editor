package repositories.references

import com.darkrockstudios.apps.hammer.common.data.references.ImageAlign
import com.darkrockstudios.apps.hammer.common.data.references.ImageLayout
import com.darkrockstudios.apps.hammer.common.data.references.ImageReferenceSyntax
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class ImageReferenceSyntaxTest {

	// region findIds

	@Test
	fun `findIds finds every referenced id`() {
		val text = "![a](hammer://image/1)\n\nSee ![b](<hammer://image/12> \"t\") and [c]: hammer://image/7"
		assertEquals(setOf(1, 12, 7), ImageReferenceSyntax.findIds(text))
	}

	@Test
	fun `findIds reads the whole number and nothing that continues into a word`() {
		assertEquals(setOf(12), ImageReferenceSyntax.findIds("![a](hammer://image/12)"))
		assertEquals(emptySet(), ImageReferenceSyntax.findIds("hammer://image/12x"))
		assertEquals(emptySet(), ImageReferenceSyntax.findIds("xhammer://image/3"))
		assertEquals(emptySet(), ImageReferenceSyntax.findIds("hammer://image/99999999999"))
	}

	// endregion

	// region remap

	@Test
	fun `remap rewrites references to a mapped id`() {
		assertEquals(
			"![Map](hammer://image/9)",
			ImageReferenceSyntax.remap("![Map](hammer://image/5)", mapOf(5 to 9)),
		)
	}

	@Test
	fun `remap does not touch a longer id that starts with the mapped one`() {
		val text = "![a](hammer://image/1)\n![b](hammer://image/12)"
		assertEquals(
			"![a](hammer://image/5)\n![b](hammer://image/12)",
			ImageReferenceSyntax.remap(text, mapOf(1 to 5)),
		)
	}

	@Test
	fun `remap applies the whole map in one pass`() {
		val text = "![a](hammer://image/1) ![b](hammer://image/2)"
		assertEquals(
			"![a](hammer://image/2) ![b](hammer://image/3)",
			ImageReferenceSyntax.remap(text, mapOf(1 to 2, 2 to 3)),
		)
	}

	@Test
	fun `remap rewrites the same image every time it appears`() {
		val text = "![a](hammer://image/4)\r\n\r\n![b](<hammer://image/4>)\r\n"
		assertEquals(
			"![a](hammer://image/8)\r\n\r\n![b](<hammer://image/8>)\r\n",
			ImageReferenceSyntax.remap(text, mapOf(4 to 8)),
		)
	}

	@Test
	fun `remap returns the same instance when nothing changes`() {
		val text = "![a](hammer://image/4) and no others"
		assertSame(text, ImageReferenceSyntax.remap(text, mapOf(5 to 6)))
		assertSame(text, ImageReferenceSyntax.remap(text, emptyMap()))
		assertSame(text, ImageReferenceSyntax.remap(text, mapOf(4 to 4)))
	}

	// endregion

	// region remove

	@Test
	fun `remove drops an image line and the doubled blank line it leaves`() {
		assertRemoves("Para one.\n\n![Map](hammer://image/5)\n\nPara two.", "Para one.\n\nPara two.")
	}

	@Test
	fun `remove handles images at the start and the end of the text`() {
		assertRemoves("![x](hammer://image/5)\n\nText", "Text")
		assertRemoves("Text\n\n![x](hammer://image/5)", "Text\n")
		assertRemoves("Text\n\n![x](hammer://image/5)\n", "Text\n")
		assertRemoves("![x](hammer://image/5)", "")
	}

	@Test
	fun `remove keeps blank lines that were already doubled`() {
		assertRemoves("A\n\n![x](hammer://image/5)\n\n\nB", "A\n\n\nB")
	}

	@Test
	fun `remove drops an image inside a paragraph without merging blank lines`() {
		assertRemoves("Line a\n![x](hammer://image/5)\nLine b", "Line a\nLine b")
	}

	@Test
	fun `remove understands the alt text Markdown writers produce`() {
		assertRemoves("A\n\n![A \\[b\\] \\* \\_](hammer://image/5)\n\nB", "A\n\nB")
		assertRemoves("A\n\n![outer [inner] text](hammer://image/5)\n\nB", "A\n\nB")
		assertRemoves("A\n\n![](hammer://image/5)\n\nB", "A\n\nB")
	}

	@Test
	fun `remove understands angle-bracket destinations and titles`() {
		assertRemoves("A\n\n![x](<hammer://image/5>)\n\nB", "A\n\nB")
		assertRemoves("A\n\n![x](hammer://image/5 \"The map\")\n\nB", "A\n\nB")
		assertRemoves("A\n\n![x](hammer://image/5 'The map')\n\nB", "A\n\nB")
		assertRemoves("A\n\n![x](hammer://image/5 (The map))\n\nB", "A\n\nB")
		assertRemoves("A\n\n![x](<hammer://image/5> \"The map\")\n\nB", "A\n\nB")
	}

	@Test
	fun `remove drops an indented image line`() {
		assertRemoves("Text\n\n   ![x](hammer://image/5)  \n\nMore", "Text\n\nMore")
	}

	@Test
	fun `remove drops an image line inside a blockquote`() {
		assertRemoves("> Quote\n>\n> ![x](hammer://image/5)\n>\n> More", "> Quote\n>\n> More")
	}

	@Test
	fun `remove drops a reference definition and the images that use it`() {
		assertRemoves(
			"Look:\n\n![Map][The  Map]\n\nAlso ![the map] inline.\n\n[the map]: hammer://image/5 \"Title\"",
			"Look:\n\nAlso  inline.\n",
		)
	}

	@Test
	fun `remove leaves a longer id that starts with the removed one`() {
		assertRemoves("![a](hammer://image/1)\n\n![b](hammer://image/12)", "![b](hammer://image/12)", imageId = 1)
	}

	@Test
	fun `remove drops every use of the image`() {
		assertRemoves(
			"A\n\n![x](hammer://image/5)\n\nB\n\n![y](hammer://image/5)\n\nC",
			"A\n\nB\n\nC",
		)
		assertRemoves("A\n\n![x](hammer://image/5) ![y](hammer://image/5)\n\nB", "A\n\nB")
	}

	@Test
	fun `remove cuts an inline image out of its line`() {
		assertRemoves("See ![x](hammer://image/5) here.", "See  here.")
	}

	@Test
	fun `remove preserves CRLF line endings`() {
		assertRemoves("A\r\n\r\n![x](hammer://image/5)\r\n\r\nB\r\n", "A\r\n\r\nB\r\n")
	}

	@Test
	fun `remove leaves fenced code alone`() {
		val fenced = "```\n![x](hammer://image/5)\n```\n"
		assertSame(fenced, ImageReferenceSyntax.remove(fenced, 5))

		val tilde = "~~~~md\n![x](hammer://image/5)\n~~~\n~~~~\n"
		assertSame(tilde, ImageReferenceSyntax.remove(tilde, 5))

		assertRemoves(
			"```\n![x](hammer://image/5)\n```\n\n![x](hammer://image/5)\n",
			"```\n![x](hammer://image/5)\n```\n",
		)
	}

	@Test
	fun `remove returns the same instance when nothing changes`() {
		val text = "![a](hammer://image/4)\n\nText"
		assertSame(text, ImageReferenceSyntax.remove(text, 5))
		val link = "A plain [link](hammer://image/5) is not an image."
		assertSame(link, ImageReferenceSyntax.remove(link, 5))
	}

	// endregion

	// region replaceImages

	private val italicAlt = { _: Int, alt: String -> "*$alt*" }

	@Test
	fun `replaceImageUses gives an inline image's offset in the text and none for a reference`() {
		val text = "Ab\r\n  ![a](hammer://image/1)\nSee ![b][x] and ![c](hammer://image/3)\n\n[x]: hammer://image/2"
		val offsets = mutableMapOf<Int, Int?>()
		ImageReferenceSyntax.replaceImageUses(text) { use ->
			offsets[use.imageId] = use.offset
			"."
		}

		assertEquals(mapOf(1 to text.indexOf("![a]"), 2 to null, 3 to text.indexOf("![c]")), offsets)
	}

	@Test
	fun `replaceImages replaces an image on its own line`() {
		assertEquals(
			"Before\n\n*Cheshire Cat*\n\nAfter",
			ImageReferenceSyntax.replaceImages(
				"Before\n\n![Cheshire Cat](hammer://image/3)\n\nAfter",
				italicAlt,
			),
		)
	}

	@Test
	fun `replaceImages replaces an image inside prose and keeps line prefixes`() {
		assertEquals(
			"A *cat* grins, and > *b*",
			ImageReferenceSyntax.replaceImages(
				"A ![cat](<hammer://image/3> \"title\") grins, and > ![b](hammer://image/12)",
				italicAlt,
			),
		)
		assertEquals("> *a*\n", ImageReferenceSyntax.replaceImages("> ![a](hammer://image/1)\n", italicAlt))
	}

	@Test
	fun `replaceImages passes the raw alt text, empty included`() {
		assertEquals(
			"[]|[a \\] [b]]",
			ImageReferenceSyntax.replaceImages(
				"![](hammer://image/1)|![a \\] [b]](hammer://image/2)",
			) { _, alt -> "[$alt]" },
		)
	}

	@Test
	fun `replaceImages passes the image id of inline images and reference uses`() {
		assertEquals(
			"3:a 12:b 4:c\n",
			ImageReferenceSyntax.replaceImages(
				"![a](hammer://image/3) ![b](<hammer://image/12>) ![c][M]\n\n[m]: <hammer://image/4> \"t\"\n",
			) { id, alt -> "$id:$alt" },
		)
	}

	@Test
	fun `replaceImages takes a reference use's id from the first definition of its label`() {
		assertEquals(
			"7:x\n",
			ImageReferenceSyntax.replaceImages(
				"![x][m]\n\n[m]: hammer://image/7\n[m]: hammer://image/8\n",
			) { id, alt -> "$id:$alt" },
		)
	}

	@Test
	fun `replaceImages replaces reference uses and drops their definitions`() {
		assertEquals(
			"See *Map* here.\n",
			ImageReferenceSyntax.replaceImages(
				"See ![Map][m] here.\n\n[m]: hammer://image/4\n",
				italicAlt,
			),
		)
	}

	@Test
	fun `replaceImages removes an image the replacement gives nothing for, as remove does`() {
		val dropTwo = { id: Int, alt: String -> if (id == 2) null else "*$alt*" }
		assertEquals(
			"Before\n\nA *a* and  end.\n\nAfter\n",
			ImageReferenceSyntax.replaceImages(
				"Before\n\n![b](hammer://image/2)\n\nA ![a](hammer://image/1) and ![b][m] end.\n\n" +
					"> ![b](hammer://image/2)\n\nAfter\n\n[m]: hammer://image/2\n",
				dropTwo,
			),
		)
	}

	@Test
	fun `replaceImages leaves other images, links and fenced code alone`() {
		val text = "![web](https://example.com/a.png) [link](hammer://image/5)\n```\n![x](hammer://image/5)\n```\n"
		assertSame(text, ImageReferenceSyntax.replaceImages(text, italicAlt))
		val plain = "No images here."
		assertSame(plain, ImageReferenceSyntax.replaceImages(plain, italicAlt))
	}

	@Test
	fun `an id too large for an Int names no image and is left as written`() {
		val text = "![a](hammer://image/3) ![b](hammer://image/99999999999) ![c][m]\n\n" +
			"[m]: hammer://image/99999999999\n"

		assertEquals(
			"3:a ![b](hammer://image/99999999999) ![c][m]\n\n[m]: hammer://image/99999999999\n",
			ImageReferenceSyntax.replaceImages(text) { id, alt -> "$id:$alt" },
		)
		assertEquals(setOf(3), ImageReferenceSyntax.findIds(text))
		assertEquals(
			"![a](hammer://image/4) ![b](hammer://image/99999999999) ![c][m]\n\n[m]: hammer://image/99999999999\n",
			ImageReferenceSyntax.remap(text, mapOf(3 to 4)),
		)
		assertEquals(
			" ![b](hammer://image/99999999999) ![c][m]\n\n[m]: hammer://image/99999999999\n",
			ImageReferenceSyntax.remove(text, 3),
		)
	}

	// endregion

	@Test
	fun `parseId names no image for settings the rewriter cannot match`() {
		assertEquals(null, ImageReferenceSyntax.parseId("hammer://image/5?w=50%20"))
		assertEquals(null, ImageReferenceSyntax.parseId("hammer://image/5?w=5.0"))
		assertEquals(5, ImageReferenceSyntax.parseId("hammer://image/5?w=50&align=left"))
		assertEquals(5, ImageReferenceSyntax.parseId("hammer://image/5?"))
	}

	@Test
	fun `remove drops every image parseId resolves`() {
		val text = "Before\n![a](hammer://image/5?w=50&align=left)\n![b](hammer://image/5?w=50%20)\nAfter"

		val removed = ImageReferenceSyntax.remove(text, 5)

		val resolved = Regex("""\((hammer://image/[^)]*)\)""").findAll(removed).mapNotNull { ImageReferenceSyntax.parseId(it.groupValues[1]) }
		assertEquals(emptyList(), resolved.toList(), removed)
	}

	@Test
	fun `parseId reads the id of a hammer image source`() {
		assertEquals(3, ImageReferenceSyntax.parseId("hammer://image/3"))
		assertEquals(42, ImageReferenceSyntax.parseId(ImageReferenceSyntax.reference(42)))
		assertEquals(null, ImageReferenceSyntax.parseId("https://example.com/3.png"))
		assertEquals(null, ImageReferenceSyntax.parseId("hammer://image/"))
		assertEquals(null, ImageReferenceSyntax.parseId("hammer://image/3x"))
		assertEquals(null, ImageReferenceSyntax.parseId("hammer://image/-3"))
		assertEquals(null, ImageReferenceSyntax.parseId("hammer://image/99999999999"))
	}

	// region layout

	@Test
	fun `parseId reads the id of a source that carries layout settings`() {
		assertEquals(12, ImageReferenceSyntax.parseId("hammer://image/12?w=50&align=left"))
		assertEquals(12, ImageReferenceSyntax.parseId("hammer://image/12?"))
		assertEquals(null, ImageReferenceSyntax.parseId("hammer://image/12x?w=50"))
		assertEquals(null, ImageReferenceSyntax.parseId("hammer://image/?w=50"))
	}

	@Test
	fun `reference writes layout settings, and a default layout as a plain reference`() {
		assertEquals(
			"hammer://image/12?w=50&align=left",
			ImageReferenceSyntax.reference(12, ImageLayout(widthPercent = 50, align = ImageAlign.LEFT)),
		)
		assertEquals("hammer://image/12?w=25", ImageReferenceSyntax.reference(12, ImageLayout(widthPercent = 25)))
		assertEquals("hammer://image/12?align=right", ImageReferenceSyntax.reference(12, ImageLayout(align = ImageAlign.RIGHT)))
		assertEquals("hammer://image/12", ImageReferenceSyntax.reference(12, ImageLayout.DEFAULT))
	}

	@Test
	fun `parseLayout reads back what reference writes`() {
		val layout = ImageLayout(widthPercent = 75, align = ImageAlign.RIGHT)
		assertEquals(layout, ImageReferenceSyntax.parseLayout(ImageReferenceSyntax.reference(4, layout)))
		assertEquals(ImageLayout.DEFAULT, ImageReferenceSyntax.parseLayout("hammer://image/4"))
		// Order isn't significant when reading.
		assertEquals(layout, ImageReferenceSyntax.parseLayout("hammer://image/4?align=right&w=75"))
	}

	@Test
	fun `parseLayout ignores settings it does not understand`() {
		assertEquals(ImageLayout.DEFAULT, ImageReferenceSyntax.parseLayout("hammer://image/4?w=0&align=up"))
		assertEquals(ImageLayout.DEFAULT, ImageReferenceSyntax.parseLayout("hammer://image/4?w=101"))
		assertEquals(ImageLayout.DEFAULT, ImageReferenceSyntax.parseLayout("hammer://image/4?w=abc"))
		assertEquals(ImageLayout(widthPercent = 50), ImageReferenceSyntax.parseLayout("hammer://image/4?w=50&zoom=2"))
		assertEquals(ImageLayout.DEFAULT, ImageReferenceSyntax.parseLayout("https://example.com/4.png?w=50"))
	}

	@Test
	fun `findIds and remap see an image with layout settings, and remap keeps them`() {
		val text = "![a](hammer://image/5?w=50&align=left)"
		assertEquals(setOf(5), ImageReferenceSyntax.findIds(text))
		assertEquals("![a](hammer://image/9?w=50&align=left)", ImageReferenceSyntax.remap(text, mapOf(5 to 9)))
	}

	@Test
	fun `remove drops an image with layout settings, in every spelling`() {
		assertRemoves("Before\n![a](hammer://image/5?w=50&align=left)\nAfter", "Before\nAfter")
		assertRemoves("Before\n![a](<hammer://image/5?w=50>)\nAfter", "Before\nAfter")
		assertRemoves("Before\n![a](hammer://image/5?align=right \"A title\")\nAfter", "Before\nAfter")
		// As for a plain reference, the definition's line goes and the text before it keeps its newline.
		assertRemoves("Before\n![a][map]\nAfter\n\n[map]: hammer://image/5?w=25", "Before\nAfter\n")
		assertRemoves("Before\n![a][map]\nAfter\n\n[map]: hammer://image/5", "Before\nAfter\n")
	}

	@Test
	fun `remove leaves a different image with layout settings alone`() {
		val text = "Before\n![a](hammer://image/55?w=50)\nAfter"
		assertEquals(text, ImageReferenceSyntax.remove(text, 5))
	}

	@Test
	fun `replaceImages sees an image with layout settings`() {
		assertEquals(
			"Before\n[5:a]\nAfter",
			ImageReferenceSyntax.replaceImages("Before\n![a](hammer://image/5?w=50)\nAfter") { id, alt -> "[$id:$alt]" },
		)
	}

	// endregion

	private fun assertRemoves(text: String, expected: String, imageId: Int = 5) {
		assertEquals(expected, ImageReferenceSyntax.remove(text, imageId))
	}
}
