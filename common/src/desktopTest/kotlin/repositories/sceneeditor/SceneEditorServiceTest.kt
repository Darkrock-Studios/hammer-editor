package repositories.sceneeditor

import PROJECT_1_NAME
import com.darkrockstudios.apps.hammer.base.http.synchronizer.EntityHasher
import com.darkrockstudios.apps.hammer.base.timeline.TimelineKind
import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.Info
import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.ProjectMetadata
import com.darkrockstudios.apps.hammer.common.data.*
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.projectmetadata.ProjectMetadataDatasource
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.StatisticsRepository
import com.darkrockstudios.apps.hammer.common.data.references.ReferenceIndexRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.*
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.scenemetadata.SceneMetadata
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.scenemetadata.SceneMetadataDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.toApiType
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineDatasource
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineEvent
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineRepository
import com.darkrockstudios.apps.hammer.common.data.tree.NodeCoordinates
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.writingactivity.WritingActivityDatasource
import com.darkrockstudios.apps.hammer.common.data.writingactivity.WritingActivityRepository
import com.darkrockstudios.apps.hammer.common.data.writingactivity.WritingSessionTracker
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import createProject
import getProject1Def
import io.mockk.*
import io.mockk.impl.annotations.MockK
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.peanuuutz.tomlkt.Toml
import okio.fakefilesystem.FakeFileSystem
import org.jetbrains.compose.resources.StringResource
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import utils.BaseTest
import kotlin.test.*
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Durable behavior suite written against the [SceneEditorService] facade. The facade API
 * is fixed from Phase A onward, so this suite must stay GREEN and UNCHANGED through the
 * later repository extractions (Phases B–D) — its continued green is the regression proof
 * that the carve preserved behavior. Tests are organized by command/observable and pin the
 * subtle behaviors called out in the plan's Behavioral Risk Register.
 */
class SceneEditorServiceTest : BaseTest() {

	private lateinit var ffs: FakeFileSystem
	private lateinit var toml: Toml

	@MockK
	private lateinit var syncJournal: SyncJournal

	@MockK
	private lateinit var idAllocator: IdAllocator

	@MockK
	private lateinit var projectMetadataDatasource: ProjectMetadataDatasource

	private lateinit var sceneMetadataDatasource: SceneMetadataDatasource
	private lateinit var sceneDatasource: SceneDatasource
	private lateinit var statisticsRepository: StatisticsRepository
	private lateinit var referenceIndexRepository: ReferenceIndexRepository
	private lateinit var writingSessionTracker: WritingSessionTracker

	private lateinit var repo: SceneRepository
	private lateinit var sceneMetadataRepository: SceneMetadataRepository
	private lateinit var sceneContentRepository: SceneContentRepository
	private lateinit var timeLineRepository: TimeLineRepository

	private var nextId = 100

	@BeforeEach
	override fun setup() {
		super.setup()
		ffs = FakeFileSystem()
		toml = createTomlSerializer()
		MockKAnnotations.init(this, relaxUnitFun = true)
		setupKoin(module { single { syncJournal } })

		statisticsRepository = mockk(relaxed = true)
		referenceIndexRepository = mockk(relaxed = true)
		writingSessionTracker = mockk(relaxed = true)

		coEvery { projectMetadataDatasource.loadMetadata(any()) } returns ProjectMetadata(
			info = Info(
				created = Instant.parse("2022-01-01T00:00:00.000Z"),
				dataVersion = 1,
			)
		)

		nextId = 100
		coEvery { idAllocator.claimNextId() } answers { nextId++ }
		coEvery { idAllocator.findNextId() } just Runs

		coEvery { syncJournal.recordsChanges() } returns false
		coEvery { syncJournal.isEntityDirty(any()) } returns false
		coEvery { syncJournal.markEntityAsDirty(any()) } just Runs
		coEvery { syncJournal.recordIdDeletion(any()) } just Runs
	}

