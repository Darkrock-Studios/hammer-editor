package integration

import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ApiSceneType
import com.darkrockstudios.apps.hammer.base.http.SaveEntityResponse
import com.darkrockstudios.apps.hammer.base.http.synchronizer.EntityConflictException
import com.darkrockstudios.apps.hammer.base.validate.ProjectNameValidator
import com.darkrockstudios.apps.hammer.common.components.projectsync.ProjectSynchronization
import com.darkrockstudios.apps.hammer.common.components.projectsync.ProjectSynchronizationComponent
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettings
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataConflictBroker
import com.darkrockstudios.apps.hammer.common.data.references.TimelineReferenceRemapper
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneEditorService
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.scenemetadata.SceneMetadata
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ClientProjectSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.EntityConflictHandler
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers.ClientSceneSynchronizer
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import utils.TestComponentContext
import utils.TestStrRes
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/** A scene conflict raised by the real scene synchronizer, shown and resolved through the sync component. */
@OptIn(ExperimentalCoroutinesApi::class)
class SceneConflictIntegrationTest : BaseIntegrationTest() {

	private val sceneId = 3
	private val localMetadata = SceneMetadata(
		outline = "the outline",
		notes = "the notes",
		confirmedReferences = setOf(21, 22),
		dismissedReferences = setOf(23),
		tags = setOf("tea-party", "hatter"),
		created = Instant.fromEpochSeconds(1_700_000_000),
		lastEdited = Instant.fromEpochSeconds(1_700_500_000),
	)
	private val serverScene = ApiProjectEntity.SceneEntity(
		id = sceneId,
		sceneType = ApiSceneType.Scene,
		order = 0,
		name = "Server Scene",
		path = listOf(0, 2),
		content = "server words",
	)

	private lateinit var context: TestComponentContext
	private lateinit var serverProjectApi: ServerProjectApi
	private lateinit var sceneSynchronizer: ClientSceneSynchronizer
	private lateinit var projectSynchronizer: ClientProjectSynchronizer

	@AfterEach
	override fun tearDown() {
		try {
			if (::context.isInitialized) context.destroyAll()
		} finally {
			super.tearDown()
		}
	}

	private suspend fun setUpProject() {
		configureProject(PROJECT_2_NAME)
		sceneEditorRepository.initializeSceneEditor()
		sceneEditorService.storeMetadata(localMetadata, sceneId)

		serverProjectApi = mockk()
		sceneSynchronizer = ClientSceneSynchronizer(
			projectDef = projectDef,
			sceneEditorRepository = sceneEditorRepository,
			sceneEditorService = sceneEditorService,
			draftRepository = mockk(relaxed = true),
			serverProjectApi = serverProjectApi,
			timelineReferenceRemapper = TimelineReferenceRemapper(mockk(relaxed = true)),
			strRes = TestStrRes(),
		)
		projectSynchronizer = mockk()
		every { projectSynchronizer.resolveConflict(any()) } answers {
			sceneSynchronizer.conflictResolution.trySend(firstArg())
			Unit
		}

		val globalSettingsStore: GlobalSettingsStore = mockk()
		every { globalSettingsStore.globalSettings } returns GlobalSettings(projectsDirectory = "/projects")
		setupKoin(module {
			single { globalSettingsStore }
			scope<ProjectDefScope> {
				scoped<SceneEditorService> { sceneEditorService }
				scoped { sceneSynchronizer }
				scoped { projectSynchronizer }
				scoped { ProjectDataConflictBroker(projectDef) }
			}
		})
		context = TestComponentContext.create()
	}

	/** Stubs sync to upload the scene through [sceneSynchronizer], which the server answers with a conflict. */
	private fun stubSyncUploadingTheScene(
		uploaded: MutableList<ApiProjectEntity> = mutableListOf(),
		server: ApiProjectEntity.SceneEntity = serverScene,
	) {
		coEvery {
			serverProjectApi.uploadEntity(any(), any(), any(), any(), false)
		} returns Result.failure(EntityConflictException.SceneConflictException(server))
		coEvery {
			serverProjectApi.uploadEntity(any(), any(), any(), any(), true)
		} answers {
			uploaded += secondArg<ApiProjectEntity>()
			Result.success(SaveEntityResponse(saved = true))
		}
		coEvery {
			projectSynchronizer.sync(any(), any(), any(), any(), any(), any(), any())
		} coAnswers {
			val onConflict: EntityConflictHandler<ApiProjectEntity> = arg(2)
			sceneSynchronizer.uploadEntity(
				id = sceneId,
				syncId = "sync",
				originalHash = "last-synced",
				onConflict = { onConflict(it) },
				onLog = {},
			)
		}
	}

