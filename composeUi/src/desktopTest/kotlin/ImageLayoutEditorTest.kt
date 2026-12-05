import androidx.compose.ui.graphics.ImageBitmap
import com.darkrockstudios.apps.hammer.common.compose.markdown.HammerMarkdownConfiguration
import com.darkrockstudios.apps.hammer.common.compose.markdowneditor.applyImageLayouts
import com.darkrockstudios.apps.hammer.common.compose.markdowneditor.imageAtCursor
import com.darkrockstudios.apps.hammer.common.compose.markdowneditor.setImageLayout
import com.darkrockstudios.apps.hammer.common.data.references.ImageAlign
import com.darkrockstudios.apps.hammer.common.storyeditor.sceneeditor.loadSceneContent
import com.darkrockstudios.apps.hammer.common.data.references.ImageLayout
import com.darkrockstudios.texteditor.CharLineOffset
import com.darkrockstudios.texteditor.markdown.MarkdownExtension
import com.darkrockstudios.texteditor.markdown.withMarkdown
import com.darkrockstudios.texteditor.richstyle.ImageBlockAlignment
import com.darkrockstudios.texteditor.richstyle.ImageBlockSize
import com.darkrockstudios.texteditor.richstyle.ImageBlockSpanStyle
import com.darkrockstudios.texteditor.richstyle.ImageLength
import com.darkrockstudios.texteditor.richstyle.InMemoryImageProvider
import com.darkrockstudios.texteditor.state.TextEditorState
import io.mockk.mockk
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ImageLayoutEditorTest {

	private val provider = InMemoryImageProvider().apply { put("hammer://image/12", ImageBitmap(4, 3)) }

	private fun TestScope.newEditor(markdown: String): MarkdownExtension {
		val state = TextEditorState(scope = this, measurer = mockk(relaxed = true))
		return state.withMarkdown(HammerMarkdownConfiguration, provider).apply { importMarkdown(markdown) }
	}

	private fun MarkdownExtension.imageStyle(): ImageBlockSpanStyle =
		editorState.richSpanManager.getAllRichSpans().map { it.style }.filterIsInstance<ImageBlockSpanStyle>().single()

	private fun MarkdownExtension.imageLine() = exportAsMarkdown().lines().single { "hammer://image" in it }

	private fun fraction(f: Float) = ImageBlockSize(maxWidth = ImageLength.Fraction(f), upscale = true)

	@Test
	fun `a loaded image is drawn at the width and on the side its settings ask for`() = runTest {
		val editor = newEditor("Above\n![a](hammer://image/12?w=50&align=left)\nBelow")

		applyImageLayouts(editor.editorState)

		assertEquals(fraction(0.5f), editor.imageStyle().size)
		assertEquals(ImageBlockAlignment.Left, editor.imageStyle().align)
	}

	@Test
	fun `a loaded image without a width keeps the editor's default size`() = runTest {
		val editor = newEditor("Above\n![a](hammer://image/12?align=right)\nBelow")

		applyImageLayouts(editor.editorState)

		assertNull(editor.imageStyle().size)
		assertEquals(ImageBlockAlignment.Right, editor.imageStyle().align)
	}

	@Test
	fun `sizing images on load leaves nothing to save or undo`() = runTest {
		val editor = newEditor("Above\n![a](hammer://image/12?w=50)\nBelow")
		var edits = 0
		val watching = launch { editor.editorState.editOperations.collect { edits++ } }
		advanceUntilIdle()

		applyImageLayouts(editor.editorState)
		advanceUntilIdle()

		assertEquals(0, edits)
		assertEquals(false, editor.editorState.canUndo)
		assertEquals("![a](hammer://image/12?w=50)", editor.imageLine())
		watching.cancel()
	}

	@Test
	fun `a loaded scene draws its images at the width their settings ask for`() = runTest {
		val editor = newEditor("")

		loadSceneContent(editor, "Above\n![a](hammer://image/12?w=75)\nBelow")

		assertEquals(fraction(0.75f), editor.imageStyle().size)
	}

	@Test
	fun `the image under the cursor is found by its line`() = runTest {
		val editor = newEditor("Above\n![a](hammer://image/12)\nBelow")

		editor.editorState.cursor.updatePosition(CharLineOffset(1, 0))
		assertNotNull(imageAtCursor(editor.editorState))

		editor.editorState.cursor.updatePosition(CharLineOffset(2, 0))
		assertNull(imageAtCursor(editor.editorState))
	}

	@Test
	fun `changing an image's layout saves it with the text and resizes it`() = runTest {
		val editor = newEditor("Above\n![a](hammer://image/12)\nBelow")
		var edits = 0
		val watching = launch { editor.editorState.editOperations.collect { edits++ } }
		advanceUntilIdle()
		val image = assertNotNull(editor.editorState.richSpanManager.getAllRichSpans().single { it.style is ImageBlockSpanStyle })

		setImageLayout(editor.editorState, image, ImageLayout(widthPercent = 25, align = ImageAlign.LEFT))
		advanceUntilIdle()

		assertTrue(edits > 0, "No edit was made, so nothing would be saved")
		assertEquals("![a](hammer://image/12?w=25&align=left)", editor.imageLine())
		assertEquals(fraction(0.25f), editor.imageStyle().size)
		assertEquals(ImageBlockAlignment.Left, editor.imageStyle().align)
		assertEquals(listOf("Above", "Below"), editor.exportAsMarkdown().lines().filter { it.isNotBlank() && "hammer" !in it }.map { it.trim() })
		watching.cancel()
	}

	@Test
	fun `a layout change can be undone`() = runTest {
		val editor = newEditor("Above\n![a](hammer://image/12?w=50)\nBelow")
		applyImageLayouts(editor.editorState)
		val image = editor.editorState.richSpanManager.getAllRichSpans().single { it.style is ImageBlockSpanStyle }

		setImageLayout(editor.editorState, image, ImageLayout(align = ImageAlign.RIGHT))
		editor.editorState.undo()

		assertEquals("![a](hammer://image/12?w=50)", editor.imageLine())
	}

	@Test
	fun `clearing an image's layout writes the plain reference again`() = runTest {
		val editor = newEditor("Above\n![a](hammer://image/12?w=50&align=left)\nBelow")
		val image = editor.editorState.richSpanManager.getAllRichSpans().single { it.style is ImageBlockSpanStyle }

		setImageLayout(editor.editorState, image, ImageLayout.DEFAULT)

		assertEquals("![a](hammer://image/12)", editor.imageLine())
		assertNull(editor.imageStyle().size)
		assertEquals(ImageBlockAlignment.Center, editor.imageStyle().align)
	}
}
