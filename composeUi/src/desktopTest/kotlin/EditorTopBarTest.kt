import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.arkivanov.decompose.value.MutableValue
import com.darkrockstudios.apps.hammer.common.components.storyeditor.sceneeditor.SceneEditor
import com.darkrockstudios.apps.hammer.common.compose.TopBar
import com.darkrockstudios.apps.hammer.common.compose.rememberRootSnackbarHostState
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.preview.KoinApplicationPreview
import com.darkrockstudios.apps.hammer.common.preview.fakeProjectDef
import com.darkrockstudios.apps.hammer.common.storyeditor.sceneeditor.EditorTopBar
import io.mockk.every
import io.mockk.mockk
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EditorTopBarTest : BaseTest() {
	@get:Rule
	val compose = createComposeRule()

	private val longSceneName = "The Rabbit Sends in a Little Bill and Many More Words"

	private fun SemanticsNodeInteraction.getTextLayoutResult(): TextLayoutResult {
		val results = mutableListOf<TextLayoutResult>()
		fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
		return results.single()
	}

	@Test
	fun `EditorTopBar limits long scene name to 1 line and truncates with ellipsis`() {
		val component: SceneEditor = mockk(relaxed = true)
		val state = SceneEditor.State(
			sceneItem = SceneItem(
				projectDef = fakeProjectDef(),
				type = SceneItem.Type.Scene,
				id = 1,
				name = longSceneName,
				order = 0,
			),
			isLoading = false,
			isEditingName = false,
		)
		every { component.state } returns MutableValue(state)

		compose.setContent {
			KoinApplicationPreview {
				Box(modifier = Modifier.width(360.dp)) {
					EditorTopBar(
						component = component,
						rootSnackbar = rememberRootSnackbarHostState(),
						onToggleMetadata = {},
					)
				}
			}
		}

		val layoutResult = compose.onNodeWithText(longSceneName).getTextLayoutResult()
		assertEquals(1, layoutResult.lineCount, "Scene name should be limited to 1 line")
		assertTrue(layoutResult.isLineEllipsized(0), "Scene name should truncate with ellipsis")
	}

	@Test
	fun `TopBar limits long scene name to 1 line and truncates with ellipsis`() {
		compose.setContent {
			KoinApplicationPreview {
				Box(modifier = Modifier.width(300.dp)) {
					TopBar(
						title = mutableStateOf(longSceneName),
						onClose = {},
						menuItems = emptySet(),
					)
				}
			}
		}

		val layoutResult = compose.onNodeWithText(longSceneName).getTextLayoutResult()
		assertEquals(1, layoutResult.lineCount, "TopBar title should be limited to 1 line")
		assertTrue(layoutResult.isLineEllipsized(0), "TopBar title should truncate with ellipsis")
	}
}
