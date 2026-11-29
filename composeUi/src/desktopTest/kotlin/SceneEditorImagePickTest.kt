import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.arkivanov.decompose.value.MutableValue
import com.darkrockstudios.apps.hammer.common.components.images.PendingImageInsert
import com.darkrockstudios.apps.hammer.common.components.images.TextCaret
import com.darkrockstudios.apps.hammer.common.components.storyeditor.sceneeditor.SceneEditor
import com.darkrockstudios.apps.hammer.common.compose.LocalImageProvider
import com.darkrockstudios.apps.hammer.common.compose.markdowneditor.MARKDOWN_FORMAT_BAR_INSERT_IMAGE_TAG
import com.darkrockstudios.apps.hammer.common.compose.rememberRootSnackbarHostState
import com.darkrockstudios.apps.hammer.common.data.PlatformRichText
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.image.ImageDef
import com.darkrockstudios.apps.hammer.common.preview.KoinApplicationPreview
import com.darkrockstudios.apps.hammer.common.preview.sceneeditor.fakeSceneEditor
import com.darkrockstudios.apps.hammer.common.storyeditor.sceneeditor.SceneEditorUi
import com.darkrockstudios.texteditor.richstyle.ImageBlockResource
import com.darkrockstudios.texteditor.richstyle.ImageProvider
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SceneEditorImagePickTest {

	@get:Rule
	val compose = createComposeRule()

	private val imageProvider = object : ImageProvider {
		override fun resolve(source: String): State<ImageBlockResource> = mutableStateOf(ImageBlockResource.Loading)
	}

	/** A scene with an image picked before its editor was shown, as after a rotation. */
	private class PickingSceneEditor(
		caret: TextCaret,
		base: SceneEditor = fakeSceneEditor(markdown = "First\n\nLast"),
	) : SceneEditor by base {
		private val _state = MutableValue(
			base.state.value.copy(
				pendingImageInsert = PendingImageInsert(ImageDef(id = 3, name = "Cat", fileExtension = "png"), caret),
			)
		)
		override val state = _state

		var content = ""
		val pickedAt = mutableListOf<TextCaret>()

		override fun onContentChanged(content: PlatformRichText) {
			this.content = content.convertToMarkdown()
		}

		override fun pickImageForInsert(caret: TextCaret) {
			pickedAt += caret
		}

		override fun consumePendingImageInsert() {
			_state.value = _state.value.copy(pendingImageInsert = null)
		}
	}

	private fun show(component: SceneEditor) {
		compose.setContent {
			KoinApplicationPreview {
				CompositionLocalProvider(LocalImageProvider provides imageProvider) {
					SceneEditorUi(component, rememberRootSnackbarHostState())
				}
			}
		}
		compose.waitUntil(timeoutMillis = 10_000) { component.state.value.pendingImageInsert == null }
		compose.waitForIdle()
	}

	@Test
	fun `a waiting image goes in where its pick started`() {
		val component = PickingSceneEditor(caret = LAST_LINE_END)

		show(component)

		assertNull(component.state.value.pendingImageInsert)
		val image = component.content.indexOf("hammer://image/3")
		assertTrue(image > component.content.indexOf("Last"), component.content)
	}

	@Test
	fun `a pick starts from the editor's caret`() {
		val component = PickingSceneEditor(caret = LAST_LINE_END)
		show(component)

		// Inserting the waiting image left the caret on the line below it.
		compose.onNodeWithTag(MARKDOWN_FORMAT_BAR_INSERT_IMAGE_TAG, useUnmergedTree = true)
			.performScrollTo()
			.performClick()
		compose.waitForIdle()

		assertEquals(listOf(TextCaret(line = LAST_LINE_END.line + 2, char = 0)), component.pickedAt)
	}

	private companion object {
		/** After "Last", which the blank line between paragraphs makes the third line. */
		val LAST_LINE_END = TextCaret(line = 2, char = 4)
	}
}
