package repositories.timeline

import PROJECT_EMPTY_NAME
import app.cash.turbine.test
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.readToml
import com.darkrockstudios.apps.hammer.base.timeline.StoryDate
import com.darkrockstudios.apps.hammer.base.timeline.TimelineDef
import com.darkrockstudios.apps.hammer.base.timeline.TimelineKind
import com.darkrockstudios.apps.hammer.base.timeline.TimelineEntityRules
import com.darkrockstudios.apps.hammer.base.timeline.TimelineLimits
import com.darkrockstudios.apps.hammer.base.timeline.TimelineRuleProblem
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.*
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineRepository.Companion.MAX_TAG_SIZE
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import createProject
import getProjectDef
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import net.peanuuutz.tomlkt.Toml
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import utils.BaseTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TimeLineRepositoryTest : BaseTest() {

	lateinit var ffs: FakeFileSystem
	lateinit var toml: Toml
	lateinit var syncJournal: SyncJournal
	lateinit var datasource: TimeLineDatasource

	@BeforeEach
	override fun setup() {
		super.setup()

		ffs = FakeFileSystem()
		toml = createTomlSerializer()
		syncJournal = mockk()
		datasource = TimeLineDatasource(ffs, toml)

		val testModule = module {
			single { syncJournal }
		}
		setupKoin(testModule)
	}

	private fun setupTimelne(
		projDef: ProjectDef = getProjectDef(PROJECT_EMPTY_NAME),
		events: List<TimeLineEvent> = fakeEvents()
	) {
		val dir = TimeLineDatasource.getTimelineDir(projDef).toOkioPath()
		ffs.createDirectories(dir)

		val timeline = TimeLineContainer(
			events = events
		)
		val text = toml.encodeToString(timeline)

		println(text)

		val file = TimeLineDatasource.getTimelineFilePath(projDef).toOkioPath()
		ffs.write(file) {
			writeUtf8(text)
		}
	}

	@Test
	fun `Get Timeline Dir creates Dir`() = runTest {
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val idRepo = mockk<IdAllocator>()

		val repo = TimeLineRepository(
			projectDef = projDef,
			idAllocator = idRepo,
			datasource = datasource,
		).initialize()

		advanceUntilIdle()

		val timelineDir = TimeLineDatasource.getTimelineDir(projDef).toOkioPath()
		assertTrue("Timeline dir was not created") { ffs.exists(timelineDir) }
	}

	@Test
	fun `Get timeline when none exists`() = runTest {
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val idRepo = mockk<IdAllocator>()

		val repo = TimeLineRepository(
			projectDef = projDef,
			idAllocator = idRepo,
			datasource = datasource,
		).initialize()

		val timeline = repo.loadTimeline()
		assertTrue("Events should have been empty") { timeline.events.isEmpty() }
	}

	@Test
	fun `Collect initial timeline`() = runTest {
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		setupTimelne(projDef)

		val idRepo = mockk<IdAllocator>()
		val repo = TimeLineRepository(
			projectDef = projDef,
			idAllocator = idRepo,
			datasource = datasource,
		).initialize()

		var collectedTimeline: TimeLineContainer? = null
		repo.timelineFlow.take(1).collect { timeline ->
			collectedTimeline = timeline
		}

		advanceUntilIdle()

		assertNotNull(collectedTimeline, "Did not get initial timeline")

		collectedTimeline?.let {
			assertEquals(fakeEvents(), it.events, "Loaded events did not match what was on disk")
		}
	}

	private fun TestScope.openTimeline(
		projDef: ProjectDef,
		datasource: TimeLineDatasource = this@TimeLineRepositoryTest.datasource,
	): TimeLineRepository {
		val repo = TimeLineRepository(projDef, mockk<IdAllocator>(), datasource).initialize()
		advanceUntilIdle()
		assertNotNull(repo.timelineFlow.replayCache.firstOrNull(), "Timeline was not loaded")
		return repo
	}

	@Test
	fun `Closing does not throw when the timeline can't be written`() = runTest {
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		setupTimelne(projDef)
		val unwritable = object : ForwardingFileSystem(ffs) {
			override fun atomicMove(source: Path, target: Path) = throw IOException("Disk full")
		}
		val repo = openTimeline(projDef, TimeLineDatasource(unwritable, toml))

		repo.onScopeClose(mockk())
	}

	@Test
	fun `Closing leaves an unreadable timeline file as it was`() = runTest {
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		setupTimelne(projDef)
		val file = TimeLineDatasource.getTimelineFilePath(projDef).toOkioPath()
		val damaged = ffs.read(file) { readUtf8() } + "\n[[events"
		ffs.write(file) { writeUtf8(damaged) }

		openTimeline(projDef).onScopeClose(mockk())

		assertEquals(damaged, ffs.read(file) { readUtf8() })
	}

	@Test
	fun `Closing does not recreate a deleted project`() = runTest {
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		setupTimelne(projDef)
		val repo = openTimeline(projDef)
		val projectDir = projDef.path.toOkioPath()
		ffs.deleteRecursively(projectDir)

		repo.onScopeClose(mockk())

		assertFalse(ffs.exists(projectDir))
	}

	@Test
	fun `Update timeline with new event`() = runTest {
		every { syncJournal.recordsChanges() } returns false

		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val oldEvents = fakeEvents()
		setupTimelne(projDef, oldEvents)

		val idRepo = mockk<IdAllocator>()
		val repo = TimeLineRepository(
			projectDef = projDef,
			idAllocator = idRepo,
			datasource = datasource,
		).initialize()

		var collectedTimeline: TimeLineContainer? = null
		val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
			repo.timelineFlow.take(2).collect { timeline ->
				collectedTimeline = timeline
			}
		}

		val content = "content"
		val date = "date"
		val id = 99
		val madeEvent = repo.createEvent(
			id = id,
			content = content,
			label = date
		)

		advanceUntilIdle()

		collectJob.join()

		assertNotNull(collectedTimeline, "collectedTimeline was not set")

		collectedTimeline?.let {
			assertEquals(oldEvents.size + 1, it.events.size, "Updated events wrong size")
			assertEquals(madeEvent, it.events.last(), "Last even was not correct")
		}

		// Check the filesystem
		val filePath = TimeLineDatasource.getTimelineFilePath(projDef).toOkioPath()
		Assertions.assertTrue(ffs.exists(filePath))

		val loadedContainer: TimeLineContainer = ffs.readToml(filePath, toml)
		assertEquals(
			collectedTimeline!!.events.size,
			loadedContainer.events.size,
			"Updated events wrong size"
		)
		assertEquals(madeEvent, loadedContainer.events.last())
	}

	@Test
	fun `Update timeline with updated event`() = runTest {
		every { syncJournal.recordsChanges() } returns false

		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val oldEvents = fakeEvents()
		setupTimelne(projDef, oldEvents)

		val repo = TimeLineRepository(
			projectDef = projDef,
			idAllocator = mockk(),
			datasource = datasource,
		).initialize()

		var collectedTimeline: TimeLineContainer? = null
		val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
			repo.timelineFlow.take(2).collect { timeline ->
				collectedTimeline = timeline
			}
		}

		val updatedEvent = oldEvents[2].copy(
			label = "Updated Name",
			content = "Updated Content",
		)

		val updated = repo.updateEvent(event = updatedEvent)
		assertTrue("Event was not updated") { updated }

		advanceUntilIdle()

		collectJob.join()

		assertNotNull(collectedTimeline, "collectedTimeline was not set")

		// Check the memory cache
		collectedTimeline?.let {
			assertEquals(oldEvents.size, it.events.size, "Updated events wrong size")
			assertEquals(
				updatedEvent,
				it.events.find { it.id == updatedEvent.id },
				"Updated even was not correct"
			)
		}

		// Check the filesystem
		val filePath = TimeLineDatasource.getTimelineFilePath(projDef).toOkioPath()
		Assertions.assertTrue(ffs.exists(filePath))

		val loadedContainer: TimeLineContainer = ffs.readToml(filePath, toml)
		assertEquals(updatedEvent, loadedContainer.events.find { it.id == updatedEvent.id })
	}

	@Test
	fun `Create event with tags persists cleaned tags`() = runTest {
		every { syncJournal.recordsChanges() } returns false

		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		setupTimelne(projDef, emptyList())

		val idRepo = mockk<IdAllocator>()
		coEvery { idRepo.claimNextId() } returns 42

		val repo = TimeLineRepository(
			projectDef = projDef,
			idAllocator = idRepo,
			datasource = datasource,
		).initialize()

		val created = repo.createEvent(
			content = "An event",
			label = "Year 1",
			tags = setOf("  alpha  ", "#beta", "alpha", "with space", ""),
		)

		assertEquals(setOf("alpha", "beta"), created.tags)

		advanceUntilIdle()

		val filePath = TimeLineDatasource.getTimelineFilePath(projDef).toOkioPath()
		val loaded: TimeLineContainer = ffs.readToml(filePath, toml)
		assertEquals(setOf("alpha", "beta"), loaded.events.find { it.id == 42 }?.tags)
	}

	@Test
	fun `Update event with tags persists cleaned tags`() = runTest {
		every { syncJournal.recordsChanges() } returns false

		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val oldEvents = fakeEvents()
		setupTimelne(projDef, oldEvents)

		val repo = TimeLineRepository(
			projectDef = projDef,
			idAllocator = mockk(),
			datasource = datasource,
		).initialize()

		val updatedEvent = oldEvents[2].copy(
			tags = setOf("  alpha  ", "#beta", "with space"),
		)
		assertTrue("Event was not updated") { repo.updateEvent(event = updatedEvent) }

		advanceUntilIdle()

		val filePath = TimeLineDatasource.getTimelineFilePath(projDef).toOkioPath()
		val loaded: TimeLineContainer = ffs.readToml(filePath, toml)
		assertEquals(setOf("alpha", "beta"), loaded.events.find { it.id == updatedEvent.id }?.tags)
	}

	@Test
	fun `Validate tags rejects tag exceeding MAX_TAG_SIZE`() {
		val repo = TimeLineRepository(
			projectDef = getProjectDef(PROJECT_EMPTY_NAME),
			idAllocator = mockk(),
			datasource = datasource,
		)

		assertEquals(
			TimeLineEventError.TAG_TOO_LONG,
			repo.validateTags(setOf("x".repeat(MAX_TAG_SIZE + 1))),
		)
		assertEquals(
			TimeLineEventError.NONE,
			repo.validateTags(setOf("x".repeat(MAX_TAG_SIZE))),
		)
	}

	@Test
	fun `eventContentChangedFlow emits on create update and delete`() = runTest {
		every { syncJournal.recordsChanges() } returns false
		coEvery { syncJournal.recordIdDeletion(any()) } returns Unit

		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		setupTimelne(projDef, fakeEvents())

		val idRepo = mockk<IdAllocator>()
		coEvery { idRepo.claimNextId() } returns 99

		val repo = TimeLineRepository(
			projectDef = projDef,
			idAllocator = idRepo,
			datasource = datasource,
		).initialize()
		advanceUntilIdle()

		repo.eventContentChangedFlow.test {
			val created = repo.createEvent(content = "c", label = null)
			awaitItem()

			repo.updateEvent(event = created.copy(content = "c2"))
			awaitItem()

			repo.deleteEvent(event = created)
			awaitItem()
		}
	}

	private fun referenceEvents() = listOf(
		TimeLineEvent(id = 20, order = 0, kind = TimelineKind.SCENE, subject = 4, lane = "Keep", cachedTitle = "Landfall"),
		TimeLineEvent(
			id = 21,
			order = 1,
			kind = TimelineKind.ENTRY,
			subject = 5,
			milestone = true,
			start = StoryDate(mapOf("year" to 97L)),
			end = StoryDate(mapOf("year" to 98L)),
		),
		TimeLineEvent(id = 22, order = 2, title = "Storm", content = "Wind", references = setOf(4, 9)),
		TimeLineEvent(id = 23, order = 3, title = "Unrelated", tags = setOf("x"), references = setOf(9)),
	)

	private fun TestScope.referenceRepo(projDef: ProjectDef): TimeLineRepository {
		setupTimelne(projDef, referenceEvents())
		val repo = TimeLineRepository(
			projectDef = projDef,
			idAllocator = mockk(),
			datasource = datasource,
		).initialize()
		advanceUntilIdle()
		return repo
	}

	private fun storedEvents(projDef: ProjectDef): Map<Int, TimeLineEvent> {
		val file = TimeLineDatasource.getTimelineFilePath(projDef).toOkioPath()
		return ffs.readToml<TimeLineContainer>(file, toml).events.associateBy { it.id }
	}

	@Test
	fun `findPlacement finds the placement of a subject and ignores references`() = runTest {
		createProject(ffs, PROJECT_EMPTY_NAME)
		val repo = referenceRepo(getProjectDef(PROJECT_EMPTY_NAME))

		assertEquals(20, repo.findPlacement(TimelineKind.SCENE, 4, TimelineDef.MAIN_ID)?.id)
		assertEquals(21, repo.findPlacement(TimelineKind.ENTRY, 5, TimelineDef.MAIN_ID)?.id)
		assertNull(repo.findPlacement(TimelineKind.SCENE, 9, TimelineDef.MAIN_ID))
		assertNull(repo.findPlacement(TimelineKind.ENTRY, 4, TimelineDef.MAIN_ID), "kind is part of the match")
	}

	private fun twoTimelineEvents() = listOf(
		TimeLineEvent(id = 20, order = 0, kind = TimelineKind.SCENE, subject = 4, cachedTitle = "Dinner"),
		TimeLineEvent(id = 30, order = 0, kind = TimelineKind.SCENE, subject = 4, cachedTitle = "Dinner", timeline = OTHER),
		TimeLineEvent(id = 21, order = 1, title = "Storm", references = setOf(4, 9)),
		TimeLineEvent(id = 31, order = 1, title = "Before", references = setOf(4), timeline = OTHER),
		TimeLineEvent(id = 32, order = 2, kind = TimelineKind.ENTRY, subject = 5, timeline = OTHER),
	)

	private fun TestScope.twoTimelineRepo(projDef: ProjectDef): TimeLineRepository {
		setupTimelne(projDef, twoTimelineEvents())
		val repo = TimeLineRepository(
			projectDef = projDef,
			idAllocator = mockk(),
			datasource = datasource,
		).initialize()
		advanceUntilIdle()
		return repo
	}

	@Test
	fun `findPlacement is scoped to one timeline`() = runTest {
		createProject(ffs, PROJECT_EMPTY_NAME)
		val repo = twoTimelineRepo(getProjectDef(PROJECT_EMPTY_NAME))

		assertEquals(20, repo.findPlacement(TimelineKind.SCENE, 4, TimelineDef.MAIN_ID)?.id)
		assertEquals(30, repo.findPlacement(TimelineKind.SCENE, 4, OTHER)?.id)
		assertEquals(32, repo.findPlacement(TimelineKind.ENTRY, 5, OTHER)?.id)
		assertNull(repo.findPlacement(TimelineKind.ENTRY, 5, TimelineDef.MAIN_ID))
		assertNull(repo.findPlacement(TimelineKind.SCENE, 4, "elsewhere"))
	}

	@Test
	fun `placementsOf lists a subject's placements on every timeline`() = runTest {
		createProject(ffs, PROJECT_EMPTY_NAME)
		val repo = twoTimelineRepo(getProjectDef(PROJECT_EMPTY_NAME))

		assertEquals(setOf(20, 30), repo.placementsOf(TimelineKind.SCENE, 4).mapTo(mutableSetOf()) { it.id })
		assertEquals(listOf(32), repo.placementsOf(TimelineKind.ENTRY, 5).map { it.id })
		assertEquals(emptyList(), repo.placementsOf(TimelineKind.ENTRY, 4))
		assertEquals(emptyList(), repo.placementsOf(TimelineKind.SCENE, 9), "a reference is not a placement")
	}

	@Test
	fun `deleteEvents removes them in one store and records each deletion`() = runTest {
		coEvery { syncJournal.recordIdDeletion(any()) } returns Unit
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val repo = twoTimelineRepo(projDef)
		val onOther = twoTimelineEvents().filter { it.timeline == OTHER }

		repo.eventContentChangedFlow.test {
			repo.deleteEvents(onOther + TimeLineEvent(id = 99, order = 0))
			awaitItem()
			expectNoEvents()
		}

		assertEquals(setOf(20, 21), storedEvents(projDef).keys)
		assertEquals(setOf(20, 21), repo.currentEvents().mapTo(mutableSetOf()) { it.id })
		onOther.forEach { coVerify(exactly = 1) { syncJournal.recordIdDeletion(it.id) } }
		coVerify(exactly = 0) { syncJournal.recordIdDeletion(99) }
	}

	@Test
	fun `deleteEvents with nothing to delete stores nothing`() = runTest {
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val repo = twoTimelineRepo(projDef)

		repo.eventContentChangedFlow.test {
			repo.deleteEvents(listOf(TimeLineEvent(id = 99, order = 0)))
			expectNoEvents()
		}
		coVerify(exactly = 0) { syncJournal.recordIdDeletion(any()) }
	}

	@Test
	fun `createEvent appends at the end of its own timeline`() = runTest {
		every { syncJournal.recordsChanges() } returns false
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val repo = twoTimelineRepo(projDef)

		val onMain = repo.createEvent(TimelineEventDraft(title = "Main next", id = 40))
		val onOther = repo.createEvent(TimelineEventDraft(title = "Other next", timeline = OTHER, id = 41))
		val onNew = repo.createEvent(TimelineEventDraft(title = "First", timeline = "fresh", id = 42))

		assertEquals(2, onMain.order)
		assertEquals(3, onOther.order)
		assertEquals(0, onNew.order)
		val stored = storedEvents(projDef)
		assertEquals(OTHER, stored.getValue(41).timeline)
		assertEquals("fresh", stored.getValue(42).timeline)
	}

	@Test
	fun `Writers store main as null`() = runTest {
		every { syncJournal.recordsChanges() } returns false
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val repo = twoTimelineRepo(projDef)

		val created = repo.createEvent(TimelineEventDraft(title = "Spelled out", timeline = TimelineDef.MAIN_ID, id = 40))
		assertNull(created.timeline)
		assertEquals(2, created.order, "main spelled out still appends to main")

		repo.updateEvent(twoTimelineEvents()[2].copy(timeline = TimelineDef.MAIN_ID), markForSync = false)
		repo.updateEvents(listOf(twoTimelineEvents()[0].copy(timeline = TimelineDef.MAIN_ID)))

		val stored = storedEvents(projDef)
		assertNull(stored.getValue(40).timeline)
		assertNull(stored.getValue(21).timeline)
		assertNull(stored.getValue(20).timeline)
		assertEquals(twoTimelineEvents()[0], stored[20], "an update that only spells out main changes nothing")
	}

	@Test
	fun `detachSubject converts placements on every timeline and keeps their timeline`() = runTest {
		every { syncJournal.recordsChanges() } returns true
		coEvery { syncJournal.isEntityDirty(any()) } returns false
		coEvery { syncJournal.markEntityAsDirty(any()) } returns Unit
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val repo = twoTimelineRepo(projDef)

		val touched = repo.detachSubject(
			subjectId = 4,
			subjectKind = TimelineKind.SCENE,
			titleFallback = null,
			markForSync = true,
		)

		assertEquals(setOf(20, 30, 21, 31), touched)
		val stored = storedEvents(projDef)
		assertEquals(TimeLineEvent(id = 20, order = 0, title = "Dinner", cachedTitle = "Dinner"), stored[20])
		assertEquals(
			TimeLineEvent(id = 30, order = 0, title = "Dinner", cachedTitle = "Dinner", timeline = OTHER),
			stored[30],
		)
		assertEquals(setOf(9), stored.getValue(21).references)
		assertEquals(twoTimelineEvents()[3].copy(references = emptySet()), stored[31])
		assertEquals(twoTimelineEvents()[4], stored[32])
		touched.forEach { coVerify(exactly = 1) { syncJournal.markEntityAsDirty(it) } }
		coVerify(exactly = 0) { syncJournal.markEntityAsDirty(32) }
	}

	@Test
	fun `remapReferencedId rewrites placements and references on every timeline`() = runTest {
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val repo = twoTimelineRepo(projDef)

		val touched = repo.remapReferencedId(oldId = 4, newId = 40, subjectKind = TimelineKind.SCENE)

		assertEquals(setOf(20, 30, 21, 31), touched)
		val stored = storedEvents(projDef)
		assertEquals(twoTimelineEvents()[0].copy(subject = 40), stored[20])
		assertEquals(twoTimelineEvents()[1].copy(subject = 40), stored[30])
		assertEquals(setOf(40, 9), stored.getValue(21).references)
		assertEquals(twoTimelineEvents()[3].copy(references = setOf(40)), stored[31])
		assertEquals(twoTimelineEvents()[4], stored[32])
	}

	@Test
	fun `remapReferencedId rewrites subjects and references without marking them dirty`() = runTest {
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val repo = referenceRepo(projDef)

		val touched = repo.remapReferencedId(oldId = 4, newId = 40, subjectKind = TimelineKind.SCENE)

		assertEquals(setOf(20, 22), touched)
		val stored = storedEvents(projDef)
		assertEquals(referenceEvents()[0].copy(subject = 40), stored[20])
		assertEquals(referenceEvents()[2].copy(references = setOf(40, 9)), stored[22])
		assertEquals(referenceEvents()[1], stored[21])
		assertEquals(referenceEvents()[3], stored[23])
		assertEquals(stored.values.toSet(), repo.timelineFlow.first().events.toSet())
		coVerify(exactly = 0) { syncJournal.markEntityAsDirty(any()) }
	}

	@Test
	fun `remapReferencedId touches nothing when no event refers to the id`() = runTest {
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val repo = referenceRepo(projDef)

		assertEquals(emptySet(), repo.remapReferencedId(oldId = 77, newId = 78, subjectKind = TimelineKind.SCENE))
		assertEquals(referenceEvents().associateBy { it.id }, storedEvents(projDef))
	}

	@Test
	fun `detachSubject turns placements into plain events and strips references`() = runTest {
		every { syncJournal.recordsChanges() } returns true
		coEvery { syncJournal.isEntityDirty(any()) } returns false
		coEvery { syncJournal.markEntityAsDirty(any()) } returns Unit
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val repo = referenceRepo(projDef)

		val touched = repo.detachSubject(
			subjectId = 4,
			subjectKind = TimelineKind.SCENE,
			titleFallback = "Scene name",
			markForSync = true,
		)

		assertEquals(setOf(20, 22), touched)
		val stored = storedEvents(projDef)
		// Placement data stays; the cached title wins over the fallback.
		assertEquals(
			TimeLineEvent(id = 20, order = 0, title = "Landfall", lane = "Keep", cachedTitle = "Landfall"),
			stored[20],
		)
		assertEquals(referenceEvents()[2].copy(references = setOf(9)), stored[22])
		assertEquals(referenceEvents()[1], stored[21])
		assertEquals(referenceEvents()[3], stored[23])
		coVerify(exactly = 1) { syncJournal.markEntityAsDirty(20) }
		coVerify(exactly = 1) { syncJournal.markEntityAsDirty(22) }
		coVerify(exactly = 0) { syncJournal.markEntityAsDirty(21) }
		coVerify(exactly = 0) { syncJournal.markEntityAsDirty(23) }
	}

	@Test
	fun `detachSubject titles a placement with no cached title from the fallback`() = runTest {
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val repo = referenceRepo(projDef)

		val touched = repo.detachSubject(
			subjectId = 5,
			subjectKind = TimelineKind.ENTRY,
			titleFallback = "The Siege",
			markForSync = false,
		)

		assertEquals(setOf(21), touched)
		assertEquals(
			referenceEvents()[1].copy(kind = TimelineKind.EVENT, subject = null, title = "The Siege"),
			storedEvents(projDef)[21],
		)
		coVerify(exactly = 0) { syncJournal.markEntityAsDirty(any()) }
	}

	@Test
	fun `detachSubject caps a long title at the shared limit`() = runTest {
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val repo = referenceRepo(projDef)

		repo.detachSubject(
			subjectId = 5,
			subjectKind = TimelineKind.ENTRY,
			titleFallback = "x".repeat(TimelineLimits.MAX_TITLE + 10),
			markForSync = false,
		)

		assertEquals("x".repeat(TimelineLimits.MAX_TITLE), storedEvents(projDef).getValue(21).title)
	}

	@Test
	fun `detachSubject converts the placement on a repository that was never initialised`() = runTest {
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		setupTimelne(projDef, referenceEvents())
		val repo = TimeLineRepository(
			projectDef = projDef,
			idAllocator = mockk(),
			datasource = datasource,
		)

		val touched = repo.detachSubject(
			subjectId = 5,
			subjectKind = TimelineKind.ENTRY,
			titleFallback = "The Siege",
			markForSync = false,
		)

		assertEquals(setOf(21), touched)
		assertEquals(
			referenceEvents()[1].copy(kind = TimelineKind.EVENT, subject = null, title = "The Siege"),
			storedEvents(projDef)[21],
		)
	}

	@Test
	fun `createEvent from a draft stores every field and trims the lane`() = runTest {
		every { syncJournal.recordsChanges() } returns false
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val repo = referenceRepo(projDef)
		val start = StoryDate(mapOf("year" to 97L, "day" to 210L))
		val end = StoryDate(mapOf("year" to 97L, "day" to 212L))

		val created = repo.createEvent(
			TimelineEventDraft(
				title = "The storm",
				label = "Late autumn",
				content = "Wind takes the roof.",
				tags = setOf(" #weather "),
				references = setOf(4),
				lane = "  Keep  ",
				milestone = true,
				start = start,
				end = end,
				id = 30,
			)
		)

		val expected = TimeLineEvent(
			id = 30,
			order = 4,
			title = "The storm",
			label = "Late autumn",
			content = "Wind takes the roof.",
			tags = setOf("weather"),
			references = setOf(4),
			lane = "Keep",
			milestone = true,
			start = start,
			end = end,
		)
		assertEquals(expected, created)
		assertEquals(expected, storedEvents(projDef)[30])
	}

	@Test
	fun `updateEvent clears a blank lane but updateEventForSync keeps it`() = runTest {
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val repo = referenceRepo(projDef)
		val storm = referenceEvents()[2]

		repo.updateEvent(storm.copy(lane = "   "), markForSync = false)
		assertNull(repo.currentEvents().first { it.id == 22 }.lane)

		repo.updateEventForSync(storm.copy(lane = " Keep "))
		assertEquals(" Keep ", repo.currentEvents().first { it.id == 22 }.lane)
	}

	@Test
	fun `validate checks the shape of an event`() {
		val repo = TimeLineRepository(
			projectDef = getProjectDef(PROJECT_EMPTY_NAME),
			idAllocator = mockk(),
			datasource = datasource,
		)
		val event = TimeLineEvent(id = 1, order = 0)
		val placement = TimeLineEvent(id = 2, order = 0, kind = TimelineKind.SCENE, subject = 4)

		assertEquals(TimeLineEventError.NONE, repo.validate(event))
		assertEquals(TimeLineEventError.NONE, repo.validate(placement))
		assertEquals(TimeLineEventError.SUBJECT_REQUIRED, repo.validate(placement.copy(subject = null)))
		assertEquals(TimeLineEventError.SUBJECT_NOT_ALLOWED, repo.validate(event.copy(subject = 4)))
		assertEquals(TimeLineEventError.REFERENCES_NOT_ALLOWED, repo.validate(placement.copy(references = setOf(5))))
		assertEquals(TimeLineEventError.SELF_REFERENCE, repo.validate(event.copy(references = setOf(1))))
		assertEquals(
			TimeLineEventError.TAG_TOO_LONG,
			repo.validate(event.copy(tags = setOf("x".repeat(TimelineLimits.MAX_TAG + 1)))),
		)
		assertEquals(TimeLineEventError.LANE_INVALID, repo.validate(event.copy(lane = " ")))
		assertEquals(
			TimeLineEventError.LANE_INVALID,
			repo.validate(event.copy(lane = "x".repeat(TimelineLimits.MAX_LANE + 1))),
		)
		assertEquals(
			TimeLineEventError.TITLE_TOO_LONG,
			repo.validate(event.copy(title = "x".repeat(TimelineLimits.MAX_TITLE + 1))),
		)
		assertEquals(
			TimeLineEventError.LABEL_TOO_LONG,
			repo.validate(event.copy(label = "x".repeat(TimelineLimits.MAX_LABEL + 1))),
		)
		val tooManyRungs = StoryDate((0..TimelineLimits.MAX_RUNGS).associate { "unit$it" to 0L })
		assertEquals(TimeLineEventError.DATE_INVALID, repo.validate(event.copy(start = tooManyRungs)))
		assertEquals(
			TimeLineEventError.DATE_INVALID,
			repo.validate(event.copy(end = StoryDate(mapOf("x".repeat(TimelineLimits.MAX_UNIT_NAME + 1) to 1L)))),
		)
	}

	@Test
	fun `validate maps every shared rule problem to an error`() {
		val repo = TimeLineRepository(
			projectDef = getProjectDef(PROJECT_EMPTY_NAME),
			idAllocator = mockk(),
			datasource = datasource,
		)
		val event = ApiProjectEntity.TimelineEventEntity(id = 1, order = 0, label = null, content = "")
		val placement = event.copy(kind = TimelineKind.SCENE, subject = 4)
		val longUnit = "x".repeat(TimelineLimits.MAX_UNIT_NAME + 1)
		val tooManyRungs = StoryDate((0..TimelineLimits.MAX_RUNGS).associate { "unit$it" to 0L })
		val oneEntityPerRule = listOf(
			placement.copy(references = setOf(4)),
			event.copy(references = setOf(1)),
			event.copy(subject = 4),
			placement.copy(subject = null),
			placement.copy(subject = 1),
			placement.copy(references = setOf(5)),
			placement.copy(content = "Text"),
			placement.copy(tags = setOf("tag")),
			event.copy(lane = " "),
			event.copy(lane = "x".repeat(TimelineLimits.MAX_LANE + 1)),
			event.copy(title = "x".repeat(TimelineLimits.MAX_TITLE + 1)),
			event.copy(cachedTitle = "x".repeat(TimelineLimits.MAX_TITLE + 1)),
			event.copy(label = "x".repeat(TimelineLimits.MAX_LABEL + 1)),
			event.copy(tags = setOf("x".repeat(TimelineLimits.MAX_TAG + 1))),
			event.copy(start = tooManyRungs),
			event.copy(start = StoryDate(mapOf(" " to 1L))),
			event.copy(end = StoryDate(mapOf(longUnit to 1L))),
			event.copy(timeline = "not valid"),
			event.copy(timeline = TimelineDef.MAIN_ID),
		)

		val problems = oneEntityPerRule.map { assertNotNull(TimelineEntityRules.problem(it)) }

		assertEquals(TimelineRuleProblem::class.sealedSubclasses.toSet(), problems.map { it::class }.toSet())
		problems.zip(oneEntityPerRule).forEach { (problem, entity) ->
			assertNotEquals(TimeLineEventError.NONE, problem.toEventError(), "$problem")
			assertEquals(problem.toEventError(), repo.validate(entity.toTimeLineEvent()), "$problem")
		}
	}

	@Test
	fun `Concurrent updates to different events both persist`() = runTest {
		every { syncJournal.recordsChanges() } returns false
		createProject(ffs, PROJECT_EMPTY_NAME)
		val projDef = getProjectDef(PROJECT_EMPTY_NAME)
		val oldEvents = fakeEvents()
		setupTimelne(projDef, oldEvents)
		val repo = TimeLineRepository(
			projectDef = projDef,
			idAllocator = mockk(),
			datasource = datasource,
		).initialize()
		advanceUntilIdle()

		launch { repo.updateEvent(oldEvents[1].copy(content = "First")) }
		launch { repo.updateEvent(oldEvents[2].copy(content = "Second")) }
		advanceUntilIdle()

		val stored = storedEvents(projDef)
		assertEquals("First", stored.getValue(oldEvents[1].id).content)
		assertEquals("Second", stored.getValue(oldEvents[2].id).content)
	}

	private companion object {
		const val OTHER = "a3f09c1e"
	}
}
