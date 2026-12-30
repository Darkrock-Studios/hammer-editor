package components.projectsync

import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.validate.ProjectNameValidator
import com.darkrockstudios.apps.hammer.base.props.PropertyEntry
import com.darkrockstudios.apps.hammer.common.data.ClientMessage
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaRepository
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryContainer
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryContent
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.encyclopedia_create_entry_toast_invalid_name
import com.darkrockstudios.apps.hammer.encyclopedia_create_entry_toast_name_too_short
import com.darkrockstudios.apps.hammer.encyclopedia_create_entry_toast_too_long
import com.darkrockstudios.apps.hammer.scene_draft_invalid_name
import org.jetbrains.compose.resources.StringResource
import com.darkrockstudios.apps.hammer.base.http.ApiSceneType
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData
import com.darkrockstudios.apps.hammer.base.timeline.CalendarDef
import com.darkrockstudios.apps.hammer.base.timeline.StoryDate
import com.darkrockstudios.apps.hammer.base.timeline.StoryDateProblem
import com.darkrockstudios.apps.hammer.base.timeline.TimelineDateField
import com.darkrockstudios.apps.hammer.base.timeline.TimelineDateProblem
import com.darkrockstudios.apps.hammer.base.timeline.TimelineDef
import com.darkrockstudios.apps.hammer.base.timeline.TimelineKind
import com.darkrockstudios.apps.hammer.base.timeline.TimelineMode
import com.darkrockstudios.apps.hammer.base.timeline.TimelineRuleProblem
import com.darkrockstudios.apps.hammer.common.components.projectsync.ProjectSynchronization
import com.darkrockstudios.apps.hammer.common.components.projectsync.ProjectSynchronizationComponent
import com.darkrockstudios.apps.hammer.common.data.ClientResult
import com.darkrockstudios.apps.hammer.common.data.drafts.DraftDef
import com.darkrockstudios.apps.hammer.common.data.drafts.SceneDraftRepository
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaService
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettings
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NoteError
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContainer
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContent
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataConflict
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataConflictBroker
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataDatasource
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataRepository
import com.darkrockstudios.apps.hammer.common.data.projectdata.StoredProjectData
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneEditorService
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ClientProjectSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogLevel
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogMessage
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineEvent
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineEventError
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineRepository
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.ImagesRepository
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.image.ImageDef
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.image.ImageFile
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import korlibs.crypto.encoding.Base64
import utils.ComponentTest
import utils.TestImages
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class ProjectSynchronizationComponentTest : ComponentTest() {

	private lateinit var globalSettingsStore: GlobalSettingsStore
	private lateinit var sceneEditor: SceneEditorService
	private lateinit var encyclopediaService: EncyclopediaService
	private lateinit var notesRepository: NotesRepository
	private lateinit var timeLineRepository: TimeLineRepository
	private lateinit var sceneDraftRepository: SceneDraftRepository
	private lateinit var synchronizer: ClientProjectSynchronizer
	private lateinit var conflictBroker: ProjectDataConflictBroker
	private lateinit var imagesRepository: ImagesRepository
	private lateinit var projectDataDatasource: ProjectDataDatasource

	private var dismissed = false
	private var reauthorized = false

	private class SyncCallbacks(
		val onProgress: suspend (Float, SyncLogMessage?) -> Unit,
		val onLog: suspend (SyncLogMessage?) -> Unit,
		val onConflict: suspend (ApiProjectEntity) -> Unit,
		val onComplete: suspend (Boolean) -> Unit,
		val onUnauthorized: suspend () -> Unit,
		val onWaiting: suspend (Boolean) -> Unit,
	)

	@BeforeEach
	override fun setup() {
		super.setup()

		dismissed = false
		reauthorized = false

		globalSettingsStore = mockk()
		every { globalSettingsStore.globalSettings } returns GlobalSettings(projectsDirectory = "/projects")

		sceneEditor = mockk()
		encyclopediaService = mockk()
		notesRepository = mockk()
		timeLineRepository = mockk()
		sceneDraftRepository = mockk()
		synchronizer = mockk()
		conflictBroker = ProjectDataConflictBroker(projectDef)
		imagesRepository = mockk()

		val ffs = FakeFileSystem()
		ffs.createDirectories(projectDef.path.toOkioPath())
		projectDataDatasource = ProjectDataDatasource(ffs, createTomlSerializer(), projectDef)

		setupComponentKoin(module {
			single { globalSettingsStore }
			scope<ProjectDefScope> {
				scoped { sceneEditor }
				scoped { encyclopediaService }
				scoped { notesRepository }
				scoped { timeLineRepository }
				scoped { sceneDraftRepository }
				scoped { synchronizer }
				scoped { conflictBroker }
				scoped { imagesRepository }
				scoped { ProjectDataRepository(projectDataDatasource, projectDef) }
			}
		})
	}

	private fun newComponent() = ProjectSynchronizationComponent(
		componentContext = context,
		projectDef = projectDef,
		dismissSync = { dismissed = true },
		reauthorize = { reauthorized = true },
	)

	/** Stub [synchronizer]'s sync() to run [body] against the component's callbacks and return its result. */
	private fun stubSync(body: suspend (SyncCallbacks) -> Boolean) {
		coEvery {
			synchronizer.sync(any(), any(), any(), any(), any(), any(), any())
		} coAnswers {
			body(
				SyncCallbacks(
					onProgress = arg(0),
					onLog = arg(1),
					onConflict = arg(2),
					onComplete = arg(3),
					onUnauthorized = arg(5),
					onWaiting = arg(6),
				)
			)
		}
	}

	@Test
	fun `Successful sync reports progress and auto-closes the dialog`() = runTest(mainTestDispatcher) {
		stubSync { callbacks ->
			callbacks.onProgress(0.5f, null)
			callbacks.onComplete(true)
			true
		}

		val comp = newComponent()
		context.resume()

		var completedWith: Boolean? = null
		comp.syncProject { success -> completedWith = success }
		advanceUntilIdle()

		assertEquals(true, completedWith)
		assertTrue(dismissed, "Successful sync should auto-close the dialog by default")
		// endSync() resets the state after auto-close
		assertFalse(comp.state.value.isSyncing)
		assertFalse(comp.state.value.failed)
		assertTrue(comp.state.value.syncLog.isEmpty())
	}

	@Test
	fun `The dialog shows while the sync waits for another device or co-author`() = runTest(mainTestDispatcher) {
		val seen = mutableListOf<Boolean>()
		lateinit var comp: ProjectSynchronization
		stubSync { callbacks ->
			callbacks.onWaiting(true)
			seen += comp.state.value.waitingElsewhere
			callbacks.onWaiting(false)
			seen += comp.state.value.waitingElsewhere
			callbacks.onComplete(true)
			true
		}

		comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()

		assertEquals(listOf(true, false), seen)
	}

	@Test
	fun `Successful sync keeps dialog open when auto-close is disabled`() = runTest(mainTestDispatcher) {
		every { globalSettingsStore.globalSettings } returns GlobalSettings(
			projectsDirectory = "/projects",
			autoCloseSyncDialog = false,
		)
		stubSync { callbacks ->
			callbacks.onComplete(true)
			true
		}

		val comp = newComponent()
		context.resume()

		comp.syncProject { }
		advanceUntilIdle()

		assertFalse(dismissed)
		assertFalse(comp.state.value.isSyncing)
		assertEquals(1f, comp.state.value.syncProgress)
		assertFalse(comp.state.value.failed)
	}

	@Test
	fun `Failed sync marks failure and shows the log`() = runTest(mainTestDispatcher) {
		stubSync { false }

		val comp = newComponent()
		context.resume()

		var completedWith: Boolean? = null
		comp.syncProject { success -> completedWith = success }
		advanceUntilIdle()

		assertEquals(false, completedWith)
		assertFalse(dismissed)
		assertTrue(comp.state.value.failed)
		assertTrue(comp.state.value.showLog)
	}

	@Test
	fun `Sync log accumulates messages`() = runTest(mainTestDispatcher) {
		stubSync { callbacks ->
			callbacks.onProgress(0.25f, SyncLogMessage("first", SyncLogLevel.INFO, projectDef.name, Instant.DISTANT_PAST))
			callbacks.onLog(SyncLogMessage("second", SyncLogLevel.WARN, projectDef.name, Instant.DISTANT_PAST))
			callbacks.onComplete(true)
			true
		}
		every { globalSettingsStore.globalSettings } returns GlobalSettings(
			projectsDirectory = "/projects",
			autoCloseSyncDialog = false,
		)

		val comp = newComponent()
		context.resume()

		comp.syncProject { }
		advanceUntilIdle()

		val messages = comp.state.value.syncLog.map { it.message }
		assertTrue(messages.contains("first"))
		assertTrue(messages.contains("second"))
	}

	@Test
	fun `Failed sync does not log Sync complete`() = runTest(mainTestDispatcher) {
		stubSync { callbacks ->
			callbacks.onLog(SyncLogMessage("Sync failed: boom", SyncLogLevel.ERROR, projectDef.name, Instant.DISTANT_PAST))
			callbacks.onComplete(false)
			false
		}

		val comp = newComponent()
		context.resume()

		comp.syncProject { }
		advanceUntilIdle()

		val messages = comp.state.value.syncLog.map { it.message }
		assertTrue(messages.contains("Sync failed: boom"))
		assertFalse(messages.contains("Sync complete!"))
		assertFalse(comp.state.value.isSyncing)
	}

	@Test
	fun `Cancel sync stops syncing and logs a warning`() = runTest(mainTestDispatcher) {
		stubSync { callbacks ->
			callbacks.onProgress(0.1f, null)
			awaitCancellation()
		}

		val comp = newComponent()
		context.resume()

		comp.syncProject { }
		advanceUntilIdle()
		assertTrue(comp.state.value.isSyncing)

		comp.cancelSync()
		advanceUntilIdle()

		assertFalse(comp.state.value.isSyncing)
		assertTrue(comp.state.value.syncLog.any { it.level == SyncLogLevel.WARN })
	}

	@Test
	fun `Note conflict surfaces server and local entities`() = runTest(mainTestDispatcher) {
		val serverNote = ApiProjectEntity.NoteEntity(
			id = 5,
			content = "server content",
			created = Instant.DISTANT_PAST,
		)
		val localNote = NoteContent(
			id = 5,
			created = Instant.DISTANT_FUTURE,
			content = "local content",
			tags = setOf("tag"),
		)
		coEvery { notesRepository.getNoteById(5) } returns NoteContainer(localNote)

		stubSync { callbacks ->
			callbacks.onConflict(serverNote)
			awaitCancellation()
		}

		val comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()

		val conflict = comp.state.value.entityConflict
		assertIs<ProjectSynchronization.EntityConflict.NoteConflict>(conflict)
		assertEquals(serverNote, conflict.serverEntity)
		assertEquals("local content", conflict.clientEntity.content)
		assertEquals(setOf("tag"), conflict.clientEntity.tags)
		assertNotNull(comp.state.value.conflictTitle)
	}

	@Test
	fun `the note conflict carries the local bag`() = runTest(mainTestDispatcher) {
		val bag = mapOf("board" to mapOf("color" to PropertyEntry("teal", at = 1)))
		coEvery { notesRepository.getNoteById(5) } returns NoteContainer(
			NoteContent(id = 5, created = Instant.DISTANT_PAST, content = "local content", props = bag)
		)
		stubSync { callbacks ->
			callbacks.onConflict(
				ApiProjectEntity.NoteEntity(id = 5, content = "server content", created = Instant.DISTANT_PAST)
			)
			awaitCancellation()
		}

		val comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()

		val conflict = assertIs<ProjectSynchronization.EntityConflict.NoteConflict>(comp.state.value.entityConflict)
		assertEquals(bag, conflict.clientEntity.props)
	}

	@Test
	fun `Timeline conflict surfaces server and local entities`() = runTest(mainTestDispatcher) {
		val serverEvent = ApiProjectEntity.TimelineEventEntity(
			id = 3,
			order = 1,
			label = "1066",
			content = "server event",
		)
		coEvery { timeLineRepository.getTimelineEvent(3) } returns TimeLineEvent(
			id = 3,
			order = 2,
			label = "1067",
			content = "local event",
		)

		stubSync { callbacks ->
			callbacks.onConflict(serverEvent)
			awaitCancellation()
		}

		val comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()

		val conflict = comp.state.value.entityConflict
		assertIs<ProjectSynchronization.EntityConflict.TimelineEventConflict>(conflict)
		assertEquals("local event", conflict.clientEntity.content)
		assertEquals("1067", conflict.clientEntity.label)
	}

	@Test
	fun `Scene draft conflict loads local draft content`() = runTest(mainTestDispatcher) {
		val serverDraft = ApiProjectEntity.SceneDraftEntity(
			id = 11,
			sceneId = 7,
			created = Instant.DISTANT_PAST,
			name = "Server Draft",
			content = "server draft",
		)
		val localDef = DraftDef(
			id = 11,
			sceneId = 7,
			draftTimestamp = Instant.DISTANT_FUTURE,
			draftName = "Local Draft",
		)
		every { sceneDraftRepository.getDraftDef(11) } returns localDef
		every { sceneDraftRepository.loadDraftContent(localDef) } returns "local draft"

		stubSync { callbacks ->
			callbacks.onConflict(serverDraft)
			awaitCancellation()
		}

		val comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()

		val conflict = comp.state.value.entityConflict
		assertIs<ProjectSynchronization.EntityConflict.SceneDraftConflict>(conflict)
		assertEquals("Local Draft", conflict.clientEntity.name)
		assertEquals("local draft", conflict.clientEntity.content)
	}

	@Test
	fun `Resolving a valid note conflict forwards it and clears the conflict`() = runTest(mainTestDispatcher) {
		every { notesRepository.validateNote(any(), any()) } returns NoteError.NONE
		every { synchronizer.resolveConflict(any()) } just Runs
		setupNoteConflict()

		val comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()
		assertNotNull(comp.state.value.entityConflict)

		val resolved = ApiProjectEntity.NoteEntity(
			id = 5,
			content = "merged content",
			created = Instant.DISTANT_PAST,
		)
		val error = comp.resolveConflict(resolved)
		advanceUntilIdle()

		assertNull(error)
		verify(exactly = 1) { synchronizer.resolveConflict(resolved) }
		assertNull(comp.state.value.entityConflict)
		assertNull(comp.state.value.conflictTitle)
	}

	@Test
	fun `Resolving an invalid note returns a merge error and keeps the conflict`() = runTest(mainTestDispatcher) {
		every { notesRepository.validateNote(any(), any()) } returns NoteError.EMPTY
		setupNoteConflict()

		val comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()

		val resolved = ApiProjectEntity.NoteEntity(
			id = 5,
			content = "",
			created = Instant.DISTANT_PAST,
		)
		val error = comp.resolveConflict(resolved)
		advanceUntilIdle()

		assertIs<ProjectSynchronization.EntityMergeError.NoteMergeError>(error)
		verify(exactly = 0) { synchronizer.resolveConflict(any()) }
		assertNotNull(comp.state.value.entityConflict)
	}

	@Test
	fun `Resolving a scene with an invalid name returns a merge error`() = runTest(mainTestDispatcher) {
		every { sceneEditor.validateSceneName(any()) } returns ClientResult.failure("bad name")

		val comp = newComponent()
		context.resume()

		val resolved = ApiProjectEntity.SceneEntity(
			id = 7,
			sceneType = ApiSceneType.Scene,
			order = 0,
			name = "",
			path = listOf(0),
		)
		val error = comp.resolveConflict(resolved)

		assertIs<ProjectSynchronization.EntityMergeError.SceneMergeError>(error)
	}

	@Test
	fun `Resolving a timeline event with invalid tags returns a merge error`() = runTest(mainTestDispatcher) {
		every { timeLineRepository.validateTags(any()) } returns TimeLineEventError.TAG_TOO_LONG

		val comp = newComponent()
		context.resume()

		val resolved = ApiProjectEntity.TimelineEventEntity(
			id = 3,
			order = 0,
			label = null,
			content = "content",
			tags = setOf("much too long"),
		)
		val error = comp.resolveConflict(resolved)

		assertIs<ProjectSynchronization.EntityMergeError.TimelineEventMergeError>(error)
	}

	@Test
	fun `Resolving a scene placement that has content returns a rule problem`() = runTest(mainTestDispatcher) {
		every { timeLineRepository.validateTags(any()) } returns TimeLineEventError.NONE

		val comp = newComponent()
		context.resume()

		val resolved = ApiProjectEntity.TimelineEventEntity(
			id = 4,
			order = 0,
			label = null,
			content = "placements have no words of their own",
			kind = TimelineKind.SCENE,
			subject = 12,
		)
		val error = comp.resolveConflict(resolved)

		val mergeError = assertIs<ProjectSynchronization.EntityMergeError.TimelineEventMergeError>(error)
		assertEquals(TimelineRuleProblem.PlacementHasContent, mergeError.ruleProblem)
		assertNull(mergeError.tagError)
		verify(exactly = 0) { synchronizer.resolveConflict(any()) }
	}

	@Test
	fun `Resolving a valid dated event forwards it`() = runTest(mainTestDispatcher) {
		every { timeLineRepository.validateTags(any()) } returns TimeLineEventError.NONE
		every { synchronizer.resolveConflict(any()) } just Runs

		val comp = newComponent()
		context.resume()

		val resolved = ApiProjectEntity.TimelineEventEntity(
			id = 5,
			order = 0,
			label = null,
			title = "The croquet match",
			content = "The Queen calls for croquet.",
			tags = setOf("queen"),
			references = setOf(2),
			lane = "Court",
			milestone = true,
			start = StoryDate(mapOf("year" to 97L, "day" to 214L)),
			end = StoryDate(mapOf("year" to 97L, "day" to 215L)),
		)
		val error = comp.resolveConflict(resolved)

		assertNull(error)
		verify(exactly = 1) { synchronizer.resolveConflict(resolved) }
	}

	@Test
	fun `A dated project rejects a start the calendar cannot hold`() = runTest(mainTestDispatcher) {
		saveMainTimeline(TimelineDef.DEFAULT.copy(mode = TimelineMode.DATED, calendar = CalendarDef()))
		every { timeLineRepository.validateTags(any()) } returns TimeLineEventError.NONE
		val comp = showTimelineConflict()

		val resolved = timelineEvent.copy(start = StoryDate(mapOf("hour" to 30L)))
		val error = comp.resolveConflict(resolved)

		val mergeError = assertIs<ProjectSynchronization.EntityMergeError.TimelineEventMergeError>(error)
		assertEquals(
			TimelineDateProblem.Invalid(TimelineDateField.START, StoryDateProblem.NotAPrefix),
			mergeError.dateProblem,
		)
		assertNull(mergeError.ruleProblem)
		verify(exactly = 0) { synchronizer.resolveConflict(any()) }
	}

	@Test
	fun `A dated project rejects an end before the start`() = runTest(mainTestDispatcher) {
		saveMainTimeline(TimelineDef.DEFAULT.copy(mode = TimelineMode.DATED, calendar = CalendarDef()))
		every { timeLineRepository.validateTags(any()) } returns TimeLineEventError.NONE
		val comp = showTimelineConflict()

		val resolved = timelineEvent.copy(
			start = StoryDate(mapOf("year" to 97L, "day" to 214L)),
			end = StoryDate(mapOf("year" to 97L, "day" to 3L)),
		)
		val error = comp.resolveConflict(resolved)

		val mergeError = assertIs<ProjectSynchronization.EntityMergeError.TimelineEventMergeError>(error)
		assertEquals(TimelineDateProblem.EndBeforeStart, mergeError.dateProblem)
		verify(exactly = 0) { synchronizer.resolveConflict(any()) }
	}

	@Test
	fun `A dated project accepts a coarser end whose span reaches the start`() = runTest(mainTestDispatcher) {
		saveMainTimeline(TimelineDef.DEFAULT.copy(mode = TimelineMode.DATED, calendar = CalendarDef()))
		every { timeLineRepository.validateTags(any()) } returns TimeLineEventError.NONE
		every { synchronizer.resolveConflict(any()) } just Runs
		val comp = showTimelineConflict()

		val resolved = timelineEvent.copy(
			start = StoryDate(mapOf("year" to 5L, "day" to 10L)),
			end = StoryDate(mapOf("year" to 5L)),
		)
		val error = comp.resolveConflict(resolved)

		assertNull(error)
		verify(exactly = 1) { synchronizer.resolveConflict(resolved) }
	}

	@Test
	fun `A manual project accepts any well formed date`() = runTest(mainTestDispatcher) {
		saveMainTimeline(TimelineDef.DEFAULT.copy(mode = TimelineMode.MANUAL, calendar = CalendarDef()))
		every { timeLineRepository.validateTags(any()) } returns TimeLineEventError.NONE
		every { synchronizer.resolveConflict(any()) } just Runs
		val comp = showTimelineConflict()

		val resolved = timelineEvent.copy(
			start = StoryDate(mapOf("hour" to 30L)),
			end = StoryDate(mapOf("fortnight" to 1L)),
		)
		val error = comp.resolveConflict(resolved)

		assertNull(error)
		verify(exactly = 1) { synchronizer.resolveConflict(resolved) }
	}

	@Test
	fun `A timeline conflict carries the live timelines`() = runTest(mainTestDispatcher) {
		val evening = TimelineDef(id = "b1e4c0de", name = "Before the evening")
		val gone = TimelineDef(id = "0badf00d", name = "Scratch")
		projectDataDatasource.save(
			StoredProjectData(
				data = ProjectData(
					timelines = listOf(TimelineDef.DEFAULT, evening, gone),
					deletedTimelines = setOf(gone.id),
				)
			)
		)
		val comp = showTimelineConflict()

		val conflict = assertIs<ProjectSynchronization.EntityConflict.TimelineEventConflict>(
			comp.state.value.entityConflict
		)
		assertEquals(listOf(TimelineDef.DEFAULT, evening), conflict.liveTimelines)
	}

	@Test
	fun `A dated non-main timeline rejects a start its calendar cannot hold`() = runTest(mainTestDispatcher) {
		val evening = TimelineDef(id = "b1e4c0de", name = "Before the evening", mode = TimelineMode.DATED, calendar = CalendarDef())
		projectDataDatasource.save(
			StoredProjectData(data = ProjectData(timelines = listOf(TimelineDef.DEFAULT, evening)))
		)
		every { timeLineRepository.validateTags(any()) } returns TimeLineEventError.NONE
		every { synchronizer.resolveConflict(any()) } just Runs
		val comp = showTimelineConflict()
		val badStart = StoryDate(mapOf("hour" to 30L))

		val onMain = comp.resolveConflict(timelineEvent.copy(start = badStart))
		val onEvening = comp.resolveConflict(timelineEvent.copy(start = badStart, timeline = evening.id))

		assertNull(onMain)
		val mergeError = assertIs<ProjectSynchronization.EntityMergeError.TimelineEventMergeError>(onEvening)
		assertEquals(
			TimelineDateProblem.Invalid(TimelineDateField.START, StoryDateProblem.NotAPrefix),
			mergeError.dateProblem,
		)
	}

	@Test
	fun `A placement cannot resolve onto a timeline its subject is already placed on`() = runTest(mainTestDispatcher) {
		val evening = TimelineDef(id = "b1e4c0de", name = "Before the evening")
		projectDataDatasource.save(
			StoredProjectData(data = ProjectData(timelines = listOf(TimelineDef.DEFAULT, evening)))
		)
		val local = TimeLineEvent(id = 4, order = 2, label = null, content = "", kind = TimelineKind.SCENE, subject = 12)
		val onEvening = local.copy(id = 9, order = 0, timeline = evening.id)
		coEvery { timeLineRepository.placementsOf(TimelineKind.SCENE, 12) } returns listOf(local, onEvening)
		every { timeLineRepository.validateTags(any()) } returns TimeLineEventError.NONE
		every { synchronizer.resolveConflict(any()) } just Runs
		val server = ApiProjectEntity.TimelineEventEntity(
			id = 4, order = 0, label = null, content = "", kind = TimelineKind.SCENE, subject = 12, timeline = evening.id,
		)
		val comp = showTimelineConflict(server = server, local = local)

		val moved = comp.resolveConflict(server.copy(lane = "Alice"))
		val kept = comp.resolveConflict(server.copy(timeline = null, order = 2))

		assertEquals(
			true,
			assertIs<ProjectSynchronization.EntityMergeError.TimelineEventMergeError>(moved).placementTaken,
		)
		assertNull(kept)
		verify(exactly = 1) { synchronizer.resolveConflict(any()) }
	}

	@Test
	fun `A straggler gets no date checks`() = runTest(mainTestDispatcher) {
		saveMainTimeline(TimelineDef.DEFAULT.copy(mode = TimelineMode.DATED, calendar = CalendarDef()))
		every { timeLineRepository.validateTags(any()) } returns TimeLineEventError.NONE
		every { synchronizer.resolveConflict(any()) } just Runs
		val comp = showTimelineConflict()

		val resolved = timelineEvent.copy(start = StoryDate(mapOf("hour" to 30L)), timeline = "0badf00d")
		val error = comp.resolveConflict(resolved)

		assertNull(error)
		verify(exactly = 1) { synchronizer.resolveConflict(resolved) }
	}

	@Test
	fun `Project data conflict surfaces in state and resolution flows back to the broker`() = runTest(mainTestDispatcher) {
		val local = ProjectData(authorName = "Local Author")
		val server = ProjectData(authorName = "Server Author")

		val comp = newComponent()
		context.resume()
		advanceUntilIdle()

		conflictBroker.reportConflict(ProjectDataConflict(local, server, "hash123"))
		advanceUntilIdle()

		val conflict = comp.state.value.projectDataConflict
		assertNotNull(conflict)
		assertEquals(local, conflict.local)
		assertEquals(server, conflict.server)
		assertEquals("hash123", conflict.serverHash)
		assertNotNull(comp.state.value.conflictTitle)

		comp.resolveProjectDataConflict(server)
		advanceUntilIdle()

		assertNull(comp.state.value.projectDataConflict)
		assertNull(comp.state.value.conflictTitle)
		assertEquals(server, conflictBroker.awaitResolution())
	}

	@Test
	fun `A project data conflict carries the covers this device has`() = runTest(mainTestDispatcher) {
		val cover = ImageFile(
			def = ImageDef(id = 4, name = "Cover", fileExtension = "png"),
			path = HPath(path = "/images/4~Cover.png", name = "4~Cover.png", isAbsolute = true),
			contentHash = "h4",
		)
		coEvery { imagesRepository.findImageFiles(listOf(4, 9)) } returns listOf(cover)

		val comp = newComponent()
		context.resume()
		advanceUntilIdle()

		conflictBroker.reportConflict(
			ProjectDataConflict(ProjectData(coverImageId = 4), ProjectData(coverImageId = 9), "hash")
		)
		advanceUntilIdle()

		assertEquals(mapOf(4 to cover), assertNotNull(comp.state.value.projectDataConflict).localImages)
	}

	@Test
	fun `Unauthorized marks failure and requests reauthorization`() = runTest(mainTestDispatcher) {
		val comp = newComponent()
		context.resume()

		comp.onUnauthorized()
		advanceUntilIdle()

		assertTrue(reauthorized)
		assertTrue(comp.state.value.failed)
		assertTrue(comp.state.value.showLog)
		assertFalse(comp.state.value.isSyncing)
		assertTrue(comp.state.value.syncLog.any { it.level == SyncLogLevel.WARN })
	}

	@Test
	fun `End sync resets state and dismisses the dialog`() = runTest(mainTestDispatcher) {
		stubSync { callbacks ->
			callbacks.onProgress(0.5f, SyncLogMessage("hi", SyncLogLevel.INFO, projectDef.name, Instant.DISTANT_PAST))
			false
		}

		val comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()

		comp.endSync()
		advanceUntilIdle()

		assertTrue(dismissed)
		val state = comp.state.value
		assertFalse(state.isSyncing)
		assertEquals(0f, state.syncProgress)
		assertTrue(state.syncLog.isEmpty())
		assertNull(state.entityConflict)
		assertNull(state.projectDataConflict)
	}

	@Test
	fun `Show log toggles state`() = runTest(mainTestDispatcher) {
		val comp = newComponent()
		context.resume()

		comp.showLog(true)
		assertTrue(comp.state.value.showLog)

		comp.showLog(false)
		assertFalse(comp.state.value.showLog)
	}

	private val timelineEvent = ApiProjectEntity.TimelineEventEntity(
		id = 3,
		order = 1,
		label = null,
		content = "server event",
	)

	private suspend fun saveMainTimeline(main: TimelineDef) {
		projectDataDatasource.save(StoredProjectData(data = ProjectData(timelines = listOf(main))))
	}

	private suspend fun TestScope.showTimelineConflict(
		server: ApiProjectEntity.TimelineEventEntity = timelineEvent,
		local: TimeLineEvent = TimeLineEvent(
			id = timelineEvent.id,
			order = timelineEvent.order,
			label = null,
			content = "local event",
		),
	): ProjectSynchronizationComponent {
		coEvery { timeLineRepository.getTimelineEvent(server.id) } returns local
		stubSync { callbacks ->
			callbacks.onConflict(server)
			awaitCancellation()
		}

		val comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()
		assertIs<ProjectSynchronization.EntityConflict.TimelineEventConflict>(comp.state.value.entityConflict)
		return comp
	}

	@Test
	fun `An entry renamed to blank is refused`() = runTest(mainTestDispatcher) {
		val comp = showEntryConflict()

		val error = comp.resolveConflict(localEntry.copy(name = "  "))

		assertEntryNameError(Res.string.encyclopedia_create_entry_toast_name_too_short, error)
		verify(exactly = 0) { synchronizer.resolveConflict(any()) }
	}

	@Test
	fun `An entry renamed with invalid characters is refused`() = runTest(mainTestDispatcher) {
		val comp = showEntryConflict()

		val error = comp.resolveConflict(localEntry.copy(name = "Alice~Liddell"))

		assertEntryNameError(Res.string.encyclopedia_create_entry_toast_invalid_name, error)
		verify(exactly = 0) { synchronizer.resolveConflict(any()) }
	}

	@Test
	fun `An entry renamed past the length limit is refused`() = runTest(mainTestDispatcher) {
		val comp = showEntryConflict()

		val error = comp.resolveConflict(localEntry.copy(name = "A".repeat(EncyclopediaRepository.MAX_NAME_SIZE + 1)))

		assertEntryNameError(Res.string.encyclopedia_create_entry_toast_too_long, error)
		verify(exactly = 0) { synchronizer.resolveConflict(any()) }
	}

	@Test
	fun `The server's entry resolves with a name past the length limit`() = runTest(mainTestDispatcher) {
		every { synchronizer.resolveConflict(any()) } just Runs
		val server = serverEntry.copy(name = longEntryName)
		val comp = showEntryConflict(server = server)

		val error = comp.resolveConflict(server)

		assertNull(error)
		verify(exactly = 1) { synchronizer.resolveConflict(server) }
		assertNull(comp.state.value.entityConflict)
	}

	@Test
	fun `The local entry keeps a name past the length limit when only its text is edited`() = runTest(mainTestDispatcher) {
		every { synchronizer.resolveConflict(any()) } just Runs
		val local = localEntry.copy(name = longEntryName)
		val comp = showEntryConflict(local = local)

		val resolved = local.copy(text = "merged text")
		val error = comp.resolveConflict(resolved)

		assertNull(error)
		verify(exactly = 1) { synchronizer.resolveConflict(resolved) }
	}

	@Test
	fun `An unchanged entry name no file can hold is refused`() = runTest(mainTestDispatcher) {
		val server = serverEntry.copy(name = "A".repeat(300))
		val comp = showEntryConflict(server = server)

		val error = comp.resolveConflict(server)

		assertEntryNameError(Res.string.encyclopedia_create_entry_toast_too_long, error)
		verify(exactly = 0) { synchronizer.resolveConflict(any()) }
	}

	@Test
	fun `An entry renamed within the rules resolves`() = runTest(mainTestDispatcher) {
		every { synchronizer.resolveConflict(any()) } just Runs
		val comp = showEntryConflict()

		val resolved = localEntry.copy(name = "Alice Liddell")
		val error = comp.resolveConflict(resolved)

		assertNull(error)
		verify(exactly = 1) { synchronizer.resolveConflict(resolved) }
	}

	@Test
	fun `The server's draft resolves with a name past the length limit`() = runTest(mainTestDispatcher) {
		every { synchronizer.resolveConflict(any()) } just Runs
		val server = serverDraft.copy(name = "D".repeat(ProjectNameValidator.MAX_LENGTH + 1))
		val comp = showDraftConflict(server = server)

		val error = comp.resolveConflict(server)

		assertNull(error)
		verify(exactly = 1) { synchronizer.resolveConflict(server) }
		assertNull(comp.state.value.entityConflict)
	}

	@Test
	fun `The local draft keeps a name past the length limit when only its content is edited`() = runTest(mainTestDispatcher) {
		every { synchronizer.resolveConflict(any()) } just Runs
		val localName = "D".repeat(ProjectNameValidator.MAX_LENGTH + 1)
		val comp = showDraftConflict(localName = localName)
		val conflict = assertIs<ProjectSynchronization.EntityConflict.SceneDraftConflict>(comp.state.value.entityConflict)

		val resolved = conflict.clientEntity.copy(content = "merged draft")
		val error = comp.resolveConflict(resolved)

		assertNull(error)
		verify(exactly = 1) { synchronizer.resolveConflict(resolved) }
	}

	@Test
	fun `A draft renamed past the length limit is refused`() = runTest(mainTestDispatcher) {
		val comp = showDraftConflict()

		val error = comp.resolveConflict(serverDraft.copy(name = "D".repeat(ProjectNameValidator.MAX_LENGTH + 1)))

		val mergeError = assertIs<ProjectSynchronization.EntityMergeError.SceneDraftMergeError>(error)
		assertEquals(Res.string.scene_draft_invalid_name, assertIs<ClientMessage.Resource>(mergeError.nameError).getStringResource())
		verify(exactly = 0) { synchronizer.resolveConflict(any()) }
	}

	@Test
	fun `An unchanged draft name no file can hold is refused`() = runTest(mainTestDispatcher) {
		// Within the input limits, but three UTF-8 bytes a character is past what a file name holds.
		val server = serverDraft.copy(name = "中".repeat(100))
		val comp = showDraftConflict(server = server)

		val error = comp.resolveConflict(server)

		val mergeError = assertIs<ProjectSynchronization.EntityMergeError.SceneDraftMergeError>(error)
		assertEquals(Res.string.scene_draft_invalid_name, assertIs<ClientMessage.Resource>(mergeError.nameError).getStringResource())
		verify(exactly = 0) { synchronizer.resolveConflict(any()) }
	}

	@Test
	fun `The server's draft resolves with a name past the byte budget`() = runTest(mainTestDispatcher) {
		every { synchronizer.resolveConflict(any()) } just Runs
		val server = serverDraft.copy(name = overBudgetName)
		val comp = showDraftConflict(server = server)

		val error = comp.resolveConflict(server)

		assertNull(error)
		verify(exactly = 1) { synchronizer.resolveConflict(server) }
	}

	@Test
	fun `A draft renamed past the byte budget is refused`() = runTest(mainTestDispatcher) {
		val comp = showDraftConflict()

		val error = comp.resolveConflict(serverDraft.copy(name = overBudgetName))

		val mergeError = assertIs<ProjectSynchronization.EntityMergeError.SceneDraftMergeError>(error)
		assertEquals(Res.string.scene_draft_invalid_name, assertIs<ClientMessage.Resource>(mergeError.nameError).getStringResource())
		verify(exactly = 0) { synchronizer.resolveConflict(any()) }
	}

	@Test
	fun `The server's image resolves with a name past the byte budget`() = runTest(mainTestDispatcher) {
		every { synchronizer.resolveConflict(any()) } just Runs
		val server = serverImage.copy(name = overBudgetName)
		val comp = showImageConflict(server = server)

		val error = comp.resolveConflict(server)

		assertNull(error)
		verify(exactly = 1) { synchronizer.resolveConflict(server) }
	}

	@Test
	fun `An image renamed past the byte budget is refused`() = runTest(mainTestDispatcher) {
		val comp = showImageConflict()

		val error = comp.resolveConflict(serverImage.copy(name = overBudgetName))

		assertIs<ProjectSynchronization.EntityMergeError.ImageMergeError>(error)
		verify(exactly = 0) { synchronizer.resolveConflict(any()) }
	}

	// Within the input length and what a file can hold, past the bytes a typed name may take.
	private val overBudgetName = "名".repeat(70)

	private val serverImage = ApiProjectEntity.ImageEntity(
		id = 4,
		name = "Server Map",
		fileExtension = "png",
		base64 = Base64.encode(TestImages.png(), url = true),
	)

	private suspend fun TestScope.showImageConflict(
		server: ApiProjectEntity.ImageEntity = serverImage,
	): ProjectSynchronizationComponent {
		val local = ImageDef(id = server.id, name = "Local Map", fileExtension = "png")
		every { imagesRepository.findImage(server.id) } returns local
		every { imagesRepository.loadImageBytes(local) } returns TestImages.png()
		every { imagesRepository.getImagePath(local) } returns
			HPath(path = "/images/4~Local Map.png", name = "4~Local Map.png", isAbsolute = true)
		stubSync { callbacks ->
			callbacks.onConflict(server)
			awaitCancellation()
		}

		val comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()
		assertIs<ProjectSynchronization.EntityConflict.ImageConflict>(comp.state.value.entityConflict)
		return comp
	}

	private val longEntryName = "A".repeat(EncyclopediaRepository.MAX_NAME_SIZE + 20)

	private val serverEntry = ApiProjectEntity.EncyclopediaEntryEntity(
		id = 8,
		name = "Alice",
		entryType = EntryType.PERSON.text,
		text = "server text",
		tags = setOf("girl"),
	)

	private val localEntry = serverEntry.copy(name = "Alice L", text = "local text")

	private fun assertEntryNameError(expected: StringResource, error: ProjectSynchronization.EntityMergeError?) {
		val mergeError = assertIs<ProjectSynchronization.EntityMergeError.EncyclopediaEntryMergeError>(error)
		assertEquals(expected, assertIs<ClientMessage.Resource>(mergeError.nameError).getStringResource())
		assertNull(mergeError.contentError)
	}

	private suspend fun TestScope.showEntryConflict(
		server: ApiProjectEntity.EncyclopediaEntryEntity = serverEntry,
		local: ApiProjectEntity.EncyclopediaEntryEntity = localEntry,
	): ProjectSynchronizationComponent {
		every { encyclopediaService.loadEntry(local.id) } returns EntryContainer(
			EntryContent(
				id = local.id,
				name = local.name,
				type = EntryType.fromString(local.entryType),
				text = local.text,
				tags = local.tags,
			)
		)
		coEvery { imagesRepository.findImageFiles(any()) } returns emptyList()
		stubSync { callbacks ->
			callbacks.onConflict(server)
			awaitCancellation()
		}

		val comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()
		val conflict = assertIs<ProjectSynchronization.EntityConflict.EncyclopediaEntryConflict>(comp.state.value.entityConflict)
		assertEquals(local, conflict.clientEntity)
		return comp
	}

	private val serverDraft = ApiProjectEntity.SceneDraftEntity(
		id = 11,
		sceneId = 7,
		created = Instant.fromEpochSeconds(1_700_000_000),
		name = "Server Draft",
		content = "server draft",
	)

	private suspend fun TestScope.showDraftConflict(
		server: ApiProjectEntity.SceneDraftEntity = serverDraft,
		localName: String = "Local Draft",
	): ProjectSynchronizationComponent {
		val localDef = DraftDef(
			id = server.id,
			sceneId = server.sceneId,
			draftTimestamp = Instant.fromEpochSeconds(1_700_500_000),
			draftName = localName,
		)
		every { sceneDraftRepository.getDraftDef(server.id) } returns localDef
		every { sceneDraftRepository.loadDraftContent(localDef) } returns "local draft"
		stubSync { callbacks ->
			callbacks.onConflict(server)
			awaitCancellation()
		}

		val comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()
		assertIs<ProjectSynchronization.EntityConflict.SceneDraftConflict>(comp.state.value.entityConflict)
		return comp
	}

	private fun setupNoteConflict() {
		coEvery { notesRepository.getNoteById(5) } returns NoteContainer(
			NoteContent(id = 5, created = Instant.DISTANT_PAST, content = "local content")
		)
		stubSync { callbacks ->
			callbacks.onConflict(
				ApiProjectEntity.NoteEntity(id = 5, content = "server content", created = Instant.DISTANT_PAST)
			)
			awaitCancellation()
		}
	}
}
