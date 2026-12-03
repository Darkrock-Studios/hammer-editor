package synchronizer

import com.darkrockstudios.apps.hammer.common.data.isSuccess
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Duration
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.launch
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.ProjectSyncBusyException
import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.base.http.ApiErrorCode
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.HttpResponseError
import com.darkrockstudios.apps.hammer.common.data.CResult
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectOwner
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.AccountSessionLock
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.SharedProjectParker
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.*
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.*
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.server.HttpFailureException
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import com.darkrockstudios.apps.hammer.common.util.StrRes
import com.darkrockstudios.apps.hammer.sync_log_account_project_parked
import com.darkrockstudios.apps.hammer.sync_log_project_sync_disabled
import com.darkrockstudios.apps.hammer.sync_log_session_invalid
import getProjectDef
import io.ktor.http.*
import io.mockk.MockKAnnotations
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.mockk
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.yield
import kotlin.time.Clock
import kotlin.time.Instant
import com.darkrockstudios.apps.hammer.common.data.globalsettings.ServerSettings
import kotlinx.coroutines.test.runCurrent
import okio.IOException
import synchronizer.operations.beganResponse
import synchronizer.operations.collatedIds
import synchronizer.operations.entityState
import synchronizer.operations.produceEntityHash
import synchronizer.operations.projectData
import utils.sharedFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import utils.BaseTest
import utils.RecordingStrRes
import utils.TestStrRes
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ClientProjectSynchronizerTest : BaseTest() {

	private lateinit var strRes: StrRes

	@MockK(relaxed = true)
	private lateinit var syncJournal: SyncJournal

	@MockK(relaxed = true)
	private lateinit var entitySynchronizers: EntitySynchronizers

	@MockK(relaxed = true)
	private lateinit var globalSettingsStore: GlobalSettingsStore

	@MockK(relaxed = true)
	private lateinit var serverProjectApi: ServerProjectApi

	private lateinit var mockSynchronizers: MockSynchronizers

	private val syncGate = ProjectSyncGateRepository()

	private val projectsRepository = mockk<ProjectsRepository> {
		every { isSyncEnabled(any()) } returns true
		every { getOwner(any()) } returns null
	}

	private val parker = mockk<SharedProjectParker>()

	private val idAllocator = mockk<IdAllocator>(relaxed = true)

	private val syncStatisticsRefresher = mockk<SyncStatisticsRefresher>(relaxed = true)

	@MockK
	private lateinit var prepareForSyncOperation: PrepareForSyncOperation

	@MockK
	private lateinit var fetchLocalDataOperation: FetchLocalDataOperation

	@MockK
	private lateinit var fetchServerDataOperation: FetchServerDataOperation

	@MockK
	private lateinit var collateIdsOperation: CollateIdsOperation

	@MockK
	private lateinit var backupOperation: BackupOperation

	@MockK
	private lateinit var idConflictResolutionOperation: IdConflictResolutionOperation

	@MockK
	private lateinit var entityDeleteOperation: EntityDeleteOperation

	@MockK
	private lateinit var entityTransferOperation: EntityTransferOperation

	@MockK
	private lateinit var writingActivitySyncOperation: WritingActivitySyncOperation

	@MockK
	private lateinit var projectDataSyncOperation: ProjectDataSyncOperation

	@MockK
	private lateinit var finalizeSyncOperation: FinalizeSyncOperation

	@BeforeEach
	override fun setup() {
		super.setup()
		MockKAnnotations.init(this)

		mockSynchronizers = MockSynchronizers(false)
		strRes = TestStrRes()
	}

	private fun configureKoin(projectDef: ProjectDef) {
		setupKoin(module {
			scope<ProjectDefScope> {
				scoped<ProjectDef> { projectDef }

				addSynchronizers(mockSynchronizers)

				factory { prepareForSyncOperation }
				factory { fetchLocalDataOperation }
				factory { fetchServerDataOperation }
				factory { collateIdsOperation }
				factory { backupOperation }
				factory { idConflictResolutionOperation }
				factory { entityDeleteOperation }
				factory { entityTransferOperation }
				factory { writingActivitySyncOperation }
				factory { projectDataSyncOperation }
				factory { finalizeSyncOperation }
			}
		})
	}

	private fun createProjectSync(projectDef: ProjectDef): ClientProjectSynchronizer {
		configureKoin(projectDef)
		return ClientProjectSynchronizer(
			projectDef = projectDef,
			entitySynchronizers = entitySynchronizers,
			strRes = strRes,
			syncJournal = syncJournal,
			globalSettingsStore = globalSettingsStore,
			serverProjectApi = serverProjectApi,
			syncGate = syncGate,
			projectsRepository = projectsRepository,
			parker = parker,
			sessionLock = AccountSessionLock(),
			idAllocator = idAllocator,
			syncStatisticsRefresher = syncStatisticsRefresher,
		)
	}

	private fun succeedEveryOperation(): CResult<SyncOperationState> {
		val result = CResult.success(mockk<SyncOperationState>(relaxed = true))
		listOf(
			prepareForSyncOperation,
			fetchLocalDataOperation,
			fetchServerDataOperation,
			collateIdsOperation,
			backupOperation,
			idConflictResolutionOperation,
			projectDataSyncOperation,
			entityDeleteOperation,
			entityTransferOperation,
			writingActivitySyncOperation,
			finalizeSyncOperation,
		).forEach { operation ->
			coEvery { operation.execute(any(), any(), any(), any(), any()) } returns result
		}
		return result
	}

	private suspend fun ClientProjectSynchronizer.syncQuietly(): Boolean = sync(
		onProgress = { _, _ -> },
		onLog = {},
		onConflict = mockk(relaxed = true),
		onComplete = {},
		onUnauthorized = {},
	)

	@Test
	fun `Sync refuses a project with sync off without contacting the server`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val syncer = createProjectSync(projectDef)
		succeedEveryOperation()
		every { projectsRepository.isSyncEnabled(projectDef) } returns false

		assertFalse(syncer.syncQuietly())
		coVerify(exactly = 0) { prepareForSyncOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 0) { serverProjectApi.endProjectSync(any(), any(), any(), any(), any()) }
	}

	@Test
	fun `A parked shared project is refused as no longer shared, not as turned off`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val recording = RecordingStrRes()
		strRes = recording
		val syncer = createProjectSync(projectDef)
		every { projectsRepository.isSyncEnabled(projectDef) } returns false
		every { projectsRepository.getOwner(projectDef) } returns ProjectOwner(7L, "Alice")

		assertFalse(syncer.syncQuietly())
		assertTrue(Res.string.sync_log_account_project_parked in recording.requested)
		assertFalse(Res.string.sync_log_project_sync_disabled in recording.requested)
	}

	@Test
	fun `A sync whose session the server no longer has says so, once`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val recording = RecordingStrRes()
		strRes = recording
		val syncer = createProjectSync(projectDef)
		succeedEveryOperation()
		journalWithOpenSession()
		val sessionGone = HttpFailureException(
			HttpStatusCode.BadRequest,
			HttpResponseError(error = "Invalid Sync ID", displayMessage = "nope", errorCode = ApiErrorCode.SYNC_SESSION_INVALID),
		)
		coEvery { entityTransferOperation.execute(any(), any(), any(), any(), any()) } throws sessionGone
		val logs = mutableListOf<SyncLogMessage>()

		assertFalse(syncer.sync({ _, _ -> }, { logs += it }, mockk(relaxed = true), {}, onUnauthorized = {}))

		assertEquals(1, logs.count { it.level == SyncLogLevel.ERROR })
		assertEquals(1, recording.requested.count { it == Res.string.sync_log_session_invalid })
	}

	@Test
	fun `A project route refusing a shared project parks it`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val syncer = createProjectSync(projectDef)
		succeedEveryOperation()
		coEvery { parker.park(projectDef) } returns true
		val notMember = HttpFailureException(
			HttpStatusCode.Forbidden,
			HttpResponseError(error = "Forbidden", displayMessage = "nope", errorCode = ApiErrorCode.NOT_MEMBER),
		)
		coEvery { fetchServerDataOperation.execute(any(), any(), any(), any(), any()) } returns CResult.failure(notMember)
		val logs = mutableListOf<SyncLogMessage>()

		assertFalse(syncer.sync({ _, _ -> }, { logs += it }, mockk(relaxed = true), {}, onUnauthorized = {}))

		coVerify { parker.park(projectDef) }
		assertTrue(logs.any { it.level == SyncLogLevel.WARN })
		coVerify(exactly = 0) { entityTransferOperation.execute(any(), any(), any(), any(), any()) }
	}

	@Test
	fun `A shared project the server no longer knows is parked`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val syncer = createProjectSync(projectDef)
		succeedEveryOperation()
		coEvery { parker.park(projectDef) } returns true
		coEvery { fetchServerDataOperation.execute(any(), any(), any(), any(), any()) } returns
			CResult.failure(ProjectNoLongerSharedException(projectDef.name))

		assertFalse(syncer.syncQuietly())

		coVerify { parker.park(projectDef) }
	}

	@Test
	fun `Other failures park nothing`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val syncer = createProjectSync(projectDef)
		succeedEveryOperation()
		coEvery { fetchServerDataOperation.execute(any(), any(), any(), any(), any()) } returns
			CResult.failure(IllegalStateException("boom"))

		assertFalse(syncer.syncQuietly())

		coVerify(exactly = 0) { parker.park(any()) }
	}

	@Test
	fun `A failed sync is still reported as over if refreshing the next id fails`() = runTest {
		val syncer = createProjectSync(getProjectDef(PROJECT_2_NAME))
		succeedEveryOperation()
		coEvery { entityTransferOperation.execute(any(), any(), any(), any(), any()) } returns
			CResult.failure(IllegalStateException("boom"))
		coEvery { idAllocator.findNextId() } throws IllegalStateException("unreadable")
		val completions = mutableListOf<Boolean>()

		assertFalse(syncer.sync({ _, _ -> }, {}, mockk(relaxed = true), { completions += it }, onUnauthorized = {}))

		assertEquals(listOf(false), completions)
	}

	@Test
	fun `Sync waits for a write in progress on the project`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val syncer = createProjectSync(projectDef)
		succeedEveryOperation()
		assertTrue(syncGate.beginWrite(projectDef))

		val sync = async { syncer.syncQuietly() }
		runCurrent()
		coVerify(exactly = 0) { prepareForSyncOperation.execute(any(), any(), any(), any(), any()) }

		syncGate.endWrite(projectDef)
		assertTrue(sync.await())
		coVerify(exactly = 1) { prepareForSyncOperation.execute(any(), any(), any(), any(), any()) }
	}

	@Test
	fun `A write is refused while the project syncs, and admitted after`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val syncer = createProjectSync(projectDef)
		val result = succeedEveryOperation()
		var admittedDuringSync: Boolean? = null
		coEvery { entityTransferOperation.execute(any(), any(), any(), any(), any()) } coAnswers {
			admittedDuringSync = syncGate.beginWrite(projectDef)
			result
		}

		assertTrue(syncer.syncQuietly())

		assertEquals(false, admittedDuringSync)
		assertTrue(syncGate.beginWrite(projectDef))
	}

	private fun busy(retryAfter: Duration? = null): CResult<SyncOperationState> =
		CResult.failure(ProjectSyncBusyException(PROJECT_2_NAME, retryAfter))

	@Test
	fun `A busy project is waited on outside the gate, then synced from the start`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val syncer = createProjectSync(projectDef)
		val ok = succeedEveryOperation()
		coEvery { fetchServerDataOperation.execute(any(), any(), any(), any(), any()) } returnsMany listOf(busy(), ok)
		val waiting = mutableListOf<Boolean>()
		val completions = mutableListOf<Boolean>()

		val success = syncer.sync(
			onProgress = { _, _ -> },
			onLog = {},
			onConflict = mockk(relaxed = true),
			onComplete = { completions += it },
			onUnauthorized = {},
			onWaiting = { waiting += it },
		)

		assertTrue(success)
		assertEquals(5_000L, testScheduler.currentTime)
		// The second attempt starts over, so it reads the local data again.
		coVerify(exactly = 2) { prepareForSyncOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 2) { fetchLocalDataOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 1) { collateIdsOperation.execute(any(), any(), any(), any(), any()) }
		assertEquals(listOf(true, false), waiting)
		// A busy attempt isn't a failure: nothing is reported failed, and no session needs ending.
		assertFalse(false in completions)
		coVerify(exactly = 0) { serverProjectApi.endProjectSync(any(), any(), any(), any(), any()) }
	}

	@Test
	fun `The wait ends once a retry begins, before the rest of the sync runs`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val syncer = createProjectSync(projectDef)
		val ok = succeedEveryOperation()
		coEvery { fetchServerDataOperation.execute(any(), any(), any(), any(), any()) } returnsMany listOf(busy(), ok)
		val waiting = mutableListOf<Boolean>()
		var waitingWhileTransferring: List<Boolean>? = null
		coEvery { entityTransferOperation.execute(any(), any(), any(), any(), any()) } coAnswers {
			waitingWhileTransferring = waiting.toList()
			ok
		}

		val success = syncer.sync(
			onProgress = { _, _ -> },
			onLog = {},
			onConflict = mockk(relaxed = true),
			onComplete = {},
			onUnauthorized = {},
			onWaiting = { waiting += it },
		)

		assertTrue(success)
		assertEquals(listOf(true, false), waitingWhileTransferring)
		assertEquals(listOf(true, false), waiting)
	}

	@Test
	fun `An edit saved during the wait is still dirty after the sync`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val syncer = createProjectSync(projectDef)
		val ok = succeedEveryOperation()
		// A journal on disk: reading the local data takes a copy, and collating saves that copy back,
		// as FetchLocalDataOperation and CollateIdsOperation do with the real journal.
		var dirtyOnDisk = setOf(1)
		var readCopy: Set<Int>? = null
		coEvery { fetchLocalDataOperation.execute(any(), any(), any(), any(), any()) } coAnswers {
			readCopy = dirtyOnDisk
			ok
		}
		coEvery { collateIdsOperation.execute(any(), any(), any(), any(), any()) } coAnswers {
			dirtyOnDisk = checkNotNull(readCopy)
			ok
		}
		coEvery { fetchServerDataOperation.execute(any(), any(), any(), any(), any()) } returnsMany listOf(busy(), ok)

		val sync = launch { assertTrue(syncer.syncQuietly()) }
		advanceTimeBy(1_000)
		runCurrent()

		// Mid-wait: the project isn't held, so an edit is saved and marks entity 4 dirty.
		assertTrue(syncGate.beginWrite(projectDef), "a write must be admitted while the sync waits")
		dirtyOnDisk = dirtyOnDisk + 4
		syncGate.endWrite(projectDef)

		advanceUntilIdle()
		sync.join()
		assertEquals(setOf(1, 4), dirtyOnDisk)
	}

	@Test
	fun `A project still busy after about a minute fails, without ending a session it never began`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val syncer = createProjectSync(projectDef)
		succeedEveryOperation()
		coEvery { fetchServerDataOperation.execute(any(), any(), any(), any(), any()) } returns busy()
		val completions = mutableListOf<Boolean>()

		val success = syncer.sync(
			onProgress = { _, _ -> },
			onLog = {},
			onConflict = mockk(relaxed = true),
			onComplete = { completions += it },
			onUnauthorized = {},
		)

		assertFalse(success)
		coVerify(exactly = 7) { fetchServerDataOperation.execute(any(), any(), any(), any(), any()) }
		assertEquals(65_000L, testScheduler.currentTime)
		assertEquals(listOf(false), completions)
		coVerify(exactly = 0) { collateIdsOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 0) { serverProjectApi.endProjectSync(any(), any(), any(), any(), any()) }
	}

	@Test
	fun `A sync of new entities only doesn't wait on a busy project`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val syncer = createProjectSync(projectDef)
		succeedEveryOperation()
		coEvery { fetchServerDataOperation.execute(any(), any(), any(), any(), any()) } returns busy()

		val success = syncer.sync(
			onProgress = { _, _ -> },
			onLog = {},
			onConflict = mockk(relaxed = true),
			onComplete = {},
			onlyNew = true,
			onUnauthorized = {},
		)

		assertFalse(success)
		coVerify(exactly = 1) { fetchServerDataOperation.execute(any(), any(), any(), any(), any()) }
		assertEquals(0L, testScheduler.currentTime)
	}

	@Test
	fun `Cancelling the sync while it waits still ends the wait`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val syncer = createProjectSync(projectDef)
		succeedEveryOperation()
		coEvery { fetchServerDataOperation.execute(any(), any(), any(), any(), any()) } returns busy()
		val waiting = mutableListOf<Boolean>()

		val sync = launch {
			syncer.sync(
				onProgress = { _, _ -> },
				onLog = {},
				onConflict = mockk(relaxed = true),
				onComplete = {},
				onUnauthorized = {},
				onWaiting = { waiting += it },
			)
		}
		advanceTimeBy(1_000)
		runCurrent()
		sync.cancel()
		sync.join()

		assertEquals(listOf(true, false), waiting)
	}

	/** What [journalWithOpenSession] holds. */
	private lateinit var journalData: ProjectSynchronizationData

	/** A journal holding a begun session, kept in memory as the real one keeps it on disk. */
	private fun journalWithOpenSession(currentSyncId: String? = "sync-id"): () -> ProjectSynchronizationData {
		journalData = ProjectSynchronizationData(
			currentSyncId = currentSyncId,
			lastId = 1,
			newIds = emptyList(),
			lastSync = Instant.fromEpochSeconds(0),
			dirty = emptyList(),
			deletedIds = emptySet(),
		)
		coEvery { syncJournal.loadSyncData() } answers { journalData }
		coEvery { syncJournal.update(any()) } answers {
			journalData = firstArg<(ProjectSynchronizationData) -> ProjectSynchronizationData>()(journalData)
			journalData
		}
		coEvery { serverProjectApi.endProjectSync(any(), any(), any(), any(), any()) } returns Result.success("ok")
		return { journalData }
	}

	@Test
	fun `Cancelling a sync mid-transfer still ends its server session`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val syncer = createProjectSync(projectDef)
		succeedEveryOperation()
		coEvery { entityTransferOperation.execute(any(), any(), any(), any(), any()) } coAnswers { awaitCancellation() }
		val journal = journalWithOpenSession()
		var returned = false

		val sync = launch {
			syncer.sync(
				onProgress = { _, _ -> },
				// Cancellable, as the sync dialog's callbacks are: they hop to the main dispatcher.
				onLog = { yield() },
				onConflict = mockk(relaxed = true),
				onComplete = { yield() },
				onUnauthorized = {},
			)
			returned = true
		}
		runCurrent()
		coVerify(exactly = 1) { entityTransferOperation.execute(any(), any(), any(), any(), any()) }
		sync.cancel()
		sync.join()

		coVerify(exactly = 1) { serverProjectApi.endProjectSync(any(), projectDef.id, "sync-id", null, null) }
		assertEquals(null, journal().currentSyncId)
		assertFalse(returned, "the cancellation must propagate out of sync()")
		// Its stale marks are saved, so the next statistics load recounts.
		coVerify(exactly = 0) { syncStatisticsRefresher.refreshIfStale() }
	}

	@Test
	fun `A log callback that throws doesn't stop a failed sync ending its server session`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val syncer = createProjectSync(projectDef)
		succeedEveryOperation()
		coEvery { entityTransferOperation.execute(any(), any(), any(), any(), any()) } returns
			CResult.failure(IllegalStateException("boom"))
		val journal = journalWithOpenSession()

		runCatching {
			syncer.sync(
				onProgress = { _, _ -> },
				onLog = { error("log callback broke") },
				onConflict = mockk(relaxed = true),
				onComplete = {},
				onUnauthorized = {},
			)
		}

		coVerify(exactly = 1) { serverProjectApi.endProjectSync(any(), projectDef.id, "sync-id", null, null) }
		assertEquals(null, journal().currentSyncId)
	}

	/** Runs the real finalize step, after a transfer that ends with [allSuccess]. */
	private suspend fun finalizeAfterTransfer(
		projectDef: ProjectDef,
		allSuccess: Boolean,
		syncJournalDatasource: SyncJournalDatasource = mockk(relaxed = true),
	) {
		finalizeSyncOperation = FinalizeSyncOperation(
			projectDef = projectDef,
			entitySynchronizers = entitySynchronizers,
			strRes = strRes,
			clock = Clock.System,
			serverProjectApi = serverProjectApi,
			globalSettingsStore = globalSettingsStore,
			syncJournalDatasource = syncJournalDatasource,
			projectDataDatasource = mockk(relaxed = true),
			idAllocator = idAllocator,
			syncStatisticsRefresher = syncStatisticsRefresher,
		)
		coEvery { globalSettingsStore.serverSettingsUpdates } returns sharedFlow {
			emit(mockk<ServerSettings> { every { userId } returns 1L })
		}
		// Nothing was edited during the sync: every entity still hashes as it did at the start.
		coEvery { entitySynchronizers.getLocalEntityHash(any()) } answers { produceEntityHash(firstArg()).hash }
		val transferred = CResult.success(
			EntityTransferState(
				onlyNew = false,
				clientSyncData = projectData,
				entityState = entityState,
				serverSyncData = beganResponse,
				collatedIds = collatedIds,
				maxId = 12,
				newClientIds = listOf(12),
				allSuccess = allSuccess,
			)
		)
		coEvery { entityTransferOperation.execute(any(), any(), any(), any(), any()) } returns transferred
		coEvery { writingActivitySyncOperation.execute(any(), any(), any(), any(), any()) } returns transferred
	}

	@Test
	fun `A sync with a failed entity ends its server session once and reports one failure`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		succeedEveryOperation()
		finalizeAfterTransfer(projectDef, allSuccess = false)
		val syncer = createProjectSync(projectDef)
		val journal = journalWithOpenSession()
		val logs = mutableListOf<SyncLogMessage>()
		val completions = mutableListOf<Boolean>()

		val success = syncer.sync({ _, _ -> }, { logs += it }, mockk(relaxed = true), { completions += it }, onUnauthorized = {})

		assertFalse(success)
		coVerify(exactly = 1) { serverProjectApi.endProjectSync(any(), any(), any(), any(), any()) }
		coVerify(exactly = 1) { serverProjectApi.endProjectSync(any(), projectDef.id, "sync-id", null, null) }
		assertEquals(listOf(false), completions)
		assertEquals(1, logs.count { it.level == SyncLogLevel.ERROR })
		assertEquals(null, journal().currentSyncId)
	}

	@Test
	fun `A sync with a failed entity ends its server session before recounting the statistics once`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		succeedEveryOperation()
		finalizeAfterTransfer(projectDef, allSuccess = false)
		val syncer = createProjectSync(projectDef)
		journalWithOpenSession()

		syncer.syncQuietly()

		coVerifyOrder {
			serverProjectApi.endProjectSync(any(), projectDef.id, "sync-id", null, null)
			syncStatisticsRefresher.refreshIfStale()
		}
		coVerify(exactly = 1) { syncStatisticsRefresher.refreshIfStale() }
	}

	@Test
	fun `A sync whose transfer fails recounts the statistics after ending its server session`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		succeedEveryOperation()
		coEvery { entityTransferOperation.execute(any(), any(), any(), any(), any()) } returns
			CResult.failure(IllegalStateException("boom"))
		val syncer = createProjectSync(projectDef)
		journalWithOpenSession()

		syncer.syncQuietly()

		coVerifyOrder {
			serverProjectApi.endProjectSync(any(), projectDef.id, "sync-id", null, null)
			syncStatisticsRefresher.refreshIfStale()
		}
		coVerify(exactly = 1) { syncStatisticsRefresher.refreshIfStale() }
	}

	@Test
	fun `A recount that throws doesn't stop a failed sync being reported`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		succeedEveryOperation()
		coEvery { entityTransferOperation.execute(any(), any(), any(), any(), any()) } returns
			CResult.failure(IllegalStateException("boom"))
		coEvery { syncStatisticsRefresher.refreshIfStale() } throws IllegalStateException("recount broke")
		val syncer = createProjectSync(projectDef)
		journalWithOpenSession()
		val logs = mutableListOf<SyncLogMessage>()
		val completions = mutableListOf<Boolean>()

		val success = syncer.sync({ _, _ -> }, { logs += it }, mockk(relaxed = true), { completions += it }, onUnauthorized = {})

		assertFalse(success)
		assertEquals(listOf(false), completions)
		assertEquals(1, logs.count { it.level == SyncLogLevel.ERROR })
	}

	@Test
	fun `A cancellation during the recount doesn't stop a failed sync being reported`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		succeedEveryOperation()
		coEvery { entityTransferOperation.execute(any(), any(), any(), any(), any()) } returns
			CResult.failure(IllegalStateException("boom"))
		lateinit var sync: Job
		coEvery { syncStatisticsRefresher.refreshIfStale() } coAnswers {
			sync.cancel()
			yield()
		}
		val syncer = createProjectSync(projectDef)
		journalWithOpenSession()
		val logs = mutableListOf<SyncLogMessage>()
		val completions = mutableListOf<Boolean>()

		sync = launch {
			syncer.sync({ _, _ -> }, { logs += it }, mockk(relaxed = true), { completions += it }, onUnauthorized = {})
		}
		sync.join()

		assertEquals(listOf(false), completions)
		assertEquals(1, logs.count { it.level == SyncLogLevel.ERROR })
	}

	/** Runs the real session-begin step over [journal]; its begin call returns the session "begun-sync-id". */
	private suspend fun beginWithRealFetch(projectDef: ProjectDef, journal: () -> ProjectSynchronizationData) {
		fetchServerDataOperation = FetchServerDataOperation(
			projectDef = projectDef,
			globalSettingsStore = globalSettingsStore,
			serverProjectApi = serverProjectApi,
			projectCreateResolver = mockk(),
			projectDataRepository = mockk(),
			syncJournal = syncJournal,
			strRes = strRes,
		)
		coEvery { globalSettingsStore.serverSettingsUpdates } returns sharedFlow {
			emit(mockk<ServerSettings> { every { userId } returns 1L })
		}
		coEvery { fetchLocalDataOperation.execute(any(), any(), any(), any(), any()) } answers {
			CResult.success(FetchLocalDataState(onlyNew = false, clientSyncData = journal(), entityState = entityState))
		}
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returns
			Result.success(beganResponse.copy(syncId = "begun-sync-id"))
	}

	@Test
	fun `A sync cancelled just after its server session begins ends that session`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		succeedEveryOperation()
		val journal = journalWithOpenSession(currentSyncId = null)
		beginWithRealFetch(projectDef, journal)
		val syncer = createProjectSync(projectDef)
		lateinit var sync: Job

		sync = launch {
			syncer.sync(
				onProgress = { progress, _ ->
					if (progress == 0.1f) {
						sync.cancel()
						yield()
					}
				},
				onLog = {},
				onConflict = mockk(relaxed = true),
				onComplete = {},
				onUnauthorized = {},
			)
		}
		sync.join()

		coVerify(exactly = 1) { serverProjectApi.endProjectSync(any(), any(), any(), any(), any()) }
		coVerify(exactly = 1) { serverProjectApi.endProjectSync(any(), projectDef.id, "begun-sync-id", null, null) }
		assertEquals(null, journal().currentSyncId)
	}

	@Test
	fun `A callback that throws just after the server session begins doesn't leave that session open`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		succeedEveryOperation()
		// A crashed sync's session: beginning a new one from this install replaces it on the server.
		val journal = journalWithOpenSession(currentSyncId = "crashed-sync-id")
		beginWithRealFetch(projectDef, journal)
		val syncer = createProjectSync(projectDef)

		val success = syncer.sync(
			onProgress = { progress, _ -> if (progress == 0.1f) error("progress callback broke") },
			onLog = {},
			onConflict = mockk(relaxed = true),
			onComplete = {},
			onUnauthorized = {},
		)

		assertFalse(success)
		coVerify(exactly = 1) { serverProjectApi.endProjectSync(any(), any(), any(), any(), any()) }
		coVerify(exactly = 1) { serverProjectApi.endProjectSync(any(), projectDef.id, "begun-sync-id", null, null) }
		assertEquals(null, journal().currentSyncId)
	}

	@Test
	fun `A sync refused as busy begins no session, so it ends none`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		succeedEveryOperation()
		val journal = journalWithOpenSession(currentSyncId = null)
		beginWithRealFetch(projectDef, journal)
		coEvery { serverProjectApi.beginProjectSync(any(), any(), any(), any()) } returns Result.failure(
			HttpFailureException(
				statusCode = HttpStatusCode.Conflict,
				error = HttpResponseError(error = "Busy", displayMessage = "busy", errorCode = ApiErrorCode.PROJECT_SYNC_IN_PROGRESS),
			)
		)
		val syncer = createProjectSync(projectDef)

		val success = syncer.syncQuietly()

		assertFalse(success)
		coVerify(exactly = 0) { serverProjectApi.endProjectSync(any(), any(), any(), any(), any()) }
		assertEquals(null, journal().currentSyncId)
	}

	@Test
	fun `A sync whose final end call fails ends its session as failed and reports one failure`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		succeedEveryOperation()
		finalizeAfterTransfer(projectDef, allSuccess = true)
		val syncer = createProjectSync(projectDef)
		val journal = journalWithOpenSession()
		coEvery { serverProjectApi.endProjectSync(any(), any(), any(), 12, any()) } returns
			Result.failure(IOException("connection reset"))
		val logs = mutableListOf<SyncLogMessage>()
		val completions = mutableListOf<Boolean>()

		val success = syncer.sync({ _, _ -> }, { logs += it }, mockk(relaxed = true), { completions += it }, onUnauthorized = {})

		assertFalse(success)
		// The session may still be open, so it is ended again as a failed sync.
		coVerify(exactly = 1) { serverProjectApi.endProjectSync(any(), projectDef.id, "sync-id", 12, any()) }
		coVerify(exactly = 1) { serverProjectApi.endProjectSync(any(), projectDef.id, "sync-id", null, null) }
		assertEquals(listOf(false), completions)
		assertEquals(1, logs.count { it.level == SyncLogLevel.ERROR })
		assertEquals(null, journal().currentSyncId)
	}

	/** Finalize's journal datasource, over the same in-memory journal as [journalWithOpenSession]. */
	private fun sharedJournalDatasource(): SyncJournalDatasource = mockk(relaxed = true) {
		every { update(any()) } answers {
			val change = firstArg<(ProjectSynchronizationData?) -> ProjectSynchronizationData?>()
			change(journalData)?.also { journalData = it } ?: journalData
		}
	}

	private fun assertFinishedJournal(journal: ProjectSynchronizationData) {
		assertEquals(null, journal.currentSyncId)
		assertEquals(12, journal.lastId)
		assertEquals(emptyList(), journal.newIds)
		assertEquals(emptyList(), journal.dirty)
	}

	@Test
	fun `A sync cancelled just after its final end call succeeds still saves the finished journal`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		succeedEveryOperation()
		finalizeAfterTransfer(projectDef, allSuccess = true, syncJournalDatasource = sharedJournalDatasource())
		val syncer = createProjectSync(projectDef)
		val journal = journalWithOpenSession()
		lateinit var sync: Job
		coEvery { serverProjectApi.endProjectSync(any(), any(), any(), 12, any()) } answers {
			sync.cancel()
			Result.success("ok")
		}
		val completions = mutableListOf<Boolean>()

		sync = launch {
			syncer.sync({ _, _ -> }, {}, mockk(relaxed = true), { completions += it }, onUnauthorized = {})
		}
		sync.join()

		assertTrue(sync.isCancelled)
		assertFinishedJournal(journal())
		coVerify(exactly = 1) { serverProjectApi.endProjectSync(any(), any(), any(), any(), any()) }
		assertEquals(listOf(false), completions)
	}

	@Test
	fun `A log callback that throws after the final end call succeeds doesn't stop the finished journal being saved`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		succeedEveryOperation()
		finalizeAfterTransfer(projectDef, allSuccess = true, syncJournalDatasource = sharedJournalDatasource())
		val syncer = createProjectSync(projectDef)
		val journal = journalWithOpenSession()

		runCatching {
			syncer.sync({ _, _ -> }, { error("log callback broke") }, mockk(relaxed = true), {}, onUnauthorized = {})
		}

		assertFinishedJournal(journal())
		coVerify(exactly = 1) { serverProjectApi.endProjectSync(any(), any(), any(), any(), any()) }
	}

	@Test
	fun `A sync run without the optional callbacks still waits and finishes`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val syncer = createProjectSync(projectDef)
		val ok = succeedEveryOperation()
		coEvery { fetchServerDataOperation.execute(any(), any(), any(), any(), any()) } returnsMany listOf(busy(), ok)

		val result = syncer.execute(
			initialState = InitialSyncOperationState(onlyNew = false),
			onProgress = { _, _ -> },
			onLog = {},
			onConflict = mockk(relaxed = true),
			onComplete = {},
		)

		assertTrue(isSuccess(result))
		assertEquals(5_000L, testScheduler.currentTime)
	}

	@Test
	fun `A longer Retry-After from the server is waited out`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val syncer = createProjectSync(projectDef)
		val ok = succeedEveryOperation()
		coEvery { fetchServerDataOperation.execute(any(), any(), any(), any(), any()) } returnsMany
			listOf(busy(retryAfter = 20.seconds), ok)

		assertTrue(syncer.syncQuietly())
		assertEquals(20_000L, testScheduler.currentTime)
	}

	@Test
	fun `Successful Sync`() = runTest {
		val syncer = createProjectSync(getProjectDef(PROJECT_2_NAME))

		val result = CResult.success(mockk<SyncOperationState>(relaxed = true))
		coEvery {
			prepareForSyncOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		} returns result
		coEvery {
			fetchLocalDataOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		} returns result
		coEvery {
			fetchServerDataOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		} returns result
		coEvery { collateIdsOperation.execute(any(), any(), any(), any(), any()) } returns result
		coEvery { backupOperation.execute(any(), any(), any(), any(), any()) } returns result
		coEvery {
			idConflictResolutionOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		} returns result
		coEvery { entityDeleteOperation.execute(any(), any(), any(), any(), any()) } returns result
		coEvery {
			entityTransferOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		} returns result
		coEvery {
			writingActivitySyncOperation.execute(any(), any(), any(), any(), any())
		} returns result
		coEvery {
			projectDataSyncOperation.execute(any(), any(), any(), any(), any())
		} returns result
		coEvery { finalizeSyncOperation.execute(any(), any(), any(), any(), any()) } returns result

		val onProgress = mockk<suspend (Float, SyncLogMessage?) -> Unit>(relaxed = true)
		val onLog = mockk<OnSyncLog>(relaxed = true)
		val onConflict = mockk<EntityConflictHandler<ApiProjectEntity>>(relaxed = true)
		val onComplete = mockk<suspend (Boolean) -> Unit>(relaxed = true)

		val success = syncer.sync(
			onProgress = onProgress,
			onLog = onLog,
			onConflict = onConflict,
			onComplete = onComplete,
			onUnauthorized = {}
		)
		assertTrue(success)

		coVerify(exactly = 1) { prepareForSyncOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 1) { fetchLocalDataOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 1) {
			fetchServerDataOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		}
		coVerify(exactly = 1) { collateIdsOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 1) { backupOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 1) {
			idConflictResolutionOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		}
		coVerify(exactly = 1) { projectDataSyncOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 1) { entityDeleteOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 1) { entityTransferOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 1) { writingActivitySyncOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 1) { finalizeSyncOperation.execute(any(), any(), any(), any(), any()) }
	}

	@Test
	fun `Sync fails on Backup Operation`() = runTest {
		val syncer = createProjectSync(getProjectDef(PROJECT_2_NAME))

		val result = CResult.success(mockk<SyncOperationState>(relaxed = true))
		val failure = CResult.failure<SyncOperationState>(Exception("Test failure"))
		coEvery {
			prepareForSyncOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		} returns result
		coEvery {
			fetchLocalDataOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		} returns result
		coEvery {
			fetchServerDataOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		} returns result
		coEvery { collateIdsOperation.execute(any(), any(), any(), any(), any()) } returns result
		coEvery { backupOperation.execute(any(), any(), any(), any(), any()) } returns failure
		coEvery {
			idConflictResolutionOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		} returns result
		coEvery { entityDeleteOperation.execute(any(), any(), any(), any(), any()) } returns result
		coEvery {
			entityTransferOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		} returns result
		coEvery {
			writingActivitySyncOperation.execute(any(), any(), any(), any(), any())
		} returns result
		coEvery {
			projectDataSyncOperation.execute(any(), any(), any(), any(), any())
		} returns result
		coEvery { finalizeSyncOperation.execute(any(), any(), any(), any(), any()) } returns result

		val onProgress = mockk<suspend (Float, SyncLogMessage?) -> Unit>(relaxed = true)
		val onLog = mockk<OnSyncLog>(relaxed = true)
		val onConflict = mockk<EntityConflictHandler<ApiProjectEntity>>(relaxed = true)
		val onComplete = mockk<suspend (Boolean) -> Unit>(relaxed = true)

		val success = syncer.sync(
			onProgress = onProgress,
			onLog = onLog,
			onConflict = onConflict,
			onComplete = onComplete,
			onUnauthorized = {}
		)
		assertFalse(success)

		coVerify(exactly = 1) { prepareForSyncOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 1) { fetchLocalDataOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 1) {
			fetchServerDataOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		}
		coVerify(exactly = 1) { collateIdsOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 1) { backupOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 0) {
			idConflictResolutionOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		}
		coVerify(exactly = 0) { projectDataSyncOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 0) { entityDeleteOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 0) { entityTransferOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 0) { writingActivitySyncOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 0) { finalizeSyncOperation.execute(any(), any(), any(), any(), any()) }
	}

	@Test
	fun `Sync fails with 401 Unauthorized and calls onUnauthorized`() = runTest {
		val syncer = createProjectSync(getProjectDef(PROJECT_2_NAME))

		val result = CResult.success(mockk<SyncOperationState>(relaxed = true))
		val unauthorizedFailure = CResult.failure<SyncOperationState>(
			HttpFailureException(
				statusCode = HttpStatusCode.Unauthorized,
				error = HttpResponseError(
					error = "Unauthorized",
					displayMessage = "Unauthorized access"
				)
			)
		)

		coEvery {
			prepareForSyncOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		} returns result
		coEvery {
			fetchLocalDataOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		} returns result
		coEvery {
			fetchServerDataOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		} returns unauthorizedFailure
		coEvery { collateIdsOperation.execute(any(), any(), any(), any(), any()) } returns result
		coEvery { backupOperation.execute(any(), any(), any(), any(), any()) } returns result
		coEvery {
			idConflictResolutionOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		} returns result
		coEvery { entityDeleteOperation.execute(any(), any(), any(), any(), any()) } returns result
		coEvery {
			entityTransferOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		} returns result
		coEvery {
			writingActivitySyncOperation.execute(any(), any(), any(), any(), any())
		} returns result
		coEvery {
			projectDataSyncOperation.execute(any(), any(), any(), any(), any())
		} returns result
		coEvery { finalizeSyncOperation.execute(any(), any(), any(), any(), any()) } returns result

		val onProgress = mockk<suspend (Float, SyncLogMessage?) -> Unit>(relaxed = true)
		val onLog = mockk<OnSyncLog>(relaxed = true)
		val onConflict = mockk<EntityConflictHandler<ApiProjectEntity>>(relaxed = true)
		val onComplete = mockk<suspend (Boolean) -> Unit>(relaxed = true)
		val onUnauthorized = mockk<suspend () -> Unit>(relaxed = true)

		val success = syncer.sync(
			onProgress = onProgress,
			onLog = onLog,
			onConflict = onConflict,
			onComplete = onComplete,
			onUnauthorized = onUnauthorized
		)
		assertFalse(success)

		coVerify(exactly = 1) { prepareForSyncOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 1) { fetchLocalDataOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 1) {
			fetchServerDataOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		}
		coVerify(exactly = 0) { collateIdsOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 0) { backupOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 0) {
			idConflictResolutionOperation.execute(
				any(),
				any(),
				any(),
				any(),
				any()
			)
		}
		coVerify(exactly = 0) { projectDataSyncOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 0) { entityDeleteOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 0) { entityTransferOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 0) { writingActivitySyncOperation.execute(any(), any(), any(), any(), any()) }
		coVerify(exactly = 0) { finalizeSyncOperation.execute(any(), any(), any(), any(), any()) }

		coVerify(exactly = 1) { onUnauthorized() }
	}
}
