import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.darkrockstudios.apps.hammer.common.compose.rememberRootSnackbarHostState
import com.darkrockstudios.apps.hammer.common.preview.KoinApplicationPreview
import com.darkrockstudios.apps.hammer.common.preview.projectselection.fakeProjectsList
import com.darkrockstudios.apps.hammer.common.projectselection.ProjectListUi
import org.junit.Rule
import org.junit.Test

private const val EMPTY_TEXT = "No projects yet"

class ProjectListEmptyTest : BaseTest() {

	@get:Rule
	val compose = createComposeRule()

	private fun showList(loaded: Boolean) {
		compose.setContent {
			KoinApplicationPreview {
				ProjectListUi(
					component = fakeProjectsList(emptyList(), loaded = loaded),
					rootSnackbar = rememberRootSnackbarHostState(),
				)
			}
		}
	}

	@Test
	fun `an empty library says so once loaded`() {
		showList(loaded = true)
		compose.onNodeWithText(EMPTY_TEXT).assertIsDisplayed()
	}

	@Test
	fun `a library still loading does not claim to be empty`() {
		showList(loaded = false)
		compose.onNodeWithText(EMPTY_TEXT).assertDoesNotExist()
	}
}
