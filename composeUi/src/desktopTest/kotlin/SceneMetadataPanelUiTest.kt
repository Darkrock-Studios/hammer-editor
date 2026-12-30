import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.arkivanov.decompose.Cancellation
import com.arkivanov.decompose.value.MutableValue
import com.arkivanov.decompose.value.Value
import com.darkrockstudios.apps.hammer.base.timeline.CalendarDef
import com.darkrockstudios.apps.hammer.base.timeline.CalendarPreset
import com.darkrockstudios.apps.hammer.base.timeline.StoryCalendar
import com.darkrockstudios.apps.hammer.base.timeline.StoryDate
import com.darkrockstudios.apps.hammer.common.components.storyeditor.sceneeditor.scenemetadata.SceneMetadataPanel
import com.darkrockstudios.apps.hammer.common.components.timeline.TimelinePlacementLink
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryDef
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.entitycatalog.CatalogItem
import com.darkrockstudios.apps.hammer.common.data.entitycatalog.CatalogKind
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.scenemetadata.SceneMetadata
import com.darkrockstudios.apps.hammer.common.preview.fakeProjectDef
import com.darkrockstudios.apps.hammer.common.storyeditor.sceneeditor.SceneMetadataPanelUi
import com.darkrockstudios.apps.hammer.common.timeline.TIMELINE_PLACEMENTS_TAG
import com.darkrockstudios.apps.hammer.common.timeline.timelinePlacementChipTag
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SceneMetadataPanelUiTest : BaseTest() {
	@get:Rule
	val compose = createComposeRule()

	private val projectDef = fakeProjectDef()
	private val alice = EntryDef(projectDef, id = 3, type = EntryType.PERSON, name = "Alice")
	private val wonderland = EntryDef(projectDef, id = 7, type = EntryType.PLACE, name = "Wonderland")
	private val cheshireCat = EntryDef(projectDef, id = 9, type = EntryType.PERSON, name = "Cheshire Cat")

	private fun componentSetup(data: SceneMetadataPanel.State): SceneMetadataPanel {
		val component: SceneMetadataPanel = mockk(relaxed = true)

		val observer = slot<(SceneMetadataPanel.State) -> Unit>()
		val stateValue: Value<SceneMetadataPanel.State> = mockk()
		every { stateValue.subscribe(capture(observer)) } returns mockk<Cancellation>().apply {
			every { cancel() } just Runs
		}
		every { stateValue.value } returns data
		every { component.state } returns stateValue
		every { component.validateDraftName(any()) } returns true

		return component
	}

	/** A component whose reference changes show in its state. */
	private fun liveComponent(data: SceneMetadataPanel.State): SceneMetadataPanel {
		val live = MutableValue(data)
		fun change(transform: SceneMetadata.() -> SceneMetadata) {
			live.value = live.value.copy(metadata = live.value.metadata.transform())
		}
		return mockk<SceneMetadataPanel>(relaxed = true).also { component ->
			every { component.state } returns live
			every { component.validateDraftName(any()) } returns true
			every { component.addConfirmedReference(any()) } answers { change { withReferences(confirm = setOf(firstArg())) } }
			every { component.dismissReference(any()) } answers { change { withReferences(dismiss = setOf(firstArg())) } }
			every { component.restoreDismissedReference(any()) } answers { change { withReferences(clear = setOf(firstArg())) } }
		}
	}

	private fun openPicker(component: SceneMetadataPanel) {
		compose.setContent { SceneMetadataPanelUi(component = component, closeMetadata = {}) }
		compose.onNodeWithText("+ Add reference", ignoreCase = true).performScrollTo().performClick()
	}

	private val onMain = TimelinePlacementLink(eventId = 7, timelineName = "Main", label = "The evening")
	private val onBefore = TimelinePlacementLink(
		eventId = 12,
		timelineName = "Before the evening",
		start = StoryDate(mapOf(StoryCalendar.YEAR to 1907L)),
		calendar = CalendarDef(CalendarPreset.GREGORIAN),
	)
	private val straggler = TimelinePlacementLink(eventId = 15, timelineName = null)

	private fun state(
		confirmedRefs: List<EntryDef> = emptyList(),
		dismissedRefs: List<EntryDef> = emptyList(),
		timelines: List<TimelinePlacementLink> = emptyList(),
		entryChoices: List<CatalogItem> = emptyList(),
	) = SceneMetadataPanel.State(
		sceneItem = SceneItem(projectDef, SceneItem.Type.Scene, id = 1, name = "Tea Party", order = 0),
		confirmedRefs = confirmedRefs,
		dismissedRefs = dismissedRefs,
		timelines = timelines,
		entryChoices = entryChoices,
		metadata = SceneMetadata(
			confirmedReferences = confirmedRefs.map { it.id }.toSet(),
			dismissedReferences = dismissedRefs.map { it.id }.toSet(),
		),
	)

	private fun choice(def: EntryDef) = CatalogItem(CatalogKind.Entry, def.id, def.name, entryType = def.type)

	/** The picker's row for [def]; its chip in the panel behind has no checkbox. */
	private fun pickerRow(def: EntryDef) = compose.onNode(isToggleable() and hasText(def.name))

	@Test
	fun `Confirmed references render under their bucket labels`() {
		val component = componentSetup(state(confirmedRefs = listOf(wonderland, alice)))

		compose.setContent { SceneMetadataPanelUi(component = component, closeMetadata = {}) }

		val characters = compose.onNodeWithText("CHARACTERS").assertIsDisplayed().getUnclippedBoundsInRoot()
		val aliceChip = compose.onNodeWithText("Alice").assertIsDisplayed().getUnclippedBoundsInRoot()
		val locations = compose.onNodeWithText("LOCATIONS").assertIsDisplayed().getUnclippedBoundsInRoot()
		val wonderlandChip = compose.onNodeWithText("Wonderland").assertIsDisplayed().getUnclippedBoundsInRoot()

		assertTrue(characters.bottom <= aliceChip.top, "Alice sits under CHARACTERS")
		assertTrue(aliceChip.bottom <= locations.top, "LOCATIONS follows the Alice chip")
		assertTrue(locations.bottom <= wonderlandChip.top, "Wonderland sits under LOCATIONS")
	}

	@Test
	fun `Clicking a confirmed chip opens its entry`() {
		val component = componentSetup(state(confirmedRefs = listOf(alice, wonderland)))

		compose.setContent { SceneMetadataPanelUi(component = component, closeMetadata = {}) }

		compose.onNodeWithText("Wonderland").performClick()

		verify(exactly = 1) { component.navigateToEntry(wonderland) }
		verify(exactly = 0) { component.dismissReference(any()) }
	}

	@Test
	fun `A confirmed chip's action dismisses that reference`() {
		val component = componentSetup(state(confirmedRefs = listOf(alice, wonderland)))

		compose.setContent { SceneMetadataPanelUi(component = component, closeMetadata = {}) }

		// Buckets render Characters before Locations, so the second action is Wonderland's.
		compose.onAllNodesWithContentDescription("Dismiss")[1].performClick()

		verify(exactly = 1) { component.dismissReference(wonderland.id) }
		verify(exactly = 0) { component.navigateToEntry(any()) }
	}

	@Test
	fun `A dismissed reference shows in the Dismissed section and can be restored`() {
		val component = componentSetup(state(confirmedRefs = listOf(alice), dismissedRefs = listOf(cheshireCat)))

		compose.setContent { SceneMetadataPanelUi(component = component, closeMetadata = {}) }

		compose.onNodeWithText("Cheshire Cat").assertDoesNotExist()

		compose.onNodeWithText("DISMISSED").performScrollTo().performClick()

		compose.onNodeWithText("Cheshire Cat").performScrollTo().assertIsDisplayed()
		compose.onNodeWithContentDescription("Restore").performScrollTo().performClick()

		verify(exactly = 1) { component.restoreDismissedReference(cheshireCat.id) }
		verify(exactly = 0) { component.dismissReference(any()) }
	}

	@Test
	fun `A scene on no timeline has no Timelines section`() {
		val component = componentSetup(state(confirmedRefs = listOf(alice)))

		compose.setContent { SceneMetadataPanelUi(component = component, closeMetadata = {}) }

		compose.onNodeWithText("TIMELINES").assertDoesNotExist()
		compose.onNodeWithTag(TIMELINE_PLACEMENTS_TAG).assertDoesNotExist()
	}

	@Test
	fun `Each placement gets a chip naming its timeline and when and a chip opens it`() {
		val component = componentSetup(state(timelines = listOf(onMain, onBefore, straggler)))

		compose.setContent { SceneMetadataPanelUi(component = component, closeMetadata = {}) }

		compose.onNodeWithText("TIMELINES").performScrollTo().assertIsDisplayed()
		compose.onNodeWithText("Main · The evening").performScrollTo().assertIsDisplayed()
		compose.onNodeWithText("Before the evening · 1907").performScrollTo().assertIsDisplayed()
		compose.onNodeWithText("Deleted timeline").performScrollTo().assertIsDisplayed()

		compose.onNodeWithTag(timelinePlacementChipTag(onBefore.eventId)).performScrollTo()
		compose.onNodeWithText("Before the evening · 1907").performClick()

		verify(exactly = 1) { component.showTimelinePlacement(onBefore) }
		verify(exactly = 0) { component.showTimelinePlacement(onMain) }
	}

	@Test
	fun `Adding a reference lists every entry before anything is typed`() {
		val component = componentSetup(
			state(confirmedRefs = listOf(alice), entryChoices = listOf(alice, cheshireCat, wonderland).map(::choice))
		)
		compose.setContent { SceneMetadataPanelUi(component = component, closeMetadata = {}) }

		compose.onNodeWithText("+ Add reference", ignoreCase = true).performScrollTo().performClick()

		pickerRow(alice).assertIsDisplayed().assertIsOn()
		pickerRow(cheshireCat).assertIsDisplayed().assertIsOff()
		pickerRow(wonderland).assertIsDisplayed().assertIsOff()
	}

	@Test
	fun `Several entries can be ticked without the picker closing`() {
		val component = componentSetup(state(entryChoices = listOf(alice, cheshireCat, wonderland).map(::choice)))
		compose.setContent { SceneMetadataPanelUi(component = component, closeMetadata = {}) }
		compose.onNodeWithText("+ Add reference", ignoreCase = true).performScrollTo().performClick()

		pickerRow(alice).performClick()
		pickerRow(wonderland).performClick()

		verify(exactly = 1) { component.addConfirmedReference(alice.id) }
		verify(exactly = 1) { component.addConfirmedReference(wonderland.id) }
		pickerRow(cheshireCat).assertIsDisplayed()
	}

	@Test
	fun `Unticking a reference in the picker dismisses it`() {
		val component = componentSetup(
			state(confirmedRefs = listOf(alice, wonderland), entryChoices = listOf(alice, wonderland).map(::choice))
		)
		compose.setContent { SceneMetadataPanelUi(component = component, closeMetadata = {}) }
		compose.onNodeWithText("+ Add reference", ignoreCase = true).performScrollTo().performClick()

		pickerRow(alice).performClick()

		verify(exactly = 1) { component.dismissReference(alice.id) }
		verify(exactly = 0) { component.dismissReference(wonderland.id) }
		verify(exactly = 0) { component.addConfirmedReference(any()) }
	}

	@Test
	fun `Undoing a tick leaves no trace of the entry`() {
		val component = liveComponent(state(entryChoices = listOf(alice, cheshireCat).map(::choice)))
		openPicker(component)

		pickerRow(alice).performClick()
		pickerRow(alice).assertIsOn().performClick()

		pickerRow(alice).assertIsOff()
		assertEquals(SceneMetadata(), component.state.value.metadata)
	}

	@Test
	fun `Undoing a tick on a dismissed entry dismisses it again`() {
		val component = liveComponent(state(dismissedRefs = listOf(alice), entryChoices = listOf(choice(alice))))
		openPicker(component)

		pickerRow(alice).performClick()
		pickerRow(alice).assertIsOn().performClick()

		assertEquals(SceneMetadata(dismissedReferences = setOf(alice.id)), component.state.value.metadata)
	}

	@Test
	fun `Enter adds the first match, and nothing once the search is clear`() {
		val component = liveComponent(state(entryChoices = listOf(alice, cheshireCat, wonderland).map(::choice)))
		openPicker(component)
		val search = compose.onNode(hasSetTextAction() and isFocused())

		search.performTextInput("wonder")
		search.performImeAction()
		compose.waitForIdle()
		search.performImeAction()
		compose.waitForIdle()

		assertEquals(setOf(wonderland.id), component.state.value.metadata.confirmedReferences)
	}

	@Test
	fun `Undoing a tick still leaves no trace after the composition is recreated`() {
		val component = liveComponent(state(entryChoices = listOf(alice, cheshireCat).map(::choice)))
		var shown by mutableStateOf(true)
		compose.setContent {
			val holder = rememberSaveableStateHolder()
			if (shown) {
				holder.SaveableStateProvider("panel") { SceneMetadataPanelUi(component = component, closeMetadata = {}) }
			}
		}
		compose.onNodeWithText("+ Add reference", ignoreCase = true).performScrollTo().performClick()
		pickerRow(alice).performClick()

		shown = false
		compose.waitForIdle()
		shown = true
		compose.waitForIdle()
		pickerRow(alice).assertIsOn().performClick()

		assertEquals(SceneMetadata(), component.state.value.metadata)
	}

	@Test
	fun `Every entry can be scrolled to, however many there are`() {
		val entries = (1..150).map { EntryDef(projectDef, id = it, type = EntryType.PERSON, name = "Person ${it.toString().padStart(3, '0')}") }
		openPicker(liveComponent(state(entryChoices = entries.map(::choice))))

		compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Person 150"))

		pickerRow(entries.last()).assertIsDisplayed()
	}
}
