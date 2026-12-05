import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.arkivanov.decompose.Child
import com.arkivanov.decompose.router.stack.ChildStack
import com.darkrockstudios.apps.hammer.common.projectroot.DestinationChildren
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class DestinationChildrenTest {

	private val notes = Child.Created(configuration = "notes", instance = "notes", key = "notes")
	private val home = Child.Created(configuration = "home", instance = "home", key = "home")

	@Test
	fun `A destination kept alive below Home keeps its scroll position`() = runComposeUiTest {
		var stack by mutableStateOf(ChildStack(active = notes, backStack = listOf(home)))
		setContent {
			DestinationChildren(stack = stack, liveKeys = setOf("home", "notes")) { child ->
				if (child.instance == "notes") {
					LazyColumn(state = rememberLazyListState(), modifier = Modifier.height(200.dp).testTag("notes-list")) {
						items(100) { Text("Note $it", Modifier.height(40.dp)) }
					}
				} else {
					Text("Home")
				}
			}
		}
		onNodeWithTag("notes-list").performScrollToIndex(50)

		stack = ChildStack(active = home)
		waitForIdle()
		stack = ChildStack(active = notes, backStack = listOf(home))
		waitForIdle()

		onNodeWithText("Note 50").assertExists()
		onNodeWithText("Note 0").assertDoesNotExist()
	}

	@Test
	fun `A destination that is gone starts fresh when it is opened again`() = runComposeUiTest {
		var stack by mutableStateOf(ChildStack(active = notes, backStack = listOf(home)))
		var liveKeys by mutableStateOf(setOf("home", "notes"))
		setContent {
			DestinationChildren(stack = stack, liveKeys = liveKeys) { child ->
				if (child.instance == "notes") {
					LazyColumn(state = rememberLazyListState(), modifier = Modifier.height(200.dp).testTag("notes-list")) {
						items(100) { Text("Note $it", Modifier.height(40.dp)) }
					}
				} else {
					Text("Home")
				}
			}
		}
		onNodeWithTag("notes-list").performScrollToIndex(50)

		stack = ChildStack(active = home)
		liveKeys = setOf("home")
		waitForIdle()
		stack = ChildStack(active = notes, backStack = listOf(home))
		liveKeys = setOf("home", "notes")
		waitForIdle()

		onNodeWithText("Note 0").assertExists()
	}
}
