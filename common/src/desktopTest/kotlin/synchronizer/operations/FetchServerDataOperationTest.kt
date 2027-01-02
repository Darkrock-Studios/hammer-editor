package synchronizer.operations

import PROJECT_1_NAME
import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataRepository
import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.base.http.ApiErrorCode
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.BeginProjectsSyncResponse
import com.darkrockstudios.apps.hammer.base.http.CreateProjectResponse
import com.darkrockstudios.apps.hammer.base.http.HttpResponseError
import com.darkrockstudios.apps.hammer.base.http.createJsonSerializer
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.ProjectsDirectory
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.globalsettings.ServerSettings
import com.darkrockstudios.apps.hammer.common.data.id.datasources.EncyclopediaIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.ImageIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.NotesIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.SceneDraftIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.SceneIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.TimeLineEventIdDatasource
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectOwner
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.AccountSessionLock
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.AccountSyncDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.*
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.FetchServerDataOperation
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.ProjectAdoptConflictException
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.ProjectDeletedElsewhereException
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.ProjectNeedsAccountSyncException
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.ProjectNoLongerSharedException
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.ProjectSyncBusyException
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.common.server.HttpFailureException
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import com.darkrockstudios.apps.hammer.common.server.ServerProjectsApi
import getProjectDef
import io.ktor.http.HttpStatusCode
import io.mockk.just
import io.mockk.Runs
import io.mockk.MockKAnnotations
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okio.IOException
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import synchronizer.MockSynchronizers
import synchronizer.addSynchronizers
import utils.BaseTest
import utils.TestStrRes
import utils.sharedFlow
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Duration

class FetchServerDataOperationTest : BaseTest() {

	private lateinit var mockSynchronizers: MockSynchronizers

	@MockK(relaxed = true)
	private lateinit var globalSettingsStore: GlobalSettingsStore

	@MockK(relaxed = true)
	private lateinit var serverProjectApi: ServerProjectApi

	@MockK(relaxed = true)
	private lateinit var projectsRepository: ProjectsRepository

	@MockK(relaxed = true)
	private lateinit var projectDataRepository: ProjectDataRepository

	@MockK
	private lateinit var projectCreateResolver: ProjectCreateResolver

	@MockK
	private lateinit var syncJournal: SyncJournal

	private lateinit var strRes: TestStrRes

	/** What [syncJournal] holds, as the real one holds it on disk. */
	private var storedJournal: ProjectSynchronizationData = projectData

	@BeforeEach
	override fun setup() {
		super.setup()
		MockKAnnotations.init(this)
		every { projectsRepository.getOwner(any()) } returns null
		every { syncJournal.clearSyncBaseline() } just Runs
		coEvery { syncJournal.update(any()) } coAnswers {
			storedJournal = firstArg<(ProjectSynchronizationData) -> ProjectSynchronizationData>()(storedJournal)
			storedJournal
		}

		strRes = TestStrRes()
		mockSynchronizers = MockSynchronizers(false)
	}

	private fun configureKoin(projectDef: ProjectDef) {
		setupKoin(module {
			scope<ProjectDefScope> {
				scoped<ProjectDef> { projectDef }

				addSynchronizers(mockSynchronizers)

				scoped<SceneIdDatasource> { mockk() }
				scoped<NotesIdDatasource> { mockk() }
				scoped<EncyclopediaIdDatasource> { mockk() }
				scoped<TimeLineEventIdDatasource> { mockk() }
				scoped<SceneDraftIdDatasource> { mockk() }
				scoped<ImageIdDatasource> { mockk() }
			}
		})
	}

	private fun createOperation(
		projectDef: ProjectDef,
		resolver: ProjectCreateResolver = projectCreateResolver,
		journal: () -> SyncJournal = { syncJournal },
	): FetchServerDataOperation {
		configureKoin(projectDef)
		return FetchServerDataOperation(
			projectDef = projectDef,
			strRes = strRes,
			globalSettingsStore = globalSettingsStore,
			projectCreateResolver = resolver,
			projectDataRepository = projectDataRepository,
			syncJournal = journal(),
			serverProjectApi = serverProjectApi,
		)
	}