	private fun createService(
		projectDef: ProjectDef,
		tracker: WritingSessionTracker = writingSessionTracker,
	): SceneEditorService {
		sceneMetadataDatasource = SceneMetadataDatasource(ffs, toml, projectDef)
		sceneDatasource = SceneDatasource(projectDef, ffs)
		sceneMetadataRepository = SceneMetadataRepository(
			projectDef = projectDef,
			sceneMetadataDatasource = sceneMetadataDatasource,
			projectMetadataDatasource = projectMetadataDatasource,
			strRes = mockk {
				coEvery { get(any<StringResource>()) } returns "New Draft"
			},
			clock = Clock.System,
		)
		sceneContentRepository = SceneContentRepository(
			projectDef = projectDef,
			sceneDatasource = sceneDatasource,
		)
		repo = SceneRepository(
			projectDef = projectDef,
			syncJournal = syncJournal,
			idAllocator = idAllocator,
			sceneMetadataDatasource = sceneMetadataDatasource,
			sceneDatasource = sceneDatasource,
			clock = Clock.System,
		)
		timeLineRepository = TimeLineRepository(projectDef, idAllocator, TimeLineDatasource(ffs, toml)).initialize()
		return SceneEditorService(
			sceneEditorRepository = repo,
			sceneContentRepository = sceneContentRepository,
			sceneMetadataRepository = sceneMetadataRepository,
			referenceIndexRepository = referenceIndexRepository,
			statisticsRepository = statisticsRepository,
			writingSessionTracker = tracker,
			timeLineRepository = timeLineRepository,
		)
	}

	private lateinit var activity: WritingActivityRepository

