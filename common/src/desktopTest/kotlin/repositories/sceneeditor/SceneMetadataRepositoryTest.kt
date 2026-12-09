package repositories.sceneeditor

import PROJECT_1_NAME
import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.Info
import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.ProjectMetadata
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.projectmetadata.ProjectMetadataDatasource
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.StatisticsRepository
import com.darkrockstudios.apps.hammer.common.data.references.ReferenceIndex
import com.darkrockstudios.apps.hammer.common.data.references.ReferenceIndexDatasource
import com.darkrockstudios.apps.hammer.common.data.references.ReferenceIndexRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.*
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.scenemetadata.SceneMetadata
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.scenemetadata.SceneMetadataDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.data.writingactivity.WritingSessionTracker
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import createProject
import getProject1Def
import io.mockk.*
import io.mockk.impl.annotations.MockK
import kotlinx.coroutines.test.runTest
import net.peanuuutz.tomlkt.Toml
import okio.fakefilesystem.FakeFileSystem
import org.jetbrains.compose.resources.StringResource
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import utils.BaseTest
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Migrated from SceneEditorRepositoryMetadataTest after the Phase B extraction.
 *
 * Pure load/store behavior is asserted directly against [SceneMetadataRepository]. The
 * reference-index delta is now orchestrated by [SceneEditorService.storeMetadata] (the repo
 * only persists + emits), so the delta tests drive the service while still asserting against a
 * real [ReferenceIndexRepository] — preserving the original end-to-end coverage.
 */
class SceneMetadataRepositoryTest : BaseTest() {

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

	@MockK
	private lateinit var statisticsRepository: StatisticsRepository

	private lateinit var referenceIndexDatasource: ReferenceIndexDatasource
	private lateinit var referenceIndexRepository: ReferenceIndexRepository
	private lateinit var sceneMetadataRepository: SceneMetadataRepository
	private lateinit var repo: SceneRepository
	private lateinit var service: SceneEditorService

	@BeforeEach
	override fun setup() {
		super.setup()
		ffs = FakeFileSystem()
		toml = createTomlSerializer()
		MockKAnnotations.init(this, relaxUnitFun = true)
		coEvery { projectMetadataDatasource.loadMetadata(any()) } returns ProjectMetadata(
			info = Info(
				created = Instant.parse("2022-01-01T00:00:00.000Z"),
				dataVersion = 1,
			)
		)
		coEvery { syncJournal.isServerSynchronized() } returns false
		coEvery { syncJournal.isEntityDirty(any()) } returns false
		coEvery { syncJournal.markEntityAsDirty(any()) } just Runs

		setupKoin()
	}

	private suspend fun createStack(projectDef: ProjectDef): SceneEditorService {
		sceneMetadataDatasource = SceneMetadataDatasource(ffs, toml, projectDef)
		sceneDatasource = SceneDatasource(projectDef, ffs)
		referenceIndexDatasource = ReferenceIndexDatasource(ffs, toml, projectDef)
		referenceIndexRepository = ReferenceIndexRepository(projectDef, referenceIndexDatasource)
		sceneMetadataRepository = SceneMetadataRepository(
			projectDef = projectDef,
			sceneMetadataDatasource = sceneMetadataDatasource,
			projectMetadataDatasource = projectMetadataDatasource,
			strRes = mockk {
				coEvery { get(any<StringResource>()) } returns "New Draft"
			},
			clock = Clock.System,
		)
		val sceneContentRepository = SceneContentRepository(
			projectDef = projectDef,
			sceneDatasource = sceneDatasource,
		)
		val writingSessionTracker = mockk<WritingSessionTracker>(relaxed = true)
		repo = SceneRepository(
			projectDef = projectDef,
			syncJournal = syncJournal,
			idAllocator = idAllocator,
			sceneMetadataDatasource = sceneMetadataDatasource,
			sceneDatasource = sceneDatasource,
			clock = Clock.System,
		)
		repo.initializeSceneEditor()
		return SceneEditorService(
			sceneEditorRepository = repo,
			sceneContentRepository = sceneContentRepository,
			sceneMetadataRepository = sceneMetadataRepository,
			referenceIndexRepository = referenceIndexRepository,
			statisticsRepository = statisticsRepository,
			writingSessionTracker = writingSessionTracker,
			timeLineRepository = mockk(relaxed = true),
		)
	}