	@Test
	fun `Golden Path`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))

		coEvery {
			serverProjectApi.beginProjectSync(
				any(),
				any(),
				any(),
				any()
			)
		} returns Result.success(beganResponse)
		coEvery { globalSettingsStore.serverSettingsUpdates } returns sharedFlow {
			emit(
				mockk<ServerSettings>().apply {
					every { userId } returns 1L
				}
			)
		}

		val onProgress = mockk<suspend (Float, SyncLogMessage?) -> Unit>(relaxed = true)
		val onLog = mockk<OnSyncLog>(relaxed = true)
		val onConflict = mockk<EntityConflictHandler<ApiProjectEntity>>(relaxed = true)
		val onComplete = mockk<suspend (Boolean) -> Unit>(relaxed = true)

		val initialState = FetchLocalDataState(
			onlyNew = false,
			clientSyncData = projectData,
			entityState = entityState,
		)
		val result = op.execute(
			state = initialState,
			onProgress = onProgress,
			onLog = onLog,
			onConflict = onConflict,
			onComplete = onComplete,
		)

		assertTrue(isSuccess(result))
		val data = result.data
		assertIs<FetchServerDataState>(data)

		// Journaled as soon as the session begins, so a sync stopped any time after can end it.
		val journaled = projectData.copy(currentSyncId = beganResponse.syncId)
		assertEquals(journaled, storedJournal)
		assertEquals(
			FetchServerDataState(
				onlyNew = false,
				clientSyncData = journaled,
				entityState = entityState,
				serverSyncData = beganResponse
			),
			data
		)
		// The request carries the settings userId, the project id, and the local entity state.
		coVerify { serverProjectApi.beginProjectSync(1L, projId, entityState, false) }
	}

	@Test
	fun `Beginning the session keeps what was journaled while it was requested`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val ffs = FakeFileSystem()
		ffs.createDirectories(projectDef.path.toOkioPath())
		val journalFile = SyncJournalDatasource(projectDef, ffs, createJsonSerializer())
		lateinit var journal: SyncJournal
		val op = createOperation(projectDef) {
			SyncJournal(projectDef, mockk { every { hasServer } returns true }, mockk(), journalFile)
				.also { journal = it }
		}
		journalFile.saveSyncData(projectData)
		stubSettings()
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } coAnswers {
			journal.markEntityAsDirty(5)
			journal.recordNewId(12)
			Result.success(beganResponse)
		}

		val result = execute(op)

		assertTrue(isSuccess(result))
		val stored = assertNotNull(journalFile.loadSyncDataOrNull())
		assertEquals(beganResponse.syncId, stored.currentSyncId)
		assertEquals(listOf(1, 3, 11, 5), stored.dirty.map { it.id })
		assertEquals(listOf(11, 12), stored.newIds)
		val data = assertIs<FetchServerDataState>(result.data)
		assertEquals(projectData.copy(currentSyncId = beganResponse.syncId), data.clientSyncData)
	}

	@Test
	fun `Handle Failure`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))

		coEvery { globalSettingsStore.serverSettingsUpdates } returns sharedFlow {
			emit(
				mockk<ServerSettings>().apply {
					every { userId } returns 1L
				}
			)
		}
		coEvery {
			serverProjectApi.beginProjectSync(
				any(),
				any(),
				any(),
				any()
			)
		} returns Result.failure(Exception("Test Failure"))

		val onProgress = mockk<suspend (Float, SyncLogMessage?) -> Unit>(relaxed = true)
		val onLog = mockk<OnSyncLog>(relaxed = true)
		val onConflict = mockk<EntityConflictHandler<ApiProjectEntity>>(relaxed = true)
		val onComplete = mockk<suspend (Boolean) -> Unit>(relaxed = true)

		val initialState = FetchLocalDataState(
			onlyNew = false,
			clientSyncData = projectData,
			entityState = entityState,
		)
		val result = op.execute(
			state = initialState,
			onProgress = onProgress,
			onLog = onLog,
			onConflict = onConflict,
			onComplete = onComplete,
		)

		assertFalse(isSuccess(result))
	}

	@Test
	fun `A generic failure does not recreate the project`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))

		stubSettings()
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returns
			Result.failure(Exception("Test Failure"))

		val result = execute(op)

		assertFalse(isSuccess(result))
		// Only a 410 proves the server lacks the project; a transient failure must not create it.
		coVerify(exactly = 0) { projectCreateResolver.createInOwnSession(any()) }
	}

	@Test
	fun `A 410 Gone recreates the project under its id and retries with a cleared baseline`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val ffs = FakeFileSystem()
		ffs.createDirectories(projectDef.path.toOkioPath())
		val journalFile = SyncJournalDatasource(projectDef, ffs, createJsonSerializer())
		val op = createOperation(projectDef) {
			SyncJournal(projectDef, mockk { every { hasServer } returns true }, mockk(), journalFile)
		}
		journalFile.saveSyncData(projectData.copy(syncedHashes = mapOf(1 to "hash-1"), cachedProjectHash = "cached", cachedBagHash = "cached"))
		val clearedJournal = projectData.copy(
			lastSync = Instant.DISTANT_PAST,
			dirty = projectData.dirty.map { it.copy(originalHash = null) },
		)

		stubSettings()
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returnsMany
			listOf(Result.failure(gone()), Result.success(beganResponse))
		coEvery { projectCreateResolver.createInOwnSession(projectDef) } returns
			ServerCreateOutcome.Created(
				projectDef.id,
				projectDef.name,
				groupId = null,
				alreadyExisted = false,
				reminted = false,
			)

		val result = execute(op)

		assertTrue(isSuccess(result))
		val data = assertIs<FetchServerDataState>(result.data)
		// The old baseline described a server copy that no longer exists.
		coVerify { projectDataRepository.clearSyncBaseline() }
		val began = clearedJournal.copy(currentSyncId = beganResponse.syncId)
		assertEquals(began, journalFile.loadSyncDataOrNull())
		assertEquals(began, data.clientSyncData)
		coVerify(exactly = 2) { serverProjectApi.beginProjectSync(1L, projId, entityState, false) }
	}

	@Test
	fun `A bag changed since the entities were hashed stays newer than the snapshot when the project is recreated`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val ffs = FakeFileSystem()
		ffs.createDirectories(projectDef.path.toOkioPath())
		val journalFile = SyncJournalDatasource(projectDef, ffs, createJsonSerializer())
		val op = createOperation(projectDef) {
			SyncJournal(projectDef, mockk { every { hasServer } returns true }, mockk(), journalFile)
		}
		val changedSince = Instant.fromEpochSeconds(1_800_000_000)
		journalFile.saveSyncData(projectData.copy(bagChangedAt = changedSince))
		stubSettings()
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returnsMany
			listOf(Result.failure(gone()), Result.success(beganResponse))
		coEvery { projectCreateResolver.createInOwnSession(projectDef) } returns
			ServerCreateOutcome.Created(
				projectDef.id,
				projectDef.name,
				groupId = null,
				alreadyExisted = true,
				reminted = false,
			)

		val result = execute(op)

		assertTrue(isSuccess(result))
		// Equal times would tell finalize that this sync has sent the change.
		assertEquals(projectData.bagChangedAt, assertIs<FetchServerDataState>(result.data).clientSyncData.bagChangedAt)
		assertEquals(changedSince, journalFile.loadSyncDataOrNull()?.bagChangedAt)
	}

	@Test
	fun `A 410 whose create needs account sync fails without retrying`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val op = createOperation(projectDef)
		val logs = mutableListOf<SyncLogMessage>()

		stubSettings()
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returns Result.failure(gone())
		coEvery { projectCreateResolver.createInOwnSession(projectDef) } returns ServerCreateOutcome.NeedsAccountSync

		val result = execute(op) { logs.add(it) }

		assertFalse(isSuccess(result))
		assertIs<ProjectNeedsAccountSyncException>(result.exception)
		assertTrue(logs.any { it.level == SyncLogLevel.WARN })
		coVerify(exactly = 1) { serverProjectApi.beginProjectSync(any(), any(), any(), any()) }
		coVerify(exactly = 0) { projectDataRepository.clearSyncBaseline() }
	}

	@Test
	fun `A 410 for a project deleted elsewhere fails without retrying`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val op = createOperation(projectDef)

		stubSettings()
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returns Result.failure(gone())
		coEvery { projectCreateResolver.createInOwnSession(projectDef) } returns ServerCreateOutcome.DeletedElsewhere
		val logs = mutableListOf<SyncLogMessage>()

		val result = execute(op) { logs.add(it) }

		assertFalse(isSuccess(result))
		assertIs<ProjectDeletedElsewhereException>(result.exception)
		assertTrue(logs.any { it.level == SyncLogLevel.WARN })
		coVerify(exactly = 1) { serverProjectApi.beginProjectSync(any(), any(), any(), any()) }
		coVerify(exactly = 0) { projectDataRepository.clearSyncBaseline() }
	}

	@Test
	fun `A second 410 fails rather than looping`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val op = createOperation(projectDef)

		stubSettings()
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returns Result.failure(gone())
		coEvery { projectCreateResolver.createInOwnSession(projectDef) } returns
			ServerCreateOutcome.Created(
				projectDef.id,
				projectDef.name,
				groupId = null,
				alreadyExisted = false,
				reminted = false,
			)
		coEvery { syncJournal.loadSyncData() } returns projectData

		val result = execute(op)

		assertFalse(isSuccess(result))
		coVerify(exactly = 1) { projectCreateResolver.createInOwnSession(any()) }
		coVerify(exactly = 2) { serverProjectApi.beginProjectSync(any(), any(), any(), any()) }
	}

	@Test
	fun `A 410 for a never-synced project creates it under its own id`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val serverProjectsApi = stubResolverSession()
		val op = createOperation(projectDef, ProjectCreateResolver(serverProjectsApi, projectsRepository, accountSyncDatasource(), AccountSessionLock()))
		val logs = mutableListOf<SyncLogMessage>()

		stubSettings()
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returnsMany
			listOf(Result.failure(gone()), Result.success(beganResponse))
		coEvery { serverProjectsApi.createProject(projectDef.name, projId, SYNC_ID) } returns
			Result.success(CreateProjectResponse(projId, alreadyExisted = false))
		coEvery { syncJournal.loadSyncData() } returns projectData

		val result = execute(op) { logs.add(it) }

		assertTrue(isSuccess(result))
		assertTrue(logs.any { it.level == SyncLogLevel.INFO })
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
		coVerify { serverProjectsApi.endProjectsSync(SYNC_ID) }
	}

	@Test
	fun `A 410 an older server matches to a same-named project fails for account sync to adopt it`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val serverProjectsApi = stubResolverSession()
		val op = createOperation(projectDef, ProjectCreateResolver(serverProjectsApi, projectsRepository, accountSyncDatasource(), AccountSessionLock()))
		val serverId = ProjectId("server-id")
		val logs = mutableListOf<SyncLogMessage>()

		stubSettings()
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returns Result.failure(gone())
		coEvery { serverProjectsApi.createProject(projectDef.name, projId, SYNC_ID) } returns
			Result.success(CreateProjectResponse(serverId, alreadyExisted = true))

		val result = execute(op) { logs.add(it) }

		assertFalse(isSuccess(result))
		assertIs<ProjectNeedsAccountSyncException>(result.exception)
		assertTrue(logs.any { it.level == SyncLogLevel.WARN })
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
		coVerify(exactly = 0) { projectDataRepository.clearSyncBaseline() }
		coVerify(exactly = 1) { serverProjectApi.beginProjectSync(any(), any(), any(), any()) }
		coVerify { serverProjectsApi.endProjectsSync(SYNC_ID) }
	}

	@Test
	fun `A 410 whose name the server holds fails for account sync to rename it aside`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val serverProjectsApi = stubResolverSession()
		val op = createOperation(projectDef, ProjectCreateResolver(serverProjectsApi, projectsRepository, accountSyncDatasource(), AccountSessionLock()))
		val logs = mutableListOf<SyncLogMessage>()

		stubSettings()
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returns Result.failure(gone())
		coEvery { serverProjectsApi.createProject(projectDef.name, projId, SYNC_ID) } returns
			Result.failure(conflict(ApiErrorCode.PROJECT_NAME_TAKEN))

		val result = execute(op) { logs.add(it) }

		assertFalse(isSuccess(result))
		assertIs<ProjectNeedsAccountSyncException>(result.exception)
		coVerify(exactly = 1) { serverProjectsApi.createProject(any(), any(), any()) }
		coVerify(exactly = 0) { projectsRepository.renameProject(any(), any(), any()) }
		coVerify { serverProjectsApi.endProjectsSync(SYNC_ID) }
	}

	@Test
	fun `A 410 whose id another account holds fails without re-minting`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val serverProjectsApi = stubResolverSession()
		val op = createOperation(projectDef, ProjectCreateResolver(serverProjectsApi, projectsRepository, accountSyncDatasource(), AccountSessionLock()))
		val logs = mutableListOf<SyncLogMessage>()

		stubSettings()
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returns Result.failure(gone())
		coEvery { serverProjectsApi.createProject(projectDef.name, projId, SYNC_ID) } returns
			Result.failure(conflict(ApiErrorCode.PROJECT_ID_TAKEN))

		val result = execute(op) { logs.add(it) }

		assertFalse(isSuccess(result))
		assertIs<ProjectNeedsAccountSyncException>(result.exception)
		assertTrue(logs.any { it.level == SyncLogLevel.WARN })
		coVerify(exactly = 1) { serverProjectsApi.createProject(any(), any(), any()) }
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
		coVerify(exactly = 0) { projectDataRepository.clearSyncBaseline() }
		coVerify(exactly = 1) { serverProjectApi.beginProjectSync(any(), any(), any(), any()) }
		coVerify { serverProjectsApi.endProjectsSync(SYNC_ID) }
	}

	@Test
	fun `A 410 does not adopt a server id another local project holds`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val serverProjectsApi = stubResolverSession()
		val op = createOperation(projectDef, ProjectCreateResolver(serverProjectsApi, projectsRepository, accountSyncDatasource(), AccountSessionLock()))
		val heldId = ProjectId("held-id")
		val logs = mutableListOf<SyncLogMessage>()

		stubSettings()
		every { projectsRepository.findProject(heldId) } returns getProjectDef(PROJECT_1_NAME)
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returns Result.failure(gone())
		coEvery { serverProjectsApi.createProject(projectDef.name, projId, SYNC_ID) } returns
			Result.success(CreateProjectResponse(heldId, alreadyExisted = true))

		val result = execute(op) { logs.add(it) }

		assertFalse(isSuccess(result))
		assertIs<ProjectAdoptConflictException>(result.exception)
		assertTrue(logs.any { it.level == SyncLogLevel.WARN })
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
		coVerify(exactly = 0) { projectDataRepository.clearSyncBaseline() }
		coVerify(exactly = 1) { serverProjectApi.beginProjectSync(any(), any(), any(), any()) }
		coVerify { serverProjectsApi.endProjectsSync(SYNC_ID) }
	}

	@Test
	fun `A 410 for a shared project never creates it`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val serverProjectsApi = stubResolverSession()
		val op = createOperation(projectDef, ProjectCreateResolver(serverProjectsApi, projectsRepository, accountSyncDatasource(), AccountSessionLock()))
		every { projectsRepository.getOwner(projectDef) } returns ProjectOwner(7L, "Alice")

		stubSettings()
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returns Result.failure(gone())

		val result = execute(op) {}

		assertFalse(isSuccess(result))
		assertIs<ProjectNoLongerSharedException>(result.exception)
		coVerify(exactly = 0) { serverProjectsApi.beginProjectsSync() }
		coVerify(exactly = 0) { serverProjectsApi.createProject(any(), any(), any(), any()) }
	}

	@Test
	fun `A 410 whose create fails fails the sync and ends the session`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val serverProjectsApi = stubResolverSession()
		val op = createOperation(projectDef, ProjectCreateResolver(serverProjectsApi, projectsRepository, accountSyncDatasource(), AccountSessionLock()))
		val logs = mutableListOf<SyncLogMessage>()

		stubSettings()
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returns Result.failure(gone())
		coEvery { serverProjectsApi.createProject(projectDef.name, projId, SYNC_ID) } returns
			Result.failure(Exception("Server error"))

		val result = execute(op) { logs.add(it) }

		assertFalse(isSuccess(result))
		assertTrue(logs.any { it.level == SyncLogLevel.ERROR })
		coVerify(exactly = 0) { projectDataRepository.clearSyncBaseline() }
		coVerify(exactly = 1) { serverProjectApi.beginProjectSync(any(), any(), any(), any()) }
		coVerify { serverProjectsApi.endProjectsSync(SYNC_ID) }
	}

	@Test
	fun `A busy project fails at once as busy, carrying the server's Retry-After`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))

		stubSettings()
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returns
			Result.failure(busy(retryAfter = 7.seconds))

		val result = execute(op)

		assertFalse(isSuccess(result))
		val busy = assertIs<ProjectSyncBusyException>(result.exception)
		assertEquals(7.seconds, busy.retryAfter)
		// The wait belongs to the synchronizer, outside the sync gate, with fresh local data after it.
		coVerify(exactly = 1) { serverProjectApi.beginProjectSync(any(), any(), any(), any()) }
		assertEquals(0L, testScheduler.currentTime)
		// Busy proves nothing about the server copy: the baseline and the project stay as they are.
		coVerify(exactly = 0) { projectDataRepository.clearSyncBaseline() }
		coVerify(exactly = 0) { projectCreateResolver.createInOwnSession(any()) }
	}

	@Test
	fun `A conflict that is not busy is not reported as busy`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))

		stubSettings()
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returns
			Result.failure(conflict(ApiErrorCode.NOT_MEMBER))

		val result = execute(op)

		assertFalse(isSuccess(result))
		assertFalse(result.exception is ProjectSyncBusyException)
		coVerify(exactly = 1) { serverProjectApi.beginProjectSync(any(), any(), any(), any()) }
	}

	private fun accountSyncDatasource() = AccountSyncDatasource(
		FakeFileSystem(),
		createJsonSerializer(),
		ProjectsDirectory { "/projects".toPath().toHPath() },
	)

	private fun stubResolverSession(): ServerProjectsApi {
		every { projectsRepository.findProject(any<ProjectId>()) } returns null
		return mockk<ServerProjectsApi>().also { api ->
			coEvery { api.beginProjectsSync() } returns
				Result.success(BeginProjectsSyncResponse(SYNC_ID, emptySet(), emptySet()))
			coEvery { api.endProjectsSync(SYNC_ID) } returns Result.success("ok")
		}
	}

	private fun conflict(errorCode: String) = HttpFailureException(
		statusCode = HttpStatusCode.Conflict,
		error = HttpResponseError(error = "Conflict", displayMessage = "nope", errorCode = errorCode),
	)

	private fun busy(retryAfter: Duration? = null) = HttpFailureException(
		statusCode = HttpStatusCode.Conflict,
		error = HttpResponseError(error = "Busy", displayMessage = "busy", errorCode = ApiErrorCode.PROJECT_SYNC_IN_PROGRESS),
		retryAfter = retryAfter,
	)

	private fun gone() = HttpFailureException(
		statusCode = HttpStatusCode.Gone,
		error = HttpResponseError(error = "Project Not Found", displayMessage = "Project does not exist"),
	)

	private suspend fun stubSettings() {
		coEvery { globalSettingsStore.serverSettingsUpdates } returns sharedFlow {
			emit(
				mockk<ServerSettings>().apply {
					every { userId } returns 1L
				}
			)
		}
	}

	private suspend fun execute(
		op: FetchServerDataOperation,
		onLog: OnSyncLog = mockk(relaxed = true),
	) = op.execute(
		state = FetchLocalDataState(
			onlyNew = false,
			clientSyncData = projectData,
			entityState = entityState,
		),
		onProgress = mockk(relaxed = true),
		onLog = onLog,
		onConflict = mockk(relaxed = true),
		onComplete = mockk(relaxed = true),
	)

	private companion object {
		const val SYNC_ID = "test-sync-id"
	}

	@Test
	fun `A session the journal can't record is ended`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val op = createOperation(projectDef)
		stubSettings()
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returns Result.success(beganResponse)
		coEvery { syncJournal.update(any()) } throws IOException("disk full")
		coEvery { serverProjectApi.endProjectSync(any(), any(), any(), any(), any()) } returns Result.success("ok")

		assertFailsWith<IOException> { execute(op) }

		coVerify { serverProjectApi.endProjectSync(1L, projId, beganResponse.syncId, null, null) }
	}

	@Test
	fun `A session the journal can't record fails with the journal's error even if ending it fails`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val op = createOperation(projectDef)
		stubSettings()
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returns Result.success(beganResponse)
		coEvery { syncJournal.update(any()) } throws IOException("disk full")
		coEvery { serverProjectApi.endProjectSync(any(), any(), any(), any(), any()) } throws IllegalStateException("offline")

		val thrown = assertFailsWith<IOException> { execute(op) }

		assertEquals("disk full", thrown.message)
	}
}