	private fun newComponent() = ProjectSynchronizationComponent(
		componentContext = context,
		projectDef = projectDef,
		dismissSync = {},
		reauthorize = {},
	)

	@Test
	fun `A scene conflict shows the local scene with all of its metadata`() = runTest(mainTestDispatcher) {
		setUpProject()
		stubSyncUploadingTheScene()
		val comp = newComponent()
		context.resume()

		comp.syncProject { }
		advanceUntilIdle()

		val conflict = assertIs<ProjectSynchronization.EntityConflict.SceneConflict>(comp.state.value.entityConflict)
		assertEquals(
			ApiProjectEntity.SceneEntity(
				id = sceneId,
				sceneType = ApiSceneType.Scene,
				order = 0,
				name = "Scene ID 3",
				path = listOf(0, 2),
				content = "Content of scene id 3",
				outline = localMetadata.outline,
				notes = localMetadata.notes,
				confirmedReferences = localMetadata.confirmedReferences,
				dismissedReferences = localMetadata.dismissedReferences,
				tags = localMetadata.tags,
				created = localMetadata.created,
				lastEdited = localMetadata.lastEdited,
			),
			conflict.clientEntity,
		)
	}

	@Test
	fun `Resolving a scene conflict with the local copy keeps its metadata on both ends`() = runTest(mainTestDispatcher) {
		setUpProject()
		val uploaded = mutableListOf<ApiProjectEntity>()
		stubSyncUploadingTheScene(uploaded)
		val comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()
		val conflict = assertIs<ProjectSynchronization.EntityConflict.SceneConflict>(comp.state.value.entityConflict)

		comp.resolveConflict(conflict.clientEntity)
		advanceUntilIdle()

		val sent = assertIs<ApiProjectEntity.SceneEntity>(uploaded.single())
		assertEquals(localMetadata.tags, sent.tags)
		assertEquals(localMetadata.confirmedReferences, sent.confirmedReferences)
		assertEquals(localMetadata.dismissedReferences, sent.dismissedReferences)
		assertEquals(localMetadata.created, sent.created)
		assertEquals(localMetadata.lastEdited, sent.lastEdited)
		val stored = sceneEditorService.loadSceneMetadata(sceneId)
		assertEquals(localMetadata.tags, stored.tags)
		assertEquals(localMetadata.confirmedReferences, stored.confirmedReferences)
		assertEquals(localMetadata.dismissedReferences, stored.dismissedReferences)
		assertEquals(localMetadata.created, stored.created)
		assertEquals(localMetadata.lastEdited, stored.lastEdited)
	}

	@Test
	fun `The server's scene resolves with a name past the length limit`() = runTest(mainTestDispatcher) {
		val server = serverScene.copy(name = "S".repeat(ProjectNameValidator.MAX_LENGTH + 1))
		setUpProject()
		val uploaded = mutableListOf<ApiProjectEntity>()
		stubSyncUploadingTheScene(uploaded, server)
		val comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()
		val conflict = assertIs<ProjectSynchronization.EntityConflict.SceneConflict>(comp.state.value.entityConflict)

		val error = comp.resolveConflict(conflict.serverEntity)
		advanceUntilIdle()

		assertNull(error)
		assertEquals(server.name, assertIs<ApiProjectEntity.SceneEntity>(uploaded.single()).name)
		assertNull(comp.state.value.entityConflict)
	}

	@Test
	fun `A scene renamed past the length limit is refused`() = runTest(mainTestDispatcher) {
		setUpProject()
		val uploaded = mutableListOf<ApiProjectEntity>()
		stubSyncUploadingTheScene(uploaded)
		val comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()
		val conflict = assertIs<ProjectSynchronization.EntityConflict.SceneConflict>(comp.state.value.entityConflict)

		val error = comp.resolveConflict(
			conflict.clientEntity.copy(name = "S".repeat(ProjectNameValidator.MAX_LENGTH + 1))
		)
		advanceUntilIdle()

		val mergeError = assertIs<ProjectSynchronization.EntityMergeError.SceneMergeError>(error)
		assertNotNull(mergeError.nameError)
		assertTrue(uploaded.isEmpty())
		assertNotNull(comp.state.value.entityConflict)
	}

	@Test
	fun `The server's scene resolves with a name past the byte budget`() = runTest(mainTestDispatcher) {
		val server = serverScene.copy(name = OVER_BUDGET_NAME)
		setUpProject()
		val uploaded = mutableListOf<ApiProjectEntity>()
		stubSyncUploadingTheScene(uploaded, server)
		val comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()
		val conflict = assertIs<ProjectSynchronization.EntityConflict.SceneConflict>(comp.state.value.entityConflict)

		val error = comp.resolveConflict(conflict.serverEntity)
		advanceUntilIdle()

		assertNull(error)
		assertEquals(server.name, assertIs<ApiProjectEntity.SceneEntity>(uploaded.single()).name)
	}