	@Test
	fun `Load Scene Metadata`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)
		createStack(projDef)

		val metadata = sceneMetadataRepository.loadSceneMetadata(1)
		assertEquals("Scene 1 notes", metadata.notes)
	}

	@Test
	fun `Load Scene Metadata with no metadata found`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)
		createStack(projDef)

		val metadata = sceneMetadataRepository.loadSceneMetadata(7)
		assertEquals(SceneMetadata(currentDraftName = "New Draft"), metadata)
	}

	@Test
	fun `Load Scene Metadata with a named draft does not resolve string resources`() =
		runTest(mainTestDispatcher) {
			val projDef = getProject1Def()
			createProject(ffs, PROJECT_1_NAME)
			createStack(projDef)
			val stored = SceneMetadata(notes = "kept", currentDraftName = "Second Pass")
			sceneMetadataDatasource.storeMetadata(stored, 1)
			val repository = SceneMetadataRepository(
				projectDef = projDef,
				sceneMetadataDatasource = sceneMetadataDatasource,
				projectMetadataDatasource = projectMetadataDatasource,
				strRes = mockk {
					coEvery { get(any<StringResource>()) } throws IllegalStateException("resource missing")
				},
				clock = Clock.System,
			)

			assertEquals(stored, repository.loadSceneMetadata(1))
		}

	@Test
	fun `Store Scene Metadata marks the entity for sync`() = runTest(mainTestDispatcher) {
		val projectMetadata = ProjectMetadata(
			info = Info(
				created = Instant.parse("2022-01-01T00:00:00.000Z"),
				dataVersion = 1,
				projectId = ProjectId("12345"),
			)
		)
		coEvery { projectMetadataDatasource.loadMetadata(any()) } returns projectMetadata
		coEvery { syncJournal.isServerSynchronized() } returns true

		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)
		val service = createStack(projDef)
		val sceneId = 1

		val newMetadata = SceneMetadata(
			outline = "Scene 1 outline updates",
			notes = "Scene 1 notes updates",
			currentDraftName = "Scene 1 draft updates"
		)
		service.storeMetadata(newMetadata, sceneId)

		assertEquals(newMetadata, sceneMetadataRepository.loadSceneMetadata(sceneId))
		coVerify { syncJournal.markEntityAsDirty(sceneId) }
	}

	@Test
	fun `Adding confirmed references applies a delta to the index`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)
		val service = createStack(projDef)
		val sceneId = 1
		referenceIndexDatasource.saveIndex(ReferenceIndex(isDirty = false))
		referenceIndexRepository.loadIndex()

		val initial = sceneMetadataRepository.loadSceneMetadata(sceneId)
		service.storeMetadata(initial.copy(confirmedReferences = setOf(7, 9)), sceneId)

		val saved = referenceIndexDatasource.loadIndex()
		assertEquals(setOf(sceneId), saved?.entryToScenes?.get(7))
		assertEquals(setOf(sceneId), saved?.entryToScenes?.get(9))
	}

	@Test
	fun `Removing confirmed references applies a delta to the index`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)
		val service = createStack(projDef)
		val sceneId = 1
		referenceIndexDatasource.saveIndex(ReferenceIndex(isDirty = false))
		referenceIndexRepository.loadIndex()

		val initial = sceneMetadataRepository.loadSceneMetadata(sceneId)
		service.storeMetadata(initial.copy(confirmedReferences = setOf(7, 9)), sceneId)
		service.storeMetadata(initial.copy(confirmedReferences = setOf(7)), sceneId)

		val saved = referenceIndexDatasource.loadIndex()
		assertEquals(setOf(sceneId), saved?.entryToScenes?.get(7))
		assertEquals(null, saved?.entryToScenes?.get(9))
	}

	@Test
	fun `Deleting a scene removes it from the reference index`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)
		val service = createStack(projDef)
		val sceneId = 1
		referenceIndexDatasource.saveIndex(ReferenceIndex(isDirty = false))
		referenceIndexRepository.loadIndex()

		val initial = sceneMetadataRepository.loadSceneMetadata(sceneId)
		service.storeMetadata(initial.copy(confirmedReferences = setOf(7, 9)), sceneId)

		val sceneItem = service.getSceneItemFromId(sceneId)!!
		service.deleteScene(sceneItem)

		val saved = referenceIndexDatasource.loadIndex()
		assertEquals(null, saved?.entryToScenes?.get(7))
		assertEquals(null, saved?.entryToScenes?.get(9))
	}

	@Test
	fun `Storing metadata without changing confirmed references does not touch the index`() =
		runTest(mainTestDispatcher) {
			val projDef = getProject1Def()
			createProject(ffs, PROJECT_1_NAME)
			val service = createStack(projDef)
			val sceneId = 1
			referenceIndexDatasource.saveIndex(ReferenceIndex(isDirty = false))
			referenceIndexRepository.loadIndex()

			val initial = sceneMetadataRepository.loadSceneMetadata(sceneId)
			service.storeMetadata(initial.copy(confirmedReferences = setOf(7)), sceneId)

			// Same confirmed set; only outline changes → no delta should fire
			service.storeMetadata(
				initial.copy(confirmedReferences = setOf(7), outline = "different outline"),
				sceneId,
			)

			val saved = referenceIndexDatasource.loadIndex()
			assertEquals(setOf(sceneId), saved?.entryToScenes?.get(7))
			assertEquals(false, referenceIndexRepository.isDirty.value)
		}
}
