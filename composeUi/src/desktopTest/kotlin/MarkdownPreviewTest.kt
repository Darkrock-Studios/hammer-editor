import com.darkrockstudios.apps.hammer.common.compose.markdowneditor.markdownPreview
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MarkdownPreviewTest {

	private val names = mapOf(3 to "Cheshire Cat")

	private fun preview(markdown: String, maxLength: Int? = null) =
		markdownPreview(markdown, maxLength, "Image", imageName = names::get)

	@Test
	fun `a block image becomes its name in italics`() {
		assertEquals(
			"Before\n\n*Cheshire Cat*\n\nAfter",
			preview("Before\n\n![image](hammer://image/3)\n\nAfter\n"),
		)
	}

	@Test
	fun `an image inside prose becomes its name in italics`() {
		assertEquals("The *Cheshire Cat* grins.", preview("The ![image](hammer://image/3) grins."))
		assertEquals("See *Cheshire Cat*.", preview("See ![x][c].\n\n[c]: hammer://image/3\n"))
	}

	@Test
	fun `an image never shows its alt text`() {
		assertEquals("*Cheshire Cat*", preview("![Old name](hammer://image/3)"))
		assertEquals("*Cheshire Cat*", preview("![](hammer://image/3)"))
	}

	@Test
	fun `an image whose id names no image uses the placeholder`() {
		assertEquals("*Image* *Image*", preview("![Old name](hammer://image/9) ![image](hammer://image/9)"))
		assertEquals("*Image*", markdownPreview("![a](hammer://image/3)", null, "Image") { "  " })
	}

	@Test
	fun `the first images kept stay images and the rest are named`() {
		val markdown = (1..5).joinToString("\n") { "![x](hammer://image/$it)" }
		val preview = markdownPreview(markdown, null, "Image", keepImages = 3) { "Pic $it" }
		assertEquals(
			"![](hammer://image/1)\n![](hammer://image/2)\n![](hammer://image/3)\n*Pic 4*\n*Pic 5*",
			preview,
		)
	}

	@Test
	fun `an image inside prose is named, as only an image line is drawn`() {
		val preview = markdownPreview("The ![x](hammer://image/3) grins.\n![x](hammer://image/4)", null, "Image", keepImages = 3, imageName = names::get)
		assertEquals("The *Cheshire Cat* grins.\n![](hammer://image/4)", preview)
	}

	@Test
	fun `a kept image keeps its quote or list marker`() {
		val preview = markdownPreview("> ![x](hammer://image/1)\n1. ![x](hammer://image/2)", null, "Image", keepImages = 3)
		assertEquals("> ![](hammer://image/1)\n1. ![](hammer://image/2)", preview)
	}

	@Test
	fun `a kept reference-style image is written inline, as its definition is dropped`() {
		val preview = markdownPreview("See:\n![x][c]\n\n[c]: hammer://image/3\n", null, "Image", keepImages = 1, imageName = names::get)
		assertEquals("See:\n![](hammer://image/3)", preview)
	}

	@Test
	fun `truncation never splits a kept image`() {
		val text = "word ".repeat(10) + "\n![image](hammer://image/3)\nand more words after it"
		for (maxLength in 20..text.length) {
			val result = markdownPreview(text, maxLength, "Image", keepImages = 1, imageName = names::get)
			assertTrue(!result.contains("![") || result.contains("![](hammer://image/3)"), "maxLength $maxLength: $result")
			assertTrue(result.length <= maxLength, "maxLength $maxLength: $result")
		}
	}

	@Test
	fun `markdown characters in the name are escaped`() {
		val preview = markdownPreview("![image](hammer://image/3)", null, "Image") { "Cat_*1* [x]" }
		assertEquals("""*Cat\_\*1\* \[x\]*""", preview)
	}

	@Test
	fun `an ampersand in the name is escaped so it never starts an entity`() {
		val preview = markdownPreview("![image](hammer://image/3)", null, "Image") { "&copy; Cat" }
		assertEquals("""*\&copy; Cat*""", preview)
	}

	@Test
	fun `text that looks like an out-of-range image mark is left as it is`() {
		val mark = "2147483648"
		assertEquals("a $mark b", markdownPreview("a $mark b", null, "Image"))
		assertEquals(mark, markdownPreview(mark, null, "Image", keepImages = 1))
	}

	@Test
	fun `short text is only trimmed`() {
		assertEquals("Short **bold** text", preview("Short **bold** text\n", maxLength = 256))
		assertEquals("x".repeat(256), preview("x".repeat(256), maxLength = 256))
	}

	@Test
	fun `no length limit never truncates`() {
		val long = "word ".repeat(500).trim()
		assertEquals(long, preview(long))
	}

	@Test
	fun `truncation measures the text after images are replaced`() {
		val text = "Alice met the cat. ![image](hammer://image/3)"
		assertEquals("Alice met the cat. *Cheshire Cat*", preview(text, maxLength = 40))
	}

	@Test
	fun `truncation never splits a reference`() {
		val text = "word ".repeat(10) + "![image](hammer://image/3) and more words after it"
		for (maxLength in 20..text.length) {
			val result = preview(text, maxLength)
			assertFalse(result.contains("hammer://"), "maxLength $maxLength: $result")
			assertFalse(result.contains("!["), "maxLength $maxLength: $result")
			assertFalse(result.contains("*Cheshire…"), "maxLength $maxLength: $result")
			assertTrue(result.length <= maxLength, "maxLength $maxLength: $result")
		}
	}

	@Test
	fun `truncation cuts at whitespace and ends in an ellipsis`() {
		assertEquals("alpha beta…", preview("alpha beta gamma delta", maxLength = 13))
		assertEquals("alpha beta gamma…", preview("alpha beta gamma delta", maxLength = 17))
	}

	@Test
	fun `truncation keeps a link whole`() {
		assertEquals("See…", preview("See [the long link text](https://e.com) now", maxLength = 20))
	}

	@Test
	fun `a single overlong word is cut at the limit`() {
		val result = preview("x".repeat(300), maxLength = 256)
		assertEquals("x".repeat(255) + "…", result)
	}
}
