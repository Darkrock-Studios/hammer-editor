import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.unit.dp
import com.arkivanov.decompose.value.MutableValue
import com.arkivanov.decompose.value.update
import com.darkrockstudios.apps.hammer.common.components.storyeditor.readermode.ReaderMode
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.preview.KoinApplicationPreview
import com.darkrockstudios.apps.hammer.common.preview.fakeProjectDef
import com.darkrockstudios.apps.hammer.common.storyeditor.readermode.READER_MODE_EDIT_TAG
import com.darkrockstudios.apps.hammer.common.storyeditor.readermode.READER_MODE_HEADINGS_TOGGLE_TAG
import com.darkrockstudios.apps.hammer.common.storyeditor.readermode.READER_MODE_INCREASE_FONT_TAG
import com.darkrockstudios.apps.hammer.common.storyeditor.readermode.READER_MODE_LIST_TAG
import com.darkrockstudios.apps.hammer.common.storyeditor.readermode.READER_MODE_NEXT_CHAPTER_TAG
import com.darkrockstudios.apps.hammer.common.storyeditor.readermode.ReaderModeUi
import com.darkrockstudios.apps.hammer.common.storyeditor.readermode.readerSceneBodyTag
import com.darkrockstudios.apps.hammer.common.storyeditor.readermode.readerSceneHeadingTag
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReaderModeUiTest : BaseTest() {

	@get:Rule
	val compose = createComposeRule()

	private val projectDef = fakeProjectDef()

	private fun item(id: Int, name: String, type: SceneItem.Type) =
		SceneItem(projectDef = projectDef, type = type, id = id, name = name, order = id)

	private val chapterOne = item(1, "Arrival", SceneItem.Type.Group)
	private val chapterTwo = item(4, "The Dark Night", SceneItem.Type.Group)
	private val harbour = item(2, "The Harbour", SceneItem.Type.Scene)
	private val lampRoom = item(3, "The Lamp Room", SceneItem.Type.Scene)

	private val reader = FakeReader(
		ReaderMode.State(
			chapters = listOf(
				ReaderMode.ReaderChapter(chapterOne, sceneCount = 2),
				ReaderMode.ReaderChapter(chapterTwo, sceneCount = 0),
			),
			activeChapterId = chapterOne.id,
			scenes = listOf(
				ReaderMode.ReaderScene(harbour, "The keeper stepped off the ferry."),
				ReaderMode.ReaderScene(lampRoom, "One hundred and nine steps."),
			),
			isLoading = false,
		)
	)

	private fun showReader() {
		compose.setContent {
			KoinApplicationPreview {
				Box(modifier = Modifier.size(420.dp, 900.dp)) {
					ReaderModeUi(component = reader)
				}
			}
		}
	}

	@Test
	fun `Scenes are stitched with no headings by default`() {
		showReader()

		compose.onNodeWithTag(readerSceneBodyTag(harbour.id)).assertTextEquals("The keeper stepped off the ferry.")
		compose.onNodeWithTag(readerSceneBodyTag(lampRoom.id)).assertTextEquals("One hundred and nine steps.")
		compose.onNodeWithTag(readerSceneHeadingTag(harbour.id)).assertDoesNotExist()
	}

	@Test
	fun `Nothing sits between scenes when headings are off`() {
		showReader()

		val rowTags = compose.onNodeWithTag(READER_MODE_LIST_TAG).onChildren().fetchSemanticsNodes()
			.map { it.config.getOrNull(SemanticsProperties.TestTag) }
		val harbourIndex = rowTags.indexOf(readerSceneBodyTag(harbour.id))

		assertEquals(readerSceneBodyTag(lampRoom.id), rowTags[harbourIndex + 1])
	}

	@Test
	fun `Scene headings show when enabled`() {
		showReader()

		compose.onNodeWithTag(READER_MODE_HEADINGS_TOGGLE_TAG).performClick()
		compose.waitForIdle()

		compose.onNodeWithTag(readerSceneHeadingTag(harbour.id)).assertIsDisplayed()
		compose.onNodeWithTag(readerSceneHeadingTag(lampRoom.id)).assertIsDisplayed()
	}

	@Test
	fun `A scene heading opens that scene in the editor`() {
		reader.update { it.copy(showSceneHeadings = true) }
		showReader()

		compose.onNodeWithTag(readerSceneHeadingTag(lampRoom.id)).performClick()

		assertEquals(listOf<SceneItem?>(lampRoom), reader.edited)
	}

	@Test
	fun `Edit opens the scene being read`() {
		showReader()

		compose.onNodeWithTag(READER_MODE_EDIT_TAG).performClick()

		assertEquals(listOf<SceneItem?>(null), reader.edited)
	}

	@Test
	fun `The scene at the top of the column is reported as in view`() {
		showReader()
		compose.waitForIdle()

		assertEquals(harbour, reader.inView.last())
	}

	@Test
	fun `A scroll request is acknowledged once the chapter is on screen`() {
		reader.update { it.copy(scrollToSceneId = lampRoom.id) }
		showReader()
		compose.waitForIdle()

		assertEquals(1, reader.scrollsHandled)
	}

	@Test
	fun `Font size and chapter controls reach the component`() {
		showReader()

		compose.onNodeWithTag(READER_MODE_INCREASE_FONT_TAG).performClick()
		compose.onNodeWithTag(READER_MODE_LIST_TAG).performScrollToNode(hasTestTag(READER_MODE_NEXT_CHAPTER_TAG))
		compose.onNodeWithTag(READER_MODE_NEXT_CHAPTER_TAG).performClick()

		assertEquals(1, reader.fontIncreases)
		assertEquals(1, reader.nextChapters)
	}

	/** Presses [keys] in order within one frame. */
	@OptIn(ExperimentalTestApi::class)
	private fun pressInReader(keys: List<Key>) {
		compose.onNodeWithTag(READER_MODE_LIST_TAG).performKeyInput { keys.forEach { pressKey(it) } }
		compose.waitForIdle()
	}

	private fun pressInReader(key: Key) = pressInReader(listOf(key))

	/** Pages down once, so a later Page Up is not stopped by the chapter's top. Returns a row then on screen. */
	private fun pageDownFromTop(): Int {
		val anchor = (1..LONG_CHAPTER).takeWhile { body(it).isDisplayedOrFalse() }.last()
		pressInReader(Key.PageDown)
		return anchor
	}

	/** Shows [LONG_CHAPTER] one-line scenes; [body] finds the nth, counting from 1. */
	private fun showLongChapter() {
		val scenes = (1..LONG_CHAPTER).map { n ->
			ReaderMode.ReaderScene(item(LONG_SCENE_ID + n, "Scene $n", SceneItem.Type.Scene), "Line $n")
		}
		reader.update { it.copy(scenes = scenes) }
		showReader()
	}

	private fun body(n: Int) = compose.onNodeWithTag(readerSceneBodyTag(LONG_SCENE_ID + n))

	private fun bodyTop(n: Int) = body(n).getUnclippedBoundsInRoot().top.value

	private fun firstShown() = (1..LONG_CHAPTER).firstOrNull { body(it).isDisplayedOrFalse() }

	@Test
	fun `Page Down scrolls a page and keeps the line that was cut off in view`() {
		showLongChapter()
		val listTop = compose.onNodeWithTag(READER_MODE_LIST_TAG).getUnclippedBoundsInRoot().top.value
		val lastShownBefore = (1..LONG_CHAPTER).takeWhile { body(it).isDisplayedOrFalse() }.last()

		pressInReader(Key.PageDown)

		// The last row shown, whole or cut off at the bottom, now sits whole below the top edge.
		body(1).assertDoesNotExist()
		assertTrue(bodyTop(lastShownBefore) >= listTop, "line $lastShownBefore straddles the top edge")
	}

	@Test
	fun `Page Up returns to where the page started`() {
		showLongChapter()
		val anchor = pageDownFromTop()
		val start = bodyTop(anchor)

		pressInReader(Key.PageDown)
		pressInReader(Key.PageUp)

		assertEquals(start, bodyTop(anchor), "row $anchor; first row shown ${firstShown()}")
	}

	@Test
	fun `A page key during a page's scroll is dropped, so pages stay aligned`() {
		showLongChapter()
		val start = bodyTop(1)

		pressInReader(listOf(Key.PageDown, Key.PageDown))
		pressInReader(Key.PageUp)

		assertEquals(start, bodyTop(1))
	}

	@Test
	fun `An arrow during a page's scroll is dropped, so pages stay aligned`() {
		showLongChapter()
		val anchor = pageDownFromTop()
		val start = bodyTop(anchor)

		pressInReader(listOf(Key.PageDown, Key.DirectionDown))
		pressInReader(Key.PageUp)

		assertEquals(start, bodyTop(anchor), "row $anchor; first row shown ${firstShown()}")
	}

	@Test
	fun `Down arrow scrolls after clicking into the text`() {
		showLongChapter()
		body(1).performClick()
		compose.waitForIdle()
		val before = bodyTop(1)

		pressInReader(Key.DirectionDown)

		assertTrue(bodyTop(1) < before)
	}

	@Test
	fun `Down arrow leaves the reader alone while a scene heading has focus`() {
		reader.update { it.copy(showSceneHeadings = true) }
		showLongChapter()
		compose.onNodeWithTag(readerSceneHeadingTag(LONG_SCENE_ID + 1)).requestFocus()
		val before = bodyTop(1)

		pressInReader(Key.DirectionDown)

		assertEquals(before, bodyTop(1))
	}

	@Test
	fun `Page Down still scrolls after clicking into the text`() {
		showLongChapter()
		body(1).performClick()
		compose.waitForIdle()

		pressInReader(Key.PageDown)

		// Scene 1 holds focus, so the list keeps it composed off screen.
		body(2).assertDoesNotExist()
	}

	@Test
	fun `Reloading the chapter leaves focus where it is`() {
		showLongChapter()
		compose.onNodeWithTag(READER_MODE_INCREASE_FONT_TAG).requestFocus()
		compose.onNodeWithTag(READER_MODE_INCREASE_FONT_TAG).assertIsFocused()

		reader.update { it.copy(isLoading = true) }
		compose.waitForIdle()
		reader.update { it.copy(isLoading = false) }
		compose.waitForIdle()

		compose.onNodeWithTag(READER_MODE_INCREASE_FONT_TAG).assertIsFocused()
	}

	@Test
	fun `Down arrow still scrolls after the font size changes`() {
		showLongChapter()
		reader.update { it.copy(fontSize = it.fontSize + 4f) }
		compose.waitForIdle()
		val before = bodyTop(1)

		pressInReader(Key.DirectionDown)

		assertTrue(bodyTop(1) < before)
	}

	@Test
	fun `Down arrow scrolls less than a page`() {
		showLongChapter()
		val before = bodyTop(1)

		pressInReader(Key.DirectionDown)

		val moved = before - bodyTop(1)
		assertTrue(moved > 0f && moved < 100f, "moved $moved")
	}

	@Test
	fun `An empty chapter says so`() {
		reader.update { it.copy(activeChapterId = chapterTwo.id, scenes = emptyList()) }
		showReader()

		compose.onNodeWithText("This chapter has no scenes yet").assertIsDisplayed()
	}
}

