import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import com.darkrockstudios.apps.hammer.common.encyclopedia.AliasAddCard
import com.darkrockstudios.apps.hammer.common.preview.KoinApplicationPreview
import com.darkrockstudios.apps.hammer.common.storyeditor.sceneeditor.AddTagCard
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class AddTagAndAliasCardTest : BaseTest() {
	@get:Rule
	val compose = createComposeRule()

	private var draft by mutableStateOf("")
	private val submitted = mutableListOf<String>()

	private fun show(card: @Composable () -> Unit) {
		compose.setContent {
			KoinApplicationPreview { card() }
		}
		compose.waitForIdle()
	}

	private fun showAddTag() = show {
		AddTagCard(
			draft = draft,
			onDraftChange = { draft = it },
			suggestions = emptyList(),
			onSelectSuggestion = {},
			onDone = { submitted += draft },
		)
	}

	private fun showAddAlias() = show {
		AliasAddCard(
			alias = draft,
			onAliasChange = { draft = it },
			onDone = { submitted += draft },
		)
	}

	private fun typeAndPressEnter(text: String) {
		val field = compose.onNode(hasSetTextAction())
		field.performClick()
		field.performTextInput(text)
		field.performKeyInput { pressKey(Key.Enter) }
		compose.waitForIdle()
	}

	@Test
	fun `The tag field is focused when the dialog opens`() {
		showAddTag()

		compose.onNode(hasSetTextAction()).assertIsFocused()
	}

	@Test
	fun `A single Enter submits the tag`() {
		showAddTag()

		typeAndPressEnter("gothic")

		assertEquals(listOf("gothic"), submitted)
	}

	@Test
	fun `The alias field is focused when the dialog opens`() {
		showAddAlias()

		compose.onNode(hasSetTextAction()).assertIsFocused()
	}

	@Test
	fun `A single Enter submits the alias`() {
		showAddAlias()

		typeAndPressEnter("The Captain")

		assertEquals(listOf("The Captain"), submitted)
	}
}