	/** A service whose writing activity is counted by a real tracker into [activity]. Not initialized. */
	private fun serviceCountingActivity(
		settings: GlobalSettingsStore = mockk<GlobalSettingsStore>(relaxed = true).also {
			coEvery { it.ensureInstallId() } returns "device-test"
		},
	): SceneEditorService {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)
		activity = WritingActivityRepository(WritingActivityDatasource(ffs, toml, projDef), settings, projDef)
		return createService(projDef, WritingSessionTracker(activity, Clock.System, projDef))
	}

	private suspend fun wordsRecorded(): Int = activity.loadOwnLog().sessions.sumOf { it.wordsWritten }

	private suspend fun initializedService(): SceneEditorService {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)
		val service = createService(projDef)
		service.initialize()
		return service
	}

	private fun sceneItem(id: Int, order: Int, type: SceneItem.Type = SceneItem.Type.Scene) =
		SceneItem(
			projectDef = getProject1Def(),
			type = type,
			id = id,
			name = if (type == SceneItem.Type.Scene) "Scene ID $id" else "Chapter ID $id",
			order = order,
		)

	// region Structure: create / delete / rename / move

	@Test
	fun `Create scene under root adds it to tree and filesystem and marks stats dirty`() =
		runTest(mainTestDispatcher) {
			val service = initializedService()

			val created = service.createScene(null, "New Scene")
			assertNotNull(created)
			assertEquals("New Scene", created.name)
			assertEquals(SceneItem.Type.Scene, created.type)
			assertEquals(100, created.id)

			assertNotNull(service.getSceneItemFromId(created.id))
			assertTrue(ffs.exists(service.getSceneFilePathOrNull(created.id)!!.toOkioPath()))
			coVerify { statisticsRepository.markDirty() }
		}

	@Test
	fun `Create group under root adds a directory to the tree`() = runTest(mainTestDispatcher) {
		val service = initializedService()

		val created = service.createGroup(null, "New Group")
		assertNotNull(created)
		assertEquals(SceneItem.Type.Group, created.type)

		val path = service.getSceneFilePathOrNull(created.id)!!.toOkioPath()
		assertTrue(ffs.exists(path))
		assertTrue(ffs.metadata(path).isDirectory)
		coVerify { statisticsRepository.markDirty() }
	}

	@Test
	fun `Delete scene removes it from the tree and fires delete side-effects`() =
		runTest(mainTestDispatcher) {
			val service = initializedService()
			val scene = service.getSceneItemFromId(1)!!

			val deleted = service.deleteScene(scene)
			assertTrue(deleted)
			assertNull(service.getSceneItemFromId(1))

			coVerify { statisticsRepository.markDirty() }
			coVerify { referenceIndexRepository.markSceneDeleted(1) }
			coVerify { writingSessionTracker.forgetBaseline(1) }
		}

	private suspend fun placeSceneOneOnTimeline() {
		timeLineRepository.updateEvent(
			TimeLineEvent(id = 901, order = 0, kind = TimelineKind.SCENE, subject = 1, cachedTitle = "Landfall"),
			markForSync = false,
		)
		timeLineRepository.updateEvent(
			TimeLineEvent(id = 902, order = 1, title = "Storm", references = setOf(1, 2)),
			markForSync = false,
		)
		timeLineRepository.updateEvent(
			TimeLineEvent(id = 903, order = 2, kind = TimelineKind.SCENE, subject = 2),
			markForSync = false,
		)
	}

	@Test
	fun `Delete scene turns its placement into a plain event and drops references to it`() =
		runTest(mainTestDispatcher) {
			coEvery { syncJournal.recordsChanges() } returns true
			val service = initializedService()
			placeSceneOneOnTimeline()
			val unrelated = timeLineRepository.getTimelineEvent(903)

			assertTrue(service.deleteScene(service.getSceneItemFromId(1)!!))

			val events = timeLineRepository.loadTimeline().events.associateBy { it.id }
			// The cached title wins over the scene's current name.
			assertEquals(TimeLineEvent(id = 901, order = 0, title = "Landfall", cachedTitle = "Landfall"), events.getValue(901))
			assertEquals(setOf(2), events.getValue(902).references)
			assertEquals(unrelated, events.getValue(903))
			coVerify(exactly = 1) { syncJournal.markEntityAsDirty(901) }
			coVerify(exactly = 1) { syncJournal.markEntityAsDirty(902) }
			coVerify(exactly = 0) { syncJournal.markEntityAsDirty(903) }
		}

	@Test
	fun `Delete scene without detachTimeline leaves the timeline alone`() = runTest(mainTestDispatcher) {
		val service = initializedService()
		placeSceneOneOnTimeline()
		val before = timeLineRepository.loadTimeline().events

		assertTrue(service.deleteScene(service.getSceneItemFromId(1)!!, detachTimeline = false))

		assertEquals(before, timeLineRepository.loadTimeline().events)
	}

	@Test
	fun `Delete group removes an empty group from the tree`() = runTest(mainTestDispatcher) {
		val service = initializedService()
		// deleteGroup only succeeds on an empty group, so create a fresh one.
		val group = service.createGroup(null, "Empty Group")!!
		assertEquals(SceneItem.Type.Group, group.type)
		// createGroup itself marks dirty; isolate the delete's own side-effect.
		clearMocks(statisticsRepository, answers = false)

		val deleted = service.deleteGroup(group)
		assertTrue(deleted)
		assertNull(service.getSceneItemFromId(group.id))
		coVerify { statisticsRepository.markDirty() }
	}

	@Test
	fun `Rename scene renames the file on disk and updates the tree`() =
		runTest(mainTestDispatcher) {
			val service = initializedService()
			val scene = service.getSceneItemFromId(1)!!
			val oldPath = service.getSceneFilePathOrNull(1)!!.toOkioPath()

			val renamed = service.renameScene(scene, "Renamed Scene")
			assertTrue(renamed)

			assertEquals("Renamed Scene", service.getSceneItemFromId(1)!!.name)
			assertFalse(ffs.exists(oldPath))
			val newPath = service.getSceneFilePathOrNull(1)!!.toOkioPath()
			assertTrue(ffs.exists(newPath))
			assertTrue(newPath.name.contains("Renamed Scene"))
		}

	@Test
	fun `Move scene within root reorders siblings`() = runTest(mainTestDispatcher) {
		val service = initializedService()
		// Initial root order: 1, 2, 6, 7
		val moveRequest = MoveRequest(
			id = 6,
			toPosition = InsertPosition(
				coords = NodeCoordinates(parentIndex = 0, childLocalIndex = 0, globalIndex = 1),
				before = false,
			),
		)
		service.moveScene(moveRequest)

		val rootChildren = service.getSceneTree().root.children.map { it.value.id }
		assertEquals(listOf(1, 6, 2, 7), rootChildren)
	}

	// endregion

	// region Archive

	@Test
	fun `Archive scene removes it from the tree but keeps it findable including archived`() =
		runTest(mainTestDispatcher) {
			val service = initializedService()
			val scene = service.getSceneItemFromId(1)!!

			val archived = service.archiveScene(scene)
			assertTrue(archived)

			assertNull(service.getSceneItemFromId(1))
			assertNotNull(service.getSceneItemFromIdIncludingArchived(1))
			assertTrue(service.getArchivedScenes().any { it.id == 1 })
			coVerify { statisticsRepository.markDirty() }
		}

	@Test
	fun `Unarchive scene restores it to the tree`() = runTest(mainTestDispatcher) {
		val service = initializedService()
		service.archiveScene(service.getSceneItemFromId(1)!!)
		// archiveScene itself marks dirty; isolate the unarchive's own side-effect.
		clearMocks(statisticsRepository, answers = false)

		val archivedScene = service.getArchivedScenes().first { it.id == 1 }
		val unarchived = service.unarchiveScene(archivedScene)
		assertNotNull(unarchived)
		assertFalse(unarchived.archived)
		assertNotNull(service.getSceneItemFromId(1))
		coVerify { statisticsRepository.markDirty() }
	}

	// endregion

	// region Buffers / content

	@Test
	fun `Edited content propagates to buffer subscribers`() = runTest(mainTestDispatcher) {
		val service = initializedService()

		val content = SceneContent(scene = sceneItem(1, 0), markdown = "New Content!!")

		val captured = slot<SceneBuffer>()
		val onBufferUpdate: suspend (SceneBuffer) -> Unit = mockk()
		coEvery { onBufferUpdate(capture(captured)) } just Runs

		val job = service.subscribeToBufferUpdates(null, scope, onBufferUpdate)
		service.onContentChanged(content, UpdateSource.Editor)
		advanceUntilIdle()
		job.cancelAndJoin()

		coVerify(exactly = 1) { onBufferUpdate(any()) }
		assertEquals("New Content!!", captured.captured.content.markdown)
		assertTrue(captured.captured.dirty)
	}

	@Test
	fun `Load scene buffer returns content and remembers a writing-session baseline`() =
		runTest(mainTestDispatcher) {
			val service = initializedService()
			val scene = service.getSceneItemFromId(3)!!

			val buffer = service.loadSceneBuffer(scene)
			assertEquals(scene, buffer.content.scene)
			assertEquals("Content of scene id 3", buffer.content.markdown)
			coVerify { writingSessionTracker.rememberBaseline(3, "Content of scene id 3", any()) }
		}

	@Test
	fun `Store scene buffer persists content and fires save side-effects`() =
		runTest(mainTestDispatcher) {
			val service = initializedService()
			val scene = service.getSceneItemFromId(3)!!

			service.loadSceneBuffer(scene)
			service.onContentChanged(SceneContent(scene, "Edited body"), UpdateSource.Editor)
			advanceUntilIdle()

			val stored = service.storeSceneBuffer(scene)
			assertTrue(stored)

			val path = service.getSceneFilePathOrNull(3)!!.toOkioPath()
			ffs.read(path) { assertEquals("Edited body", readUtf8()) }

			assertFalse(service.hasDirtyBuffers())
			coVerify { statisticsRepository.markDirty() }
			coVerify { writingSessionTracker.onSceneSaved(eq(3), any(), any(), any()) }
		}

	@Test
	fun `Store scene buffer still reports success when the post-save bookkeeping fails`() =
		runTest(mainTestDispatcher) {
			val service = initializedService()
			val scene = service.getSceneItemFromId(3)!!

			service.loadSceneBuffer(scene)
			service.onContentChanged(SceneContent(scene, "Edited body"), UpdateSource.Editor)
			advanceUntilIdle()
			// Autosave already reported this scene; only the explicit save's calls should count below.
			clearMocks(writingSessionTracker, answers = false)
			coEvery { writingSessionTracker.onSceneSaved(any(), any(), any(), any()) } throws IllegalStateException("tracker down")

			val stored = service.storeSceneBuffer(scene)

			assertTrue(stored)
			coVerify { writingSessionTracker.onSceneSaved(eq(3), any(), any(), any()) }
			val path = service.getSceneFilePathOrNull(3)!!.toOkioPath()
			ffs.read(path) { assertEquals("Edited body", readUtf8()) }
		}

	@Test
	fun `A failing statistics update does not skip the rest of the post-save bookkeeping`() =
		runTest(mainTestDispatcher) {
			val service = initializedService()
			val scene = service.getSceneItemFromId(3)!!

			service.loadSceneBuffer(scene)
			service.onContentChanged(SceneContent(scene, "Edited body"), UpdateSource.Editor)
			advanceUntilIdle()
			// Autosave already reported this scene; only the explicit save's calls should count below.
			clearMocks(writingSessionTracker, answers = false)
			coEvery { statisticsRepository.markDirty() } throws IllegalStateException("stats down")

			assertTrue(service.storeSceneBuffer(scene))

			coVerify { writingSessionTracker.onSceneSaved(eq(3), any(), any(), any()) }
		}

	@Test
	fun `Autosave records writing activity without an explicit full save`() =
		runTest(mainTestDispatcher) {
			val service = initializedService()
			val scene = service.getSceneItemFromId(3)!!

			service.loadSceneBuffer(scene)
			service.onContentChanged(
				SceneContent(scene, "Content of scene id 3 plus several freshly typed words"),
				UpdateSource.Editor,
			)
			// Only the debounced autosave runs — no storeSceneBuffer call. Writing
			// activity must still be credited from the buffer-persisted event.
			advanceUntilIdle()

			coVerify {
				writingSessionTracker.onSceneSaved(
					eq(3),
					eq("Content of scene id 3 plus several freshly typed words"),
					eq(UpdateSource.Editor),
					any(),
				)
			}
		}

	@Test
	fun `Text synced into an open scene is not credited, words typed after it are`() =
		runTest(mainTestDispatcher) {
			val service = serviceCountingActivity().also { it.initialize() }
			val scene = service.getSceneItemFromId(3)!!
			service.loadSceneBuffer(scene)
			service.onContentChanged(SceneContent(scene, "Content of scene id 3 typed"), UpdateSource.Editor)
			advanceUntilIdle()

			service.onContentChanged(SceneContent(scene, SYNCED_TEXT), UpdateSource.Sync)
			advanceUntilIdle()
			service.onContentChanged(SceneContent(scene, "$SYNCED_TEXT Two more."), UpdateSource.Editor)
			advanceUntilIdle()

			assertEquals(3, wordsRecorded())
		}

	@Test
	fun `An autosave handled after a sync landed is credited against the text it was typed into`() =
		runTest(mainTestDispatcher) {
			// The first log write waits, holding up the autosave collector behind it.
			val logWrite = CompletableDeferred<Unit>()
			var installIdCalls = 0
			val settings = mockk<GlobalSettingsStore>(relaxed = true)
			coEvery { settings.ensureInstallId() } coAnswers {
				if (++installIdCalls == 1) logWrite.await()
				"device-test"
			}
			val service = serviceCountingActivity(settings).also { it.initialize() }
			val scene = service.getSceneItemFromId(3)!!
			service.loadSceneBuffer(scene)
			service.onContentChanged(SceneContent(scene, "Content of scene id 3 alpha"), UpdateSource.Editor)
			advanceUntilIdle()

			service.onContentChanged(SceneContent(scene, "Content of scene id 3 alpha beta gamma"), UpdateSource.Editor)
			advanceUntilIdle()
			service.onContentChanged(SceneContent(scene, SYNCED_TEXT), UpdateSource.Sync)
			advanceUntilIdle()
			logWrite.complete(Unit)
			advanceUntilIdle()
			service.onContentChanged(SceneContent(scene, "$SYNCED_TEXT Two more."), UpdateSource.Editor)
			advanceUntilIdle()

			assertEquals(5, wordsRecorded())
		}

	@Test
	fun `Typing that supersedes a pending sync is credited against the text it was typed into`() =
		runTest(mainTestDispatcher) {
			val service = serviceCountingActivity().also { it.initialize() }
			val scene = service.getSceneItemFromId(3)!!
			service.loadSceneBuffer(scene)

			service.onContentChanged(SceneContent(scene, SYNCED_TEXT), UpdateSource.Sync)
			advanceTimeBy(SceneContentRepository.BUFFER_COOL_DOWN / 5)
			service.onContentChanged(SceneContent(scene, "Content new of more scene extra id words 3"), UpdateSource.Editor)
			advanceUntilIdle()

			assertEquals(4, wordsRecorded())
		}

	@Test
	fun `A draft restored into an open scene is not credited, words typed after it are`() =
		runTest(mainTestDispatcher) {
			val service = serviceCountingActivity().also { it.initialize() }
			val scene = service.getSceneItemFromId(3)!!
			service.loadSceneBuffer(scene)

			service.onContentChanged(SceneContent(scene, DRAFT_TEXT), UpdateSource.Drafts)
			advanceUntilIdle()
			service.onContentChanged(SceneContent(scene, "$DRAFT_TEXT Alone."), UpdateSource.Editor)
			advanceUntilIdle()

			assertEquals(1, wordsRecorded())
		}

	@Test
	fun `Words typed into restored unsaved edits are credited`() = runTest(mainTestDispatcher) {
		val service = serviceCountingActivity()
		sceneDatasource.storeTempSceneBuffer(
			SceneBuffer(SceneContent(sceneItem(3, 0), "Unsaved from last time"), dirty = true, source = UpdateSource.Editor)
		)
		service.initialize()
		val scene = service.getSceneItemFromId(3)!!

		service.loadSceneBuffer(scene)
		service.onContentChanged(SceneContent(scene, "Unsaved from last time and now more"), UpdateSource.Editor)
		advanceUntilIdle()

		assertEquals(3, wordsRecorded())
	}

	@Test
	fun `Unsaved edits restored after a scene was anchored are not credited again`() = runTest(mainTestDispatcher) {
		val service = serviceCountingActivity()
		sceneDatasource.storeTempSceneBuffer(
			SceneBuffer(SceneContent(sceneItem(3, 0), "Unsaved from last time"), dirty = true, source = UpdateSource.Editor)
		)
		service.initialize(restoreUnsavedEdits = false)
		val scene = service.getSceneItemFromId(3)!!
		service.loadSceneBuffer(scene)

		service.restoreUnsavedEdits()
		service.onContentChanged(SceneContent(scene, "Unsaved from last time and now more"), UpdateSource.Editor)
		advanceUntilIdle()

		assertEquals(3, wordsRecorded())
	}

	@Test
	fun `Store-all-buffers flushes every dirty buffer`() = runTest(mainTestDispatcher) {
		val service = initializedService()

		service.onContentChanged(SceneContent(sceneItem(1, 0), "Body 1"), UpdateSource.Editor)
		service.onContentChanged(SceneContent(sceneItem(3, 0), "Body 3"), UpdateSource.Editor)
		advanceUntilIdle()
		assertTrue(service.hasDirtyBuffers())

		service.storeAllBuffers()
		assertFalse(service.hasDirtyBuffers())
	}

	@Test
	fun `Discard-all-buffers reverts every dirty buffer`() = runTest(mainTestDispatcher) {
		val service = initializedService()
		val sceneOne = service.getSceneItemFromId(1)!!
		val sceneThree = service.getSceneItemFromId(3)!!

		service.onContentChanged(SceneContent(sceneOne, "Unsaved 1"), UpdateSource.Editor)
		service.onContentChanged(SceneContent(sceneThree, "Unsaved 3"), UpdateSource.Editor)
		advanceUntilIdle()
		assertTrue(service.hasDirtyBuffers())

		service.discardAllBuffers()

		assertFalse(service.hasDirtyBuffers())
		assertEquals("Content of scene id 3", service.getSceneBuffer(sceneThree)?.content?.markdown)
	}

	@Test
	fun `Discard scene buffer reverts to on-disk content`() = runTest(mainTestDispatcher) {
		val service = initializedService()
		val scene = service.getSceneItemFromId(3)!!

		service.loadSceneBuffer(scene)
		service.onContentChanged(SceneContent(scene, "Unsaved edit"), UpdateSource.Editor)
		advanceUntilIdle()
		assertTrue(service.hasDirtyBuffers())

		service.discardSceneBuffer(scene)
		val buffer = service.getSceneBuffer(scene)
		assertNotNull(buffer)
		assertFalse(buffer.dirty)
		assertEquals("Content of scene id 3", buffer.content.markdown)
	}

	@Test
	fun `Autosaving an edited buffer marks stats dirty`() = runTest(mainTestDispatcher) {
		val service = initializedService()
		val scene = service.getSceneItemFromId(3)!!
		service.loadSceneBuffer(scene)

		service.onContentChanged(SceneContent(scene, "Autosaved body"), UpdateSource.Editor)
		advanceTimeBy(SceneContentRepository.BUFFER_COOL_DOWN.inWholeMilliseconds + 100)
		advanceUntilIdle()

		coVerify { statisticsRepository.markDirty() }
	}

	@Test
	fun `Finishing the re-id of a scene that had moved brings its metadata and unsaved text`() =
		runTest(mainTestDispatcher) {
			createProject(ffs, PROJECT_1_NAME)
			val scenes = getProject1Def().path.toOkioPath() / SceneDatasource.SCENE_DIRECTORY
			ffs.atomicMove(scenes / "2~Scene ID 6~6.md", scenes / "2~Scene ID 6~50.md")
			ffs.write(scenes / ".metadata" / "scene-6-metadata.toml") { writeUtf8("outline = \"outline\"\nnotes = \"\"\n") }
			ffs.createDirectories(scenes / SceneDatasource.BUFFER_DIRECTORY)
			ffs.write(scenes / SceneDatasource.BUFFER_DIRECTORY / "6.md") { writeUtf8("unsaved") }
			val service = createService(getProject1Def())
			service.initialize()

			service.finishReIdScene(oldId = 6, newId = 50)

			assertEquals("outline", service.loadSceneMetadata(50).outline)
			val buffer = assertNotNull(service.getSceneBuffer(sceneItem(50, 2)))
			assertTrue(buffer.dirty)
			assertEquals("unsaved", buffer.content.coerceMarkdown())
		}

	// endregion

	// region Metadata

	@Test
	fun `Load scene metadata falls back to the default draft name when none stored`() =
		runTest(mainTestDispatcher) {
			val service = initializedService()
			// Scene 7 has no metadata in the fixture.
			val metadata = service.loadSceneMetadata(7)
			assertEquals(SceneMetadata(currentDraftName = "New Draft"), metadata)
		}

	@Test
	fun `Store metadata persists, emits an update, and applies the reference delta`() =
		runTest(mainTestDispatcher) {
			val service = initializedService()
			val sceneId = 1
			val initial = service.loadSceneMetadata(sceneId)
			val updated = initial.copy(
				notes = "Updated notes",
				confirmedReferences = setOf(7, 9),
			)

			service.storeMetadata(updated, sceneId)

			assertEquals(updated, service.loadSceneMetadata(sceneId))
			coVerify {
				referenceIndexRepository.applySceneDelta(
					sceneId = sceneId,
					added = setOf(7, 9),
					removed = emptySet(),
				)
			}
		}

	@Test
	fun `Store metadata flags the reference index for rebuild and rethrows when applying the delta fails`() =
		runTest(mainTestDispatcher) {
			val service = initializedService()
			val updated = service.loadSceneMetadata(1).copy(confirmedReferences = setOf(7))
			coEvery { referenceIndexRepository.applySceneDelta(any(), any(), any()) } throws IllegalStateException("index write failed")

			val failure = runCatching { service.storeMetadata(updated, 1) }.exceptionOrNull()

			assertTrue(failure is IllegalStateException)
			coVerify(exactly = 1) { referenceIndexRepository.markDirtyNow() }
		}

	// A metadata flush can land after the scene was deleted (e.g. the metadata panel's
	// fire-and-forget save on destroy). The scene is gone, so there is nothing to persist
	// and the call must not crash.
	@Test
	fun `Store metadata for a deleted scene is a no-op and does not throw`() =
		runTest(mainTestDispatcher) {
			val service = initializedService()
			val scene = service.getSceneItemFromId(1)!!
			val metadata = service.loadSceneMetadata(1).copy(notes = "late write")

			assertTrue(service.deleteScene(scene))
			assertNull(service.getSceneItemFromIdIncludingArchived(1))

			service.storeMetadata(metadata, 1)

			coVerify(exactly = 0) { referenceIndexRepository.applySceneDelta(any(), any(), any()) }
		}

	@Test
	fun `Store metadata emits on the metadata update flow`() = runTest(mainTestDispatcher) {
		val service = initializedService()
		val sceneId = 1
		val updated = service.loadSceneMetadata(sceneId).copy(notes = "flow notes")

		// metadataUpdateFlow has no replay, so subscribe before storing.
		val received = mutableListOf<SceneMetadataUpdate>()
		val job = scope.launch { service.metadataUpdateFlow.collect { received.add(it) } }
		advanceUntilIdle()

		service.storeMetadata(updated, sceneId)
		advanceUntilIdle()
		job.cancelAndJoin()

		assertTrue(received.any { it.sceneId == sceneId && it.metadata.notes == "flow notes" })
	}

	// endregion

	// region Derived state — scene list

	@Test
	fun `Subscribing to scene updates triggers an initial emission`() =
		runTest(mainTestDispatcher) {
			val service = initializedService()

			val summaries = mutableListOf<SceneSummary>()
			val job = service.subscribeToSceneUpdates(scope) { summaries.add(it) }
			advanceUntilIdle()
			job.cancelAndJoin()

			val summary = summaries.first()
			assertEquals(
				listOf(1, 2, 6, 7),
				summary.sceneTree.root.children.map { it.value.id },
				"Initial emission should carry the project's root scene order",
			)
		}

	// Risk Register #7: the scene-list SharedFlow replays its latest value to late subscribers.
	@Test
	fun `Scene list channel replays the latest summary to a late subscriber`() =
		runTest(mainTestDispatcher) {
			val service = initializedService()
			advanceUntilIdle()

			// A fresh collector must receive the replayed snapshot without any new mutation.
			val summary = service.sceneListChannel.first()
			assertTrue(summary.sceneTree.totalChildren > 0)
		}

	// Risk Register #5: SceneSummary composes the tree with the set of dirty buffer ids.
	@Test
	fun `Scene summaries combine the tree with dirty buffer ids`() = runTest(mainTestDispatcher) {
		val service = initializedService()

		service.onContentChanged(SceneContent(sceneItem(1, 0), "dirty"), UpdateSource.Editor)
		advanceUntilIdle()

		val summary = service.getSceneSummaries()
		assertTrue(summary.hasDirtyBuffer.contains(1))
		assertTrue(summary.sceneTree.totalChildren > 0)
	}

	// endregion

	// region Reads / paths

	@Test
	fun `Path segments are empty for an archived scene`() = runTest(mainTestDispatcher) {
		val service = initializedService()
		service.archiveScene(service.getSceneItemFromId(1)!!)

		val archived = service.getArchivedScenes().first { it.id == 1 }
		assertTrue(service.getPathSegments(archived).isEmpty())
		// And it is still resolvable from the filesystem via the archived-aware lookup.
		assertNotNull(service.resolveScenePathFromFilesystemIncludingArchived(1))
	}

	@Test
	fun `Resolve scene path from filesystem returns the padded on-disk path`() =
		runTest(mainTestDispatcher) {
			val service = initializedService()
			val path = service.resolveScenePathFromFilesystem(3)?.toOkioPath()
			assertNotNull(path)

			// After initialize, names are migrated to the v2 `~` delimiter.
			val segments = path.segments.reversed()
			assertEquals("0~Scene ID 3~3.md", segments[0])
			assertEquals("1~Chapter ID 2~2", segments[1])
		}

	// Note: the blank-name negative case is intentionally omitted — a sibling test class
	// mockkObject's ProjectsRepository.Companion without unmocking, polluting the static
	// validateFileName globally. Here we only assert the facade forwards a valid name.
	@Test
	fun `Validate scene name delegates and accepts a valid name`() = runTest(mainTestDispatcher) {
		val service = initializedService()
		assertTrue(service.validateSceneName("A good name").isSuccess)
	}

	@Test
	fun `Validate scene name allows a Windows reserved word`() = runTest(mainTestDispatcher) {
		val service = initializedService()
		assertTrue(service.validateSceneName("Con").isSuccess)
	}

	// endregion

	// region Risk Register

	// Risk Register #1: when the sibling count crosses a digit boundary the order zero-padding
	// must widen and existing sibling filenames must be re-padded to match.
	@Test
	fun `Creating scenes across a digit boundary re-pads sibling filenames`() =
		runTest(mainTestDispatcher) {
			val service = initializedService()
			// Root starts with 4 children (orders 0..3). Keep creating until an order reaches 10,
			// which forces single->double digit padding across all root siblings.
			repeat(8) { service.createScene(null, "Filler $it") }

			// Scene 1 (order 0) must now be padded to two digits on disk (v2 `~` delimiter).
			val scene1Name = service.getSceneFilePathOrNull(1)!!.toOkioPath().name
			assertTrue(
				scene1Name.startsWith("00~"),
				"Expected re-padded two-digit order, was '$scene1Name'",
			)
		}

	// Risk Register #4: a mutation must flag the scene for sync. The conflict baseline is the
	// server-confirmed hash recorded at sync time (SyncJournal.syncedHashes), NOT a hash
	// re-derived from the already-mutated local state — re-deriving here is what let `lastEdited`
	// taint the baseline and forge a phantom conflict on every edit.
	@Test
	fun `Marking for synchronization flags the scene dirty`() =
		runTest(mainTestDispatcher) {
			coEvery { syncJournal.recordsChanges() } returns true
			coEvery { syncJournal.isEntityDirty(1) } returns false
			coEvery { syncJournal.markEntityAsDirty(1) } just Runs

			val service = initializedService()
			val scene = service.getSceneItemFromId(1)!!

			// Any mutation marks the scene for sync before changing it.
			service.renameScene(scene, "Renamed")

			coVerify { syncJournal.markEntityAsDirty(1) }
		}

	// Risk Register #3: editor edits are debounced by BUFFER_COOL_DOWN then autosaved to a
	// temp buffer. Verify the temp buffer is written once the cool-down elapses.
	@Test
	fun `Editor edits autosave to a temp buffer after the cool-down`() =
		runTest(mainTestDispatcher) {
			val service = initializedService()
			val scene = service.getSceneItemFromId(3)!!
			service.loadSceneBuffer(scene)

			service.onContentChanged(SceneContent(scene, "Autosaved body"), UpdateSource.Editor)
			advanceTimeBy(SceneContentRepository.BUFFER_COOL_DOWN.inWholeMilliseconds + 100)
			advanceUntilIdle()

			val tempPath = sceneDatasource.getSceneBufferDirectory().toOkioPath() / "3.md"
			assertTrue(ffs.exists(tempPath), "Expected temp buffer at $tempPath")
			ffs.read(tempPath) { assertEquals("Autosaved body", readUtf8()) }
		}

	// endregion
}

private const val SYNCED_TEXT = "Another device wrote this whole passage while we were away."
private const val DRAFT_TEXT = "She stayed out all night dancing."