// Must outlast two full pages at any font's row height, or the second stops short at the end.
private const val LONG_CHAPTER = 160
private const val LONG_SCENE_ID = 100

private class FakeReader(initial: ReaderMode.State) : ReaderMode {
	override val state = MutableValue(initial)

	val edited = mutableListOf<SceneItem?>()
	val inView = mutableListOf<SceneItem?>()
	var scrollsHandled = 0
	var fontIncreases = 0
	var nextChapters = 0

	fun update(transform: (ReaderMode.State) -> ReaderMode.State) = state.update(transform)

	override fun showChapter(chapterId: Int) {}
	override fun nextChapter() {
		nextChapters++
	}

	override fun previousChapter() {}
	override fun showScene(sceneItem: SceneItem) {}
	override fun scrollHandled() {
		scrollsHandled++
		state.update { it.copy(scrollToSceneId = null) }
	}

	override fun sceneInView(sceneItem: SceneItem?) {
		inView.add(sceneItem)
	}

	override fun editScene(sceneItem: SceneItem?) {
		edited.add(sceneItem)
	}

	override fun toggleSceneHeadings() = state.update { it.copy(showSceneHeadings = !it.showSceneHeadings) }
	override fun increaseFontSize() {
		fontIncreases++
	}

	override fun decreaseFontSize() {}
	override fun resetFontSize() {}
	override fun setEditorMaxWidth(width: Float) {}
	override fun resetEditorMaxWidth() {}
	override fun close() {}
}

private fun androidx.compose.ui.test.SemanticsNodeInteraction.isDisplayedOrFalse(): Boolean =
	runCatching { assertIsDisplayed() }.isSuccess