	@Test
	fun `A scene renamed past the byte budget is refused`() = runTest(mainTestDispatcher) {
		setUpProject()
		val uploaded = mutableListOf<ApiProjectEntity>()
		stubSyncUploadingTheScene(uploaded)
		val comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()
		val conflict = assertIs<ProjectSynchronization.EntityConflict.SceneConflict>(comp.state.value.entityConflict)

		val error = comp.resolveConflict(conflict.clientEntity.copy(name = OVER_BUDGET_NAME))
		advanceUntilIdle()

		val mergeError = assertIs<ProjectSynchronization.EntityMergeError.SceneMergeError>(error)
		assertNotNull(mergeError.nameError)
		assertTrue(uploaded.isEmpty())
	}

	@Test
	fun `An unchanged scene name no file can hold is refused`() = runTest(mainTestDispatcher) {
		// Within the input limits, but three UTF-8 bytes a character is past what a file name holds.
		val server = serverScene.copy(name = "中".repeat(100))
		setUpProject()
		val uploaded = mutableListOf<ApiProjectEntity>()
		stubSyncUploadingTheScene(uploaded, server)
		val comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()
		val conflict = assertIs<ProjectSynchronization.EntityConflict.SceneConflict>(comp.state.value.entityConflict)

		val error = comp.resolveConflict(conflict.serverEntity)
		advanceUntilIdle()

		val mergeError = assertIs<ProjectSynchronization.EntityMergeError.SceneMergeError>(error)
		assertNotNull(mergeError.nameError)
		assertTrue(uploaded.isEmpty())
		assertNotNull(comp.state.value.entityConflict)
	}

	/** Raises the conflict against [server] and resolves it with the server's copy. */
	private suspend fun TestScope.resolveWithServer(
		server: ApiProjectEntity.SceneEntity,
	): Pair<ProjectSynchronization.EntityMergeError?, List<ApiProjectEntity>> {
		setUpProject()
		val uploaded = mutableListOf<ApiProjectEntity>()
		stubSyncUploadingTheScene(uploaded, server)
		val comp = newComponent()
		context.resume()
		comp.syncProject { }
		advanceUntilIdle()
		val conflict = assertIs<ProjectSynchronization.EntityConflict.SceneConflict>(comp.state.value.entityConflict)

		val error = comp.resolveConflict(conflict.serverEntity)
		advanceUntilIdle()
		return error to uploaded
	}

	@Test
	fun `A group resolves with a name exactly filling its directory name`() = runTest(mainTestDispatcher) {
		// Third child of group 2: "0~<name>~3" is exactly 255 bytes; as a scene file it would be 258.
		val server = serverScene.copy(sceneType = ApiSceneType.Group, name = "n".repeat(255 - "0~~3".length))

		val (error, uploaded) = resolveWithServer(server)

		assertNull(error)
		assertEquals(server.name, assertIs<ApiProjectEntity.SceneEntity>(uploaded.single()).name)
	}

	@Test
	fun `A group whose directory name is one byte past the limit is refused`() = runTest(mainTestDispatcher) {
		val server = serverScene.copy(sceneType = ApiSceneType.Group, name = "n".repeat(255 - "0~~3".length + 1))

		val (error, uploaded) = resolveWithServer(server)

		assertNotNull(assertIs<ProjectSynchronization.EntityMergeError.SceneMergeError>(error).nameError)
		assertTrue(uploaded.isEmpty())
	}

	@Test
	fun `An archived scene resolves with a name exactly filling its archived file name`() = runTest(mainTestDispatcher) {
		// "<name>~3.md" is exactly 255 bytes; with an order prefix it would be 257.
		val server = serverScene.copy(archived = true, path = emptyList(), name = "n".repeat(255 - "~3.md".length))

		val (error, uploaded) = resolveWithServer(server)

		assertNull(error)
		assertEquals(server.name, assertIs<ApiProjectEntity.SceneEntity>(uploaded.single()).name)
	}

	@Test
	fun `An archived scene whose archived file name is one byte past the limit is refused`() = runTest(mainTestDispatcher) {
		val server = serverScene.copy(archived = true, path = emptyList(), name = "n".repeat(255 - "~3.md".length + 1))

		val (error, uploaded) = resolveWithServer(server)

		assertNotNull(assertIs<ProjectSynchronization.EntityMergeError.SceneMergeError>(error).nameError)
		assertTrue(uploaded.isEmpty())
	}

	private companion object {
		// Within the input length and what a file can hold, past the bytes a typed name may take.
		val OVER_BUDGET_NAME = "名".repeat(70)
	}
}
