package components.timeline

import com.darkrockstudios.apps.hammer.base.timeline.CalendarDef
import com.darkrockstudios.apps.hammer.base.timeline.CalendarPreset
import com.darkrockstudios.apps.hammer.base.timeline.TimelineDef
import com.darkrockstudios.apps.hammer.base.timeline.StoryDate
import com.darkrockstudios.apps.hammer.base.timeline.TimelineKind
import com.darkrockstudios.apps.hammer.base.timeline.TimelineLimits
import com.darkrockstudios.apps.hammer.base.timeline.TimelineMode
import com.darkrockstudios.apps.hammer.common.components.actions.ActionRegistry
import com.darkrockstudios.apps.hammer.common.components.actions.ChordKey
import com.darkrockstudios.apps.hammer.common.components.actions.HammerActions
import com.darkrockstudios.apps.hammer.common.components.actions.KeyChord
import com.darkrockstudios.apps.hammer.common.components.images.ImagePickTarget
import com.darkrockstudios.apps.hammer.common.components.images.PendingImageInsert
import com.darkrockstudios.apps.hammer.common.components.timeline.ViewTimeLineEvent
import com.darkrockstudios.apps.hammer.common.components.timeline.ViewTimeLineEventComponent
import com.darkrockstudios.apps.hammer.common.data.InsertPosition
import com.darkrockstudios.apps.hammer.common.data.MoveRequest
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryDef
import com.darkrockstudios.apps.hammer.common.data.entitycatalog.CatalogItem
import com.darkrockstudios.apps.hammer.common.data.entitycatalog.CatalogKind
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.image.ImageDef
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.scenemetadata.SceneMetadata
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.SubjectSummary
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineEvent
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineEventError
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimelineDefResult
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimelineEventDraft
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.timelineId
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimelineResult
import com.darkrockstudios.apps.hammer.common.data.tree.NodeCoordinates
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import io.mockk.every
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import utils.TestComponentContext
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ViewTimeLineEventComponentTest : TimelineComponentTestBase() {

	private val shownScenes = mutableListOf<SceneItem>()
	private val shownEntries = mutableListOf<EntryDef>()
	private val searchedTags = mutableListOf<String>()
	private val registry = ActionRegistry()
	private val shownOn = mutableListOf<Pair<String, Int>>()
	private var closes = 0
	private var shouldCloseUpdates = 0

	private fun newComponent(eventId: Int, componentContext: TestComponentContext = context) =
		ViewTimeLineEventComponent(
			componentContext = componentContext,
			projectDef = projectDef,
			eventId = eventId,
			onCloseEvent = { closes++ },
			actions = registry,
			updateShouldClose = { shouldCloseUpdates++ },
			onShowGlobalSearchForTag = { searchedTags += it },
			onShowScene = { shownScenes += it },
			onShowEntry = { shownEntries += it },
			onShowEventOn = { timeline, event -> shownOn += timeline to event },
		)

	private fun TestScope.opened(eventId: Int): ViewTimeLineEventComponent {
		val component = newComponent(eventId)
		context.resume()
		advanceUntilIdle()
		return component
	}

	private fun TimelineResult.event(): TimeLineEvent = (this as TimelineResult.Ok).event!!

	@Test
	fun `a scene placement shows its chapter, excerpt and cast with people first`() = runTest(mainTestDispatcher) {
		givenProject()
		sceneMetadataRepository.storeMetadata(SceneMetadata(confirmedReferences = setOf(WONDERLAND, ALICE)), sceneId = 4)
		val placed = timelineService.placeScene(4, null, null, lane = "Alice", milestone = false, timeline = TimelineDef.MAIN_ID).event()

		val component = newComponent(placed.id)
		context.resume()
		advanceUntilIdle()

		val state = component.state.value
		assertEquals(TimelineKind.SCENE, state.kind)
		val subject = assertIs<SubjectSummary.Scene>(state.subject)
		assertEquals("Chapter ID 2", subject.chapterPath)
		assertEquals("Content of scene id 4", subject.excerpt)
		assertEquals(listOf(ALICE, WONDERLAND), state.references.map { it.id })
		assertEquals("Scene ID 4", state.displayTitle)
		assertEquals(0, state.laneIndex)

		component.openSubject()
		assertEquals(listOf(4), shownScenes.map { it.id })
	}

	@Test
	fun `an event shows its references and edits them`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm", references = setOf(ALICE, 4))).event()

		val component = newComponent(event.id)
		context.resume()
		advanceUntilIdle()
		assertEquals(setOf(ALICE, 4), component.state.value.references.map { it.id }.toSet())

		component.beginEdit()
		component.addReference(catalogItem(WONDERLAND))
		component.removeReference(4)
		assertTrue(component.isEditingAndDirty())
		assertEquals(TimeLineEventError.NONE, component.saveEdit())
		advanceUntilIdle()

		assertEquals(setOf(ALICE, WONDERLAND), timeLineRepository.getTimelineEvent(event.id)?.references)
		assertEquals(setOf(ALICE, WONDERLAND), component.state.value.references.map { it.id }.toSet())
		assertFalse(component.state.value.isEditing)

		component.openReference(catalogItem(ALICE))
		advanceUntilIdle()
		assertEquals(listOf(ALICE), shownEntries.map { it.id })
	}

	@Test
	fun `saving an event stores its text, when, title, lane and milestone`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(content = "original", label = "Dawn")).event()

		val component = newComponent(event.id)
		context.resume()
		advanceUntilIdle()

		component.beginEdit()
		component.onEventTextChanged("updated content")
		component.onDateTextChanged("Dusk")
		component.onTitleChanged("Storm")
		component.onLaneChanged("Alice")
		component.onMilestoneChanged(true)
		assertEquals(TimeLineEventError.NONE, component.saveEdit())
		advanceUntilIdle()

		val stored = timeLineRepository.getTimelineEvent(event.id)!!
		assertEquals("updated content", stored.content)
		assertEquals("Dusk", stored.label)
		assertEquals("Storm", stored.title)
		assertEquals("Alice", stored.lane)
		assertTrue(stored.milestone)
		assertEquals(stored, component.state.value.event)
		assertFalse(component.state.value.isEditing)
	}

	@Test
	fun `a placement edits only its placement fields and when`() = runTest(mainTestDispatcher) {
		givenProject()
		val placed = timelineService.placeEntry(TEA_PARTY, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()

		val component = newComponent(placed.id)
		context.resume()
		advanceUntilIdle()
		assertIs<SubjectSummary.Entry>(component.state.value.subject)

		component.beginEdit()
		component.onLaneChanged("Hatter")
		component.onMilestoneChanged(true)
		component.onDateTextChanged("Six o'clock")
		assertEquals(TimeLineEventError.NONE, component.saveEdit())
		advanceUntilIdle()

		val stored = timeLineRepository.getTimelineEvent(placed.id)!!
		assertEquals("Hatter", stored.lane)
		assertTrue(stored.milestone)
		assertEquals("Six o'clock", stored.label)
		assertEquals(TimelineKind.ENTRY, stored.kind)
		assertEquals(TEA_PARTY, stored.subject)

		component.openSubject()
		assertEquals(listOf(TEA_PARTY), shownEntries.map { it.id })
	}

	@Test
	fun `a placement without its subject reports it missing`() = runTest(mainTestDispatcher) {
		givenProject()
		val orphan = timeLineRepository.createEvent(
			TimelineEventDraft(kind = TimelineKind.SCENE, subject = 999, cachedTitle = "Gone scene")
		)

		val component = newComponent(orphan.id)
		context.resume()
		advanceUntilIdle()

		assertEquals(SubjectSummary.Missing, component.state.value.subject)
		assertEquals("Gone scene", component.state.value.displayTitle)

		component.deleteEvent()
		assertEquals(emptyList(), timeLineRepository.currentEvents())
	}

	@Test
	fun `an event changed elsewhere refreshes the open view`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(content = "Event 0", label = "First date")).event()

		val component = newComponent(event.id)
		context.resume()
		advanceUntilIdle()
		assertEquals("Event 0", component.contentText.value)

		timelineService.updateEvent(event.copy(label = "server date", content = "server content"))
		advanceUntilIdle()

		assertEquals("server content", component.contentText.value)
		assertEquals("server date", component.dateText.value)
	}

	@Test
	fun `an event changed elsewhere replaces an untouched edit`() = runTest(mainTestDispatcher) {
		givenProject()
		// No label, which must not read as a dirty edit.
		val event = timelineService.createEvent(TimelineEventDraft(content = "Event 1")).event()

		val component = newComponent(event.id)
		context.resume()
		advanceUntilIdle()

		component.beginEdit()
		assertFalse(component.isEditingAndDirty())

		timelineService.updateEvent(event.copy(content = "server content"))
		advanceUntilIdle()

		assertTrue(component.state.value.isEditing)
		assertEquals("server content", component.contentText.value)
		assertFalse(component.isEditingAndDirty())
	}

	@Test
	fun `an event changed elsewhere while editing keeps the draft`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(content = "Event 0")).event()

		val component = newComponent(event.id)
		context.resume()
		advanceUntilIdle()

		component.beginEdit()
		component.onEventTextChanged("my draft")

		timelineService.updateEvent(event.copy(content = "server content"))
		advanceUntilIdle()

		assertEquals("server content", component.state.value.event?.content)
		assertEquals("my draft", component.contentText.value)

		component.discardEdit()
		assertEquals("server content", component.contentText.value)
	}

	@Test
	fun `on a dated timeline an edit stores the drafted start and end`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val placed = timelineService.placeScene(4, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()
		timelineService.switchToDated(TimelineDef.MAIN_ID, CalendarDef())

		val component = newComponent(event.id)
		context.resume()
		advanceUntilIdle()
		assertEquals(TimelineMode.DATED, component.state.value.mode)
		assertEquals(event.id, component.eventId)

		val start = StoryDate(mapOf("year" to 3L, "day" to 10L))
		val end = StoryDate(mapOf("year" to 3L, "day" to 12L))
		component.beginEdit()
		component.onStartChanged(start)
		component.onEndChanged(end)
		assertTrue(component.isEditingAndDirty())
		assertEquals(TimeLineEventError.NONE, component.saveEdit())

		val stored = timeLineRepository.getTimelineEvent(event.id)!!
		assertEquals(start, stored.start)
		assertEquals(end, stored.end)

		context.destroy()
		val placementContext = TestComponentContext.create()
		val placement = newComponent(placed.id, placementContext)
		placementContext.resume()
		advanceUntilIdle()

		placement.beginEdit()
		placement.onStartChanged(start)
		placement.onDateTextChanged("Night")
		assertEquals(TimeLineEventError.NONE, placement.saveEdit())

		val storedPlacement = timeLineRepository.getTimelineEvent(placed.id)!!
		assertEquals(start, storedPlacement.start)
		assertEquals("Night", storedPlacement.label)
		placementContext.destroy()
	}

	@Test
	fun `a dated timeline refuses to save an edit without a start`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		timelineService.switchToDated(TimelineDef.MAIN_ID, CalendarDef())

		val component = newComponent(event.id)
		context.resume()
		advanceUntilIdle()

		component.beginEdit()
		component.onStartChanged(null)

		assertEquals(TimeLineEventError.DATE_REQUIRED, component.saveEdit())
		assertEquals(StoryDate(mapOf("year" to 0L)), timeLineRepository.getTimelineEvent(event.id)!!.start)
	}

	@Test
	fun `renaming the placed scene refreshes the open view`() = runTest(mainTestDispatcher) {
		givenProject()
		val placed = timelineService.placeScene(4, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()

		val component = newComponent(placed.id)
		context.resume()
		advanceUntilIdle()
		assertEquals("Scene ID 4", component.state.value.displayTitle)

		sceneRepository.renameScene(sceneRepository.getSceneItemFromId(4)!!, "Down the Hole")
		advanceUntilIdle()

		assertEquals("Down the Hole", component.state.value.displayTitle)
		assertEquals("Down the Hole", assertIs<SubjectSummary.Scene>(component.state.value.subject).scene.name)
	}

	@Test
	fun `a change to the placed scene's cast refreshes the open view`() = runTest(mainTestDispatcher) {
		givenProject()
		val placed = timelineService.placeScene(4, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()

		val component = newComponent(placed.id)
		context.resume()
		advanceUntilIdle()
		assertEquals(emptyList(), component.state.value.references)

		sceneMetadataRepository.storeMetadata(SceneMetadata(confirmedReferences = setOf(ALICE)), sceneId = 4)
		advanceUntilIdle()

		assertEquals(listOf(ALICE), component.state.value.references.map { it.id })
	}

	@Test
	fun `editing the placed entry refreshes the open view`() = runTest(mainTestDispatcher) {
		givenProject()
		val placed = timelineService.placeEntry(TEA_PARTY, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()

		val component = newComponent(placed.id)
		context.resume()
		advanceUntilIdle()

		val def = encyclopediaRepository.findEntryDef(TEA_PARTY)!!
		encyclopediaRepository.updateEntry(
			oldEntryDef = def,
			name = def.name,
			text = "The March Hare spills the milk.",
			tags = emptySet(),
			excludeFromDictionary = false,
			images = emptyList(),
		)
		advanceUntilIdle()

		val subject = assertIs<SubjectSummary.Entry>(component.state.value.subject)
		assertEquals("The March Hare spills the milk.", subject.excerpt)
	}

	// region Editing

	@Test
	fun `saving an event stores its tags`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm", tags = setOf("weather"))).event()
		val component = opened(event.id)

		component.beginEdit()
		component.onTagsChanged(setOf("weather", "night"))
		assertTrue(component.isEditingAndDirty())
		assertEquals(TimeLineEventError.NONE, component.saveEdit())
		advanceUntilIdle()

		assertEquals(setOf("weather", "night"), timeLineRepository.getTimelineEvent(event.id)?.tags)
		assertEquals(setOf("weather", "night"), component.state.value.tags)
	}

	@Test
	fun `each edit tells the host to recheck whether it may close`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val component = opened(event.id)
		val before = shouldCloseUpdates

		component.beginEdit()
		component.onEventTextChanged("text")
		component.onDateTextChanged("Dusk")
		component.onTagsChanged(setOf("night"))
		component.onTitleChanged("Gale")
		component.onLaneChanged("Alice")
		component.onMilestoneChanged(true)
		component.onStartChanged(null)
		component.onEndChanged(null)
		component.addReference(catalogItem(ALICE))
		component.removeReference(ALICE)

		assertEquals(before + 10, shouldCloseUpdates)
	}

	@Test
	fun `an event cannot reference itself`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val component = opened(event.id)

		component.beginEdit()
		component.addReference(CatalogItem(CatalogKind.Event, event.id, "Storm"))

		assertEquals(emptySet(), component.state.value.referenceIds)
		assertFalse(component.isEditingAndDirty())
	}

	@Test
	fun `discarding an edit puts back the stored event`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(
			TimelineEventDraft(
				title = "Storm",
				content = "Thunder",
				label = "Dusk",
				lane = "Alice",
				tags = setOf("weather"),
				references = setOf(ALICE),
			)
		).event()
		val component = opened(event.id)

		component.beginEdit()
		component.onTitleChanged("Calm")
		component.onEventTextChanged("Quiet")
		component.onDateTextChanged("Dawn")
		component.onLaneChanged("Bob")
		component.onMilestoneChanged(true)
		component.onTagsChanged(setOf("sunny"))
		component.addReference(catalogItem(WONDERLAND))
		component.discardEdit()

		val state = component.state.value
		assertFalse(state.isEditing)
		assertEquals("Storm", state.title)
		assertEquals("Thunder", component.contentText.value)
		assertEquals("Dusk", component.dateText.value)
		assertEquals("Alice", state.lane)
		assertFalse(state.milestone)
		assertEquals(setOf("weather"), state.tags)
		assertEquals(listOf(ALICE), state.references.map { it.id })
		assertEquals(event, timeLineRepository.getTimelineEvent(event.id))
	}

	@Test
	fun `confirm discard asks only about a dirty edit`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val component = opened(event.id)

		component.beginEdit()
		component.confirmDiscard()
		assertFalse(component.state.value.isEditing)
		assertFalse(component.state.value.confirmDiscard)

		component.beginEdit()
		component.onTitleChanged("Calm")
		component.confirmDiscard()
		assertTrue(component.state.value.confirmDiscard)
		assertTrue(component.state.value.isEditing)

		component.cancelDiscard()
		assertFalse(component.state.value.confirmDiscard)
		assertEquals("Calm", component.state.value.title)

		component.confirmDiscard()
		component.discardEdit()
		assertFalse(component.state.value.confirmDiscard)
		assertFalse(component.state.value.isEditing)
		assertEquals("Storm", component.state.value.title)
	}

	@Test
	fun `confirm close asks only about a dirty edit`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val component = opened(event.id)

		component.beginEdit()
		component.onTitleChanged("Calm")
		component.confirmClose()
		assertTrue(component.state.value.confirmClose)
		assertEquals(0, closes)

		component.cancelClose()
		assertFalse(component.state.value.confirmClose)
		assertTrue(component.state.value.isEditing)

		component.closeEvent()
		assertEquals(1, closes)
		assertFalse(component.state.value.isEditing)
		assertEquals("Storm", component.state.value.title)

		component.beginEdit()
		component.confirmClose()
		assertEquals(2, closes)
		assertFalse(component.state.value.confirmClose)
	}

	@Test
	fun `back while editing leaves a clean edit and asks about a dirty one`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val component = opened(event.id)
		assertFalse(context.back())

		component.beginEdit()
		assertTrue(context.back())
		assertFalse(component.state.value.isEditing)

		component.beginEdit()
		component.onTitleChanged("Calm")
		assertTrue(context.back())
		assertTrue(component.state.value.confirmDiscard)
		assertTrue(component.state.value.isEditing)
	}

	@Test
	fun `an edit in progress survives process death`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm", content = "Thunder")).event()
		val component = opened(event.id)

		component.beginEdit()
		component.onTitleChanged("Calm")
		component.onEventTextChanged("Quiet")
		component.onDateTextChanged("Dawn")
		component.addReference(catalogItem(ALICE))

		val restoredContext = context.saveAndRecreate()
		val restored = newComponent(event.id, restoredContext)
		assertTrue(restored.isEditingAndDirty())
		restoredContext.resume()
		advanceUntilIdle()

		val state = restored.state.value
		assertTrue(state.isEditing)
		assertEquals("Calm", state.title)
		assertEquals("Quiet", restored.contentText.value)
		assertEquals("Dawn", restored.dateText.value)
		assertEquals(setOf(ALICE), state.referenceIds)
		assertTrue(restored.isEditingAndDirty())
	}

	// endregion

	// region Invalid saves

	@Test
	fun `a save the service refuses keeps editing and stores nothing`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val component = opened(event.id)

		component.beginEdit()
		component.addReference(CatalogItem(CatalogKind.Scene, 999, "Ghost"))
		assertEquals(TimeLineEventError.REFERENCE_NOT_FOUND, component.saveEdit())
		assertTrue(component.state.value.isEditing)

		component.removeReference(999)
		component.onTitleChanged("x".repeat(TimelineLimits.MAX_TITLE + 1))
		assertEquals(TimeLineEventError.TITLE_TOO_LONG, component.saveEdit())
		assertTrue(component.state.value.isEditing)
		assertEquals(event, timeLineRepository.getTimelineEvent(event.id))
	}

	@Test
	fun `a dated save with the end before the start is refused`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		timelineService.switchToDated(TimelineDef.MAIN_ID, CalendarDef())
		val component = opened(event.id)

		component.beginEdit()
		component.onStartChanged(StoryDate(mapOf("year" to 5L, "day" to 10L)))
		component.onEndChanged(StoryDate(mapOf("year" to 4L)))

		assertEquals(TimeLineEventError.END_BEFORE_START, component.saveEdit())
		assertTrue(component.state.value.isEditing)
		assertNull(timeLineRepository.getTimelineEvent(event.id)!!.end)
	}

	@Test
	fun `saving with no stored event reports it missing`() = runTest(mainTestDispatcher) {
		givenProject()
		val component = opened(4040)

		component.beginEdit()
		assertTrue(component.isEditingAndDirty())
		assertEquals(TimeLineEventError.EVENT_NOT_FOUND, component.saveEdit())
	}

	@Test
	fun `a placement's invalid lane is refused`() = runTest(mainTestDispatcher) {
		givenProject()
		val placed = timelineService.placeScene(4, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()
		val component = opened(placed.id)

		component.beginEdit()
		component.onLaneChanged("x".repeat(TimelineLimits.MAX_LANE + 1))

		assertEquals(TimeLineEventError.LANE_INVALID, component.saveEdit())
		assertTrue(component.state.value.isEditing)
	}

	// endregion

	// region Placements

	@Test
	fun `a scene placement edits its placement fields and leaves the scene alone`() = runTest(mainTestDispatcher) {
		givenProject()
		val placed = timelineService.placeScene(4, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()
		val component = opened(placed.id)

		component.beginEdit()
		component.onTitleChanged("Not a placement field")
		component.onEventTextChanged("Nor this")
		assertFalse(component.isEditingAndDirty())

		component.onLaneChanged("Rabbit")
		component.onMilestoneChanged(true)
		component.onDateTextChanged("Noon")
		assertTrue(component.isEditingAndDirty())
		assertEquals(TimeLineEventError.NONE, component.saveEdit())
		advanceUntilIdle()

		val stored = timeLineRepository.getTimelineEvent(placed.id)!!
		assertEquals("Rabbit", stored.lane)
		assertTrue(stored.milestone)
		assertEquals("Noon", stored.label)
		assertNull(stored.title)
		assertEquals("", stored.content)
		assertEquals("Scene ID 4", sceneRepository.getSceneItemFromId(4)?.name)
		assertEquals("Scene ID 4", assertIs<SubjectSummary.Scene>(component.state.value.subject).scene.name)
		assertEquals(listOf("Rabbit"), component.state.value.lanes)
		assertEquals(0, component.state.value.laneIndex)
	}

	@Test
	fun `an entry placement on a dated timeline stores its drafted dates`() = runTest(mainTestDispatcher) {
		givenProject()
		val placed = timelineService.placeEntry(TEA_PARTY, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()
		timelineService.switchToDated(TimelineDef.MAIN_ID, CalendarDef())
		val component = opened(placed.id)

		val start = StoryDate(mapOf("year" to 2L, "day" to 3L))
		val end = StoryDate(mapOf("year" to 2L, "day" to 5L))
		component.beginEdit()
		component.onStartChanged(start)
		component.onEndChanged(end)
		assertEquals(TimeLineEventError.NONE, component.saveEdit())
		advanceUntilIdle()

		val stored = timeLineRepository.getTimelineEvent(placed.id)!!
		assertEquals(start, stored.start)
		assertEquals(end, stored.end)
		assertEquals(start, component.state.value.start)
		assertEquals("Tea Party", encyclopediaRepository.findEntryDef(TEA_PARTY)?.name)
	}

	@Test
	fun `a placed entry shows its primary image`() = runTest(mainTestDispatcher) {
		givenProject()
		val image = ImageDef(7, "rabbit", "png")
		every { imagesService.findImage(7) } returns image
		every { imagesService.imagePath(image) } returns HPath("/images/7.png", "7.png", true)
		every { imagesService.cacheVersion(image) } returns "v1"
		encyclopediaRepository.addPrimaryImage(encyclopediaRepository.findEntryDef(TEA_PARTY)!!, 7)
		val placed = timelineService.placeEntry(TEA_PARTY, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()

		val component = opened(placed.id)

		val shown = assertNotNull(component.state.value.subjectImage)
		assertEquals("rabbit", shown.name)
		assertEquals("/images/7.png", shown.path)
		assertEquals("v1", shown.version)
	}

	// endregion

	// region Opening

	@Test
	fun `opening a reference shows a live scene or entry, and anything else does nothing`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm", references = setOf(4, ALICE))).event()
		sceneRepository.archiveScene(sceneRepository.getSceneItemFromId(7)!!)
		val component = opened(event.id)

		component.openReference(catalogItem(4))
		component.openReference(catalogItem(ALICE))
		component.openReference(CatalogItem(CatalogKind.Scene, 2, "Chapter ID 2"))
		component.openReference(CatalogItem(CatalogKind.Scene, 7, "Scene ID 7"))
		component.openReference(CatalogItem(CatalogKind.Scene, 999, "Ghost"))
		component.openReference(CatalogItem(CatalogKind.Entry, 998, "Ghost"))
		component.openReference(CatalogItem(CatalogKind.Note, 1, "A note"))
		advanceUntilIdle()

		assertEquals(listOf(4), shownScenes.map { it.id })
		assertEquals(listOf(ALICE), shownEntries.map { it.id })
	}

	@Test
	fun `opening the subject of an event, a missing or an archived placement does nothing`() =
		runTest(mainTestDispatcher) {
			givenProject()
			val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
			val placed = timelineService.placeScene(4, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()
			val orphan = timeLineRepository.createEvent(TimelineEventDraft(kind = TimelineKind.ENTRY, subject = 999))
			sceneRepository.archiveScene(sceneRepository.getSceneItemFromId(4)!!)

			for (id in listOf(event.id, placed.id, orphan.id)) {
				val componentContext = TestComponentContext.create()
				val component = newComponent(id, componentContext)
				componentContext.resume()
				advanceUntilIdle()
				component.openSubject()
				componentContext.destroy()
			}

			assertEquals(emptyList(), shownScenes)
			assertEquals(emptyList(), shownEntries)
		}

	// endregion

	// region Delete

	@Test
	fun `deleting an event asks first, removes it and closes the view`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val component = opened(event.id)

		component.startDeleteEvent()
		assertTrue(component.state.value.confirmDelete)
		component.endDeleteEvent()
		assertFalse(component.state.value.confirmDelete)

		component.startDeleteEvent()
		component.deleteEvent()
		advanceUntilIdle()

		assertEquals(emptyList(), timeLineRepository.currentEvents())
		assertFalse(component.state.value.confirmDelete)
		assertEquals(1, closes)
	}

	@Test
	fun `deleting a placement leaves its scene or entry alone`() = runTest(mainTestDispatcher) {
		givenProject()
		val scenePlacement = timelineService.placeScene(4, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()
		val entryPlacement = timelineService.placeEntry(TEA_PARTY, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()

		for (id in listOf(scenePlacement.id, entryPlacement.id)) {
			val componentContext = TestComponentContext.create()
			val component = newComponent(id, componentContext)
			componentContext.resume()
			advanceUntilIdle()
			component.deleteEvent()
			componentContext.destroy()
		}

		assertEquals(emptyList(), timeLineRepository.currentEvents())
		assertEquals("Scene ID 4", sceneRepository.getSceneItemFromId(4)?.name)
		assertEquals("Content of scene id 4", sceneRepository.loadSceneMarkdownRaw(sceneRepository.getSceneItemFromId(4)!!))
		assertEquals("Tea Party", encyclopediaRepository.findEntryDef(TEA_PARTY)?.name)
		assertEquals(2, closes)
	}

	@Test
	fun `deleting an event that is already gone closes the view`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val component = opened(event.id)
		timelineService.deleteEvent(event.id)
		advanceUntilIdle()
		assertNull(component.state.value.event)

		component.startDeleteEvent()
		component.deleteEvent()

		assertFalse(component.state.value.confirmDelete)
		assertEquals(1, closes)
	}

	@Test
	fun `the move and delete menu is offered while the view is shown`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val component = opened(event.id)

		val (move, delete) = component.state.value.menuItems.toList()
		delete.action(delete.id)
		assertTrue(component.state.value.confirmDelete)
		move.action(move.id)
		assertTrue(component.state.value.confirmMove)

		context.stop()
		assertEquals(emptySet(), component.state.value.menuItems)
	}

	// endregion

	// region Tags and lanes

	@Test
	fun `removing a tag outside an edit stores it at once`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm", tags = setOf("weather", "night"))).event()
		val component = opened(event.id)

		component.removeTag("weather")
		component.removeTag("unknown")
		assertEquals(setOf("night"), timeLineRepository.getTimelineEvent(event.id)?.tags)
		assertEquals(setOf("night"), component.state.value.tags)

		component.beginEdit()
		component.removeTag("night")
		assertEquals(setOf("night"), timeLineRepository.getTimelineEvent(event.id)?.tags)

		component.showGlobalSearchForTag("night")
		assertEquals(listOf("night"), searchedTags)
	}

	@Test
	fun `lane suggestions come from the lanes in use`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm", lane = "Alice")).event()
		timelineService.createEvent(TimelineEventDraft(title = "Tea", lane = "Malice"))
		timelineService.createEvent(TimelineEventDraft(title = "Race", lane = "Dodo"))
		val component = opened(event.id)

		assertEquals(listOf("Alice", "Malice"), component.suggestLanes("ali"))
		assertEquals(listOf("Malice"), component.suggestLanes("alice"))
	}

	// endregion

	// region Subject refresh

	@Test
	fun `moving the placed scene out of its chapter refreshes the open view`() = runTest(mainTestDispatcher) {
		givenProject()
		val placed = timelineService.placeScene(4, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()
		val component = opened(placed.id)
		assertEquals("Chapter ID 2", assertIs<SubjectSummary.Scene>(component.state.value.subject).chapterPath)

		sceneRepository.moveScene(
			MoveRequest(
				id = 4,
				toPosition = InsertPosition(NodeCoordinates(globalIndex = 1, parentIndex = 0, childLocalIndex = 0), before = false),
			)
		)
		advanceUntilIdle()

		assertEquals("", assertIs<SubjectSummary.Scene>(component.state.value.subject).chapterPath)
	}

	@Test
	fun `archiving the placed scene shows it archived`() = runTest(mainTestDispatcher) {
		givenProject()
		val placed = timelineService.placeScene(4, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()
		val component = opened(placed.id)

		sceneRepository.archiveScene(sceneRepository.getSceneItemFromId(4)!!)
		advanceUntilIdle()

		assertEquals(4, assertIs<SubjectSummary.Archived>(component.state.value.subject).scene.id)
		assertEquals("Scene ID 4", component.state.value.displayTitle)
	}

	@Test
	fun `deleting the placed scene shows it missing`() = runTest(mainTestDispatcher) {
		givenProject()
		val placed = timelineService.placeScene(4, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()
		val component = opened(placed.id)

		sceneRepository.deleteScene(sceneRepository.getSceneItemFromId(4)!!)
		advanceUntilIdle()

		assertEquals(SubjectSummary.Missing, component.state.value.subject)
		assertEquals("Scene ID 4", component.state.value.displayTitle)
	}

	@Test
	fun `deleting the placed entry shows it missing`() = runTest(mainTestDispatcher) {
		givenProject()
		val placed = timelineService.placeEntry(TEA_PARTY, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()
		val component = opened(placed.id)

		encyclopediaRepository.deleteEntry(encyclopediaRepository.findEntryDef(TEA_PARTY)!!)
		advanceUntilIdle()

		assertEquals(SubjectSummary.Missing, component.state.value.subject)
		assertEquals("Tea Party", component.state.value.displayTitle)
	}

	@Test
	fun `a change to the placed entry while the view first shows it reaches the view`() = runTest(mainTestDispatcher) {
		givenProject()
		val image = ImageDef(7, "rabbit", "png")
		var edited = false
		every { imagesService.findImage(7) } answers {
			if (!edited) {
				edited = true
				launch {
					val def = encyclopediaRepository.findEntryDef(TEA_PARTY)!!
					encyclopediaRepository.updateEntry(
						oldEntryDef = def,
						name = def.name,
						text = "The March Hare spills the milk.",
						tags = emptySet(),
						excludeFromDictionary = false,
						images = listOf(7),
					)
				}
			}
			image
		}
		every { imagesService.imagePath(image) } returns HPath("/images/7.png", "7.png", true)
		encyclopediaRepository.addPrimaryImage(encyclopediaRepository.findEntryDef(TEA_PARTY)!!, 7)
		val placed = timelineService.placeEntry(TEA_PARTY, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()

		val component = opened(placed.id)

		assertTrue(edited)
		val subject = assertIs<SubjectSummary.Entry>(component.state.value.subject)
		assertEquals("The March Hare spills the milk.", subject.excerpt)
	}

	@Test
	fun `changes to other scenes and entries leave the subject alone`() = runTest(mainTestDispatcher) {
		givenProject()
		val placed = timelineService.placeScene(4, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()
		val component = opened(placed.id)
		val before = component.state.value.subject

		sceneRepository.renameScene(sceneRepository.getSceneItemFromId(6)!!, "Elsewhere")
		sceneMetadataRepository.storeMetadata(SceneMetadata(confirmedReferences = setOf(ALICE)), sceneId = 5)
		val alice = encyclopediaRepository.findEntryDef(ALICE)!!
		encyclopediaRepository.updateEntry(
			alice,
			name = alice.name,
			text = "Older now.",
			tags = emptySet(),
			excludeFromDictionary = false,
			images = emptyList(),
		)
		advanceUntilIdle()

		assertTrue(before === component.state.value.subject)
	}

	// endregion

	// region Timelines

	private suspend fun gregorianTimeline(name: String = "Before"): TimelineDef = (timelineService.createTimeline(
		name,
		TimelineMode.DATED,
		CalendarDef(CalendarPreset.GREGORIAN),
	) as TimelineDefResult.Ok).def

	private fun gregorian(vararg rungs: Pair<String, Long>) = StoryDate(linkedMapOf(*rungs))

	@Test
	fun `an event on another timeline follows that timeline's mode, calendar and lanes`() = runTest(mainTestDispatcher) {
		givenProject()
		val before = gregorianTimeline()
		timelineService.updateDefinition(before.id) { it.copy(laneOrder = listOf("Hayes", "Ward")) }
		timelineService.createEvent(TimelineEventDraft(title = "On main", lane = "Pike"))
		val loan = timelineService.createEvent(
			TimelineEventDraft(title = "Loan", lane = "Ward", start = gregorian("year" to 1919L), timeline = before.id)
		).event()

		val state = opened(loan.id).state.value

		assertEquals(loan, state.event)
		assertEquals(before.id, state.timeline?.id)
		assertEquals(TimelineMode.DATED, state.mode)
		assertEquals(CalendarDef(CalendarPreset.GREGORIAN), state.calendar)
		assertEquals(listOf("Hayes", "Ward"), state.lanes)
		assertEquals(1, state.laneIndex)
		assertEquals(listOf(TimelineDef.MAIN_ID), state.moveTargets.map { it.id })
	}

	@Test
	fun `a straggler shows as manual with no timeline and can still be edited`() = runTest(mainTestDispatcher) {
		givenProject()
		timelineService.switchToDated(TimelineDef.MAIN_ID, CalendarDef())
		val stray = timeLineRepository.createEvent(TimelineEventDraft(title = "Stray", timeline = "gone0001"))
		val component = opened(stray.id)

		assertEquals(stray, component.state.value.event)
		assertNull(component.state.value.timeline)
		assertEquals(TimelineMode.MANUAL, component.state.value.mode)
		assertEquals(listOf(TimelineDef.MAIN_ID), component.state.value.moveTargets.map { it.id })

		component.beginEdit()
		component.onTitleChanged("Found")
		assertEquals(TimeLineEventError.NONE, component.saveEdit())
		assertEquals("Found", timeLineRepository.getTimelineEvent(stray.id)?.title)
	}

	@Test
	fun `a placement lists the other timelines its subject is on, and opens one`() = runTest(mainTestDispatcher) {
		givenProject()
		val before = gregorianTimeline()
		val scratch = (timelineService.createTimeline("Scratch") as TimelineDefResult.Ok).def
		val onMain = timelineService.placeScene(4, null, null, lane = null, milestone = false, timeline = TimelineDef.MAIN_ID).event()
		val onScratch = timelineService.placeScene(4, null, null, lane = null, milestone = false, timeline = scratch.id).event()
		val onBefore = timelineService.placeScene(
			4, gregorian("year" to 1923L), null, lane = null, milestone = false, timeline = before.id
		).event()
		timelineService.placeScene(5, null, null, lane = null, milestone = false, timeline = before.id)
		val component = opened(onMain.id)

		assertEquals(
			listOf(
				ViewTimeLineEvent.OtherPlacement(before.id, "Before", onBefore.id),
				ViewTimeLineEvent.OtherPlacement(scratch.id, "Scratch", onScratch.id),
			),
			component.state.value.alsoOn,
		)

		component.showPlacement(component.state.value.alsoOn.first())
		assertEquals(listOf(before.id to onBefore.id), shownOn)

		timelineService.deleteTimeline(scratch.id)
		advanceUntilIdle()
		assertEquals(listOf(before.id), component.state.value.alsoOn.map { it.timelineId })
	}

	@Test
	fun `a plain event is on no other timeline`() = runTest(mainTestDispatcher) {
		givenProject()
		gregorianTimeline()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()

		assertEquals(emptyList(), opened(event.id).state.value.alsoOn)
	}

	@Test
	fun `moving to a dated timeline asks for a date the old one does not give, then moves`() = runTest(mainTestDispatcher) {
		givenProject()
		timelineService.switchToDated(TimelineDef.MAIN_ID, CalendarDef(coarsestUnit = "hour"))
		val before = gregorianTimeline()
		val letter = timelineService.createEvent(
			TimelineEventDraft(title = "Letter", start = StoryDate(linkedMapOf("hour" to 22L)))
		).event()
		val component = opened(letter.id)
		component.startMove()
		assertTrue(component.state.value.confirmMove)

		assertEquals(TimeLineEventError.DATE_INVALID, component.moveToTimeline(before.id))
		assertTrue(component.state.value.confirmMove)
		assertEquals(TimelineDef.MAIN_ID, timeLineRepository.getTimelineEvent(letter.id)?.timelineId)

		val start = gregorian("year" to 1923L, "month" to 11L, "day" to 11L)
		assertEquals(TimeLineEventError.NONE, component.moveToTimeline(before.id, start))
		advanceUntilIdle()

		val moved = timeLineRepository.getTimelineEvent(letter.id)!!
		assertEquals(before.id, moved.timelineId)
		assertEquals(start, moved.start)
		assertFalse(component.state.value.confirmMove)
		assertEquals(before.id, component.state.value.timeline?.id)
		assertEquals(CalendarDef(CalendarPreset.GREGORIAN), component.state.value.calendar)
		assertEquals(listOf(TimelineDef.MAIN_ID), component.state.value.moveTargets.map { it.id })
	}

	@Test
	fun `a cancelled move changes nothing`() = runTest(mainTestDispatcher) {
		givenProject()
		gregorianTimeline()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val component = opened(event.id)

		component.startMove()
		component.cancelMove()

		assertFalse(component.state.value.confirmMove)
		assertEquals(TimelineDef.MAIN_ID, timeLineRepository.getTimelineEvent(event.id)?.timelineId)
	}

	@Test
	fun `a move from the menu mid-edit asks to discard a changed draft first`() = runTest(mainTestDispatcher) {
		givenProject()
		gregorianTimeline()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val component = opened(event.id)

		component.beginEdit()
		component.onTitleChanged("Squall")
		component.startMove()

		assertFalse(component.state.value.confirmMove)
		assertTrue(component.state.value.confirmDiscard)
		assertEquals("Squall", component.state.value.title)

		component.discardEdit()

		assertTrue(component.state.value.confirmMove)
		assertEquals("Storm", component.state.value.title)
	}

	@Test
	fun `keeping the draft at the discard prompt drops the menu move`() = runTest(mainTestDispatcher) {
		givenProject()
		gregorianTimeline()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val component = opened(event.id)

		component.beginEdit()
		component.onTitleChanged("Squall")
		component.startMove()
		component.cancelDiscard()
		component.saveEdit()
		advanceUntilIdle()
		component.beginEdit()
		component.discardEdit()

		assertFalse(component.state.value.confirmMove)
	}

	@Test
	fun `a move from the menu mid-edit drops an unchanged draft`() = runTest(mainTestDispatcher) {
		givenProject()
		gregorianTimeline()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val component = opened(event.id)

		component.beginEdit()
		component.startMove()

		assertTrue(component.state.value.confirmMove)
		assertFalse(component.state.value.isEditing)
	}

	// endregion

	@Test
	fun `Mod+W on a clean event closes it`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		opened(event.id)

		assertTrue(registry.dispatch(KeyChord.mod(ChordKey.W)))

		assertEquals(1, closes)
	}

	@Test
	fun `Mod+W on a dirty event edit asks before closing`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm", content = "orig")).event()
		val component = opened(event.id)
		component.beginEdit()
		component.onEventTextChanged("dirty")

		assertTrue(registry.dispatch(KeyChord.mod(ChordKey.W)))

		assertTrue(component.state.value.confirmClose)
		assertEquals(0, closes)
	}

	@Test
	fun `Mod+W is not live once the event stops`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		opened(event.id)

		context.stop()

		assertFalse(registry.isLive(HammerActions.ItemClose.id))
	}

	// --- inserting images ----------------------------------------------------

	@Test
	fun `a picked image waits in the state until it is inserted`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val comp = opened(event.id)
		comp.beginEdit()
		comp.pickImageForInsert(caret)
		advanceUntilIdle()

		pickRequests.deliver(ImagePickTarget.EventImage(event.id), 3)
		advanceUntilIdle()
		assertEquals(PendingImageInsert(cat, caret), comp.state.value.pendingImageInsert)

		comp.consumePendingImageInsert()
		assertNull(comp.state.value.pendingImageInsert)
	}

	@Test
	fun `a second request while picking opens no second pick`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val comp = opened(event.id)
		val requested = mutableListOf<ImagePickTarget>()
		backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { pickRequests.requests.collect { requested += it } }
		comp.beginEdit()

		comp.pickImageForInsert(caret)
		comp.pickImageForInsert(caret)
		advanceUntilIdle()

		assertEquals(listOf<ImagePickTarget>(ImagePickTarget.EventImage(event.id)), requested)
	}

	@Test
	fun `an image can be picked again after a cancelled pick`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val comp = opened(event.id)
		comp.beginEdit()
		comp.pickImageForInsert(caret)
		advanceUntilIdle()
		pickRequests.deliver(ImagePickTarget.EventImage(event.id), null)
		advanceUntilIdle()
		assertNull(comp.state.value.pendingImageInsert)

		comp.pickImageForInsert(caret)
		advanceUntilIdle()
		pickRequests.deliver(ImagePickTarget.EventImage(event.id), 3)
		advanceUntilIdle()

		assertEquals(PendingImageInsert(cat, caret), comp.state.value.pendingImageInsert)
	}

	@Test
	fun `an image pick survives process death`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val comp = opened(event.id)
		comp.beginEdit()
		comp.pickImageForInsert(caret)
		advanceUntilIdle()

		val restoredContext = context.saveAndRecreate()
		context.destroy()
		val restored = newComponent(event.id, restoredContext)
		restoredContext.resume()
		advanceUntilIdle()
		pickRequests.deliver(ImagePickTarget.EventImage(event.id), 3)
		advanceUntilIdle()

		assertEquals(PendingImageInsert(cat, caret), restored.state.value.pendingImageInsert)
	}

	@Test
	fun `a picked image not yet inserted survives process death`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val comp = opened(event.id)
		comp.beginEdit()
		comp.pickImageForInsert(caret)
		advanceUntilIdle()
		pickRequests.deliver(ImagePickTarget.EventImage(event.id), 3)
		advanceUntilIdle()

		val restoredContext = context.saveAndRecreate()
		context.destroy()
		val restored = newComponent(event.id, restoredContext)
		restoredContext.resume()
		advanceUntilIdle()

		assertEquals(PendingImageInsert(cat, caret), restored.state.value.pendingImageInsert)
	}

	@Test
	fun `an image picked after the edit ended is not left for the next edit`() = runTest(mainTestDispatcher) {
		givenProject()
		val event = timelineService.createEvent(TimelineEventDraft(title = "Storm")).event()
		val comp = opened(event.id)
		comp.beginEdit()
		comp.pickImageForInsert(caret)
		advanceUntilIdle()
		comp.discardEdit()
		pickRequests.deliver(ImagePickTarget.EventImage(event.id), 3)
		advanceUntilIdle()

		comp.beginEdit()

		assertNull(comp.state.value.pendingImageInsert)
	}
}
