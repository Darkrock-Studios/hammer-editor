package synchronizer.operations

import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncStatisticsRefresher
import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ApiErrorCode
import com.darkrockstudios.apps.hammer.base.http.EntityHash
import com.darkrockstudios.apps.hammer.base.http.HttpResponseError
import com.darkrockstudios.apps.hammer.common.data.CResult
import com.darkrockstudios.apps.hammer.common.data.ClientResult
import com.darkrockstudios.apps.hammer.common.server.HttpFailureException
import io.ktor.http.HttpStatusCode
import okio.IOException
import com.darkrockstudios.apps.hammer.base.http.createJsonSerializer
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData
import com.darkrockstudios.apps.hammer.base.http.synchronizer.ProjectContentHasher
import com.darkrockstudios.apps.hammer.base.http.synchronizer.ProjectDataHasher
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.globalsettings.ServerSettings
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.projectbackup.RestoredBoards
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataDatasource
import com.darkrockstudios.apps.hammer.common.data.projectdata.StoredProjectData
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.*
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.FinalizeSyncOperation
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import getProjectDef
import io.mockk.*
import io.mockk.impl.annotations.MockK
import kotlinx.coroutines.test.runTest
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import synchronizer.MockSynchronizers
import synchronizer.addSynchronizers
import utils.BaseTest
import utils.TestClock
import utils.TestStrRes
import utils.sharedFlow
import kotlin.test.assertEquals
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

class FinalizeSyncOperationTest : BaseTest() {

	private lateinit var mockSynchronizers: MockSynchronizers

	@MockK(relaxed = true)
	private lateinit var globalSettingsStore: GlobalSettingsStore

	@MockK(relaxed = true)
	private lateinit var serverProjectApi: ServerProjectApi

	private lateinit var syncJournalDatasource: SyncJournalDatasource

	@MockK(relaxed = true)
	private lateinit var projectDataDatasource: ProjectDataDatasource

	@MockK(relaxed = true)
	private lateinit var idAllocator: IdAllocator

	private lateinit var strRes: TestStrRes

	private lateinit var clock: TestClock

	@MockK(relaxed = true)
	private lateinit var syncStatisticsRefresher: SyncStatisticsRefresher

	@BeforeEach
	override fun setup() {
		super.setup()
		MockKAnnotations.init(this)

		strRes = TestStrRes()
		mockSynchronizers = MockSynchronizers(false)
		clock = TestClock(Clock.System)
	}

	private fun configureKoin(projectDef: ProjectDef) {
		setupKoin(module {
			scope<ProjectDefScope> {
				scoped<ProjectDef> { projectDef }

				addSynchronizers(mockSynchronizers)
			}
		})
	}

	private fun createOperation(projectDef: ProjectDef): FinalizeSyncOperation {
		configureKoin(projectDef)
		val ffs = FakeFileSystem()
		ffs.createDirectories(projectDef.path.toOkioPath())
		syncJournalDatasource = SyncJournalDatasource(projectDef, ffs, createJsonSerializer())
		return FinalizeSyncOperation(
			projectDef = projectDef,
			serverProjectApi = serverProjectApi,
			strRes = strRes,
			entitySynchronizers = EntitySynchronizers(projectDef),
			clock = clock,
			globalSettingsStore = globalSettingsStore,
			syncJournalDatasource = syncJournalDatasource,
			projectDataDatasource = projectDataDatasource,
			idAllocator = idAllocator,
			syncStatisticsRefresher = syncStatisticsRefresher,
		)
	}

	@Test
	fun `Golden Path`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))

		coEvery { globalSettingsStore.serverSettingsUpdates } returns sharedFlow {
			emit(
				mockk<ServerSettings>().apply {
					every { userId } returns 1L
				}
			)
		}
		mockSynchronizers.synchronizers.forEach { synchronizer ->
			coEvery { synchronizer.finalizeSync() } just Runs
			coEvery { synchronizer.hashEntities(any()) } returns emptySet()
			coEvery { synchronizer.ownsEntity(any()) } returns false
		}
		coEvery { projectDataDatasource.load() } returns StoredProjectData()
		// Per-entity synced hashes were written to disk during transfer; finalize must reload
		// them and prune the deleted ids (7, 8) rather than clobber them with its snapshot.
		syncJournalDatasource.saveSyncData(
			projectData.copy(syncedHashes = mapOf(1 to "h1", 7 to "h7", 8 to "h8", 10 to "h10"))
		)
		coEvery {
			serverProjectApi.endProjectSync(any(), any(), any(), any(), any())
		} returns Result.success("ok")

		val onProgress = mockk<suspend (Float, SyncLogMessage?) -> Unit>(relaxed = true)
		val onLog = mockk<OnSyncLog>(relaxed = true)
		val onConflict = mockk<EntityConflictHandler<ApiProjectEntity>>(relaxed = true)
		val onComplete = mockk<suspend (Boolean) -> Unit>(relaxed = true)

		val initialState = EntityTransferState(
			onlyNew = false,
			clientSyncData = projectData,
			entityState = entityState,
			serverSyncData = beganResponse,
			collatedIds = collatedIds,
			maxId = 12,
			newClientIds = listOf(12),
			allSuccess = true,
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
		assertIs<EntityTransferState>(data)

		mockSynchronizers.synchronizers.forEach { synchronizer ->
			coVerify { synchronizer.finalizeSync() }
		}
		coVerify { serverProjectApi.endProjectSync(1L, projId, beganResponse.syncId, 12, clock.now()) }
		// Whatever the sync changed is recounted once, at the end.
		coVerify(exactly = 1) { syncStatisticsRefresher.refreshIfStale() }
		// Downloaded ids may sit above the allocator's sync-start snapshot; it must re-derive.
		coVerify { idAllocator.findNextId() }
		coVerify { onComplete(true) }

		assertNotNull(syncJournalDatasource.loadSyncDataOrNull()).apply {
			assertNull(currentSyncId)
			assertEquals(12, lastId)
			assertEquals(clock.now(), lastSync)
			assertEquals(emptyList(), newIds)
			assertEquals(emptyList(), dirty)
			assertEquals(setOf(7, 8, 9), deletedIds)
			// Reloaded from disk with the deleted ids (7, 8) pruned; 1 and 10 survive.
			assertEquals(mapOf(1 to "h1", 10 to "h10"), syncedHashes)
			assertEquals(
				ProjectContentHasher.hash(emptySet(), ProjectDataHasher.hash(ProjectData())),
				cachedProjectHash
			)
			assertEquals(ProjectContentHasher.ALGO_VERSION, hashAlgoVersion)
		}
	}

	private suspend fun finalizeFlaggedJournal(onlyNew: Boolean): ProjectSynchronizationData {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { globalSettingsStore.serverSettingsUpdates } returns sharedFlow {
			emit(mockk<ServerSettings>().apply { every { userId } returns 1L })
		}
		mockSynchronizers.synchronizers.forEach { synchronizer ->
			coEvery { synchronizer.finalizeSync() } just Runs
			coEvery { synchronizer.hashEntities(any()) } returns emptySet()
		}
		coEvery { projectDataDatasource.load() } returns StoredProjectData()
		val flagged = projectData.copy(verifyAllEntities = true)
		syncJournalDatasource.saveSyncData(flagged)
		coEvery {
			serverProjectApi.endProjectSync(any(), any(), any(), any(), any())
		} returns Result.success("ok")

		val result = op.execute(
			state = EntityTransferState(
				onlyNew = onlyNew,
				clientSyncData = flagged,
				entityState = entityState,
				serverSyncData = beganResponse,
				collatedIds = collatedIds,
				maxId = 12,
				newClientIds = listOf(12),
				allSuccess = true,
			),
			onProgress = mockk(relaxed = true),
			onLog = mockk(relaxed = true),
			onConflict = mockk(relaxed = true),
			onComplete = mockk(relaxed = true),
		)
		assertTrue(isSuccess(result))

		return assertNotNull(syncJournalDatasource.loadSyncDataOrNull())
	}

	@Test
	fun `A full sync clears the verification flag`() = runTest {
		assertFalse(finalizeFlaggedJournal(onlyNew = false).verifyAllEntities)
	}

	@Test
	fun `A lite sync leaves the verification flag for the next full sync`() = runTest {
		assertTrue(finalizeFlaggedJournal(onlyNew = true).verifyAllEntities)
	}

	private suspend fun finalizeLiteSync(
		leftDirty: List<EntityOriginalState>,
		storedProjectData: StoredProjectData = StoredProjectData(),
		snapshot: ProjectSynchronizationData = projectData,
	): ProjectSynchronizationData {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { globalSettingsStore.serverSettingsUpdates } returns sharedFlow {
			emit(mockk<ServerSettings>().apply { every { userId } returns 1L })
		}
		mockSynchronizers.synchronizers.forEach { synchronizer ->
			coEvery { synchronizer.finalizeSync() } just Runs
			coEvery { synchronizer.hashEntities(any()) } returns emptySet()
		}
		coEvery { projectDataDatasource.load() } returns storedProjectData
		syncJournalDatasource.saveSyncData(snapshot)
		coEvery {
			serverProjectApi.endProjectSync(any(), any(), any(), any(), any())
		} returns Result.success("ok")

		val result = op.execute(
			state = EntityTransferState(
				onlyNew = true,
				clientSyncData = snapshot,
				entityState = null,
				serverSyncData = beganResponse.copy(idSequence = emptyList()),
				collatedIds = collatedIds.copy(dirtyEntities = leftDirty.toMutableList()),
				maxId = 12,
				newClientIds = listOf(12),
				allSuccess = true,
			),
			onProgress = mockk(relaxed = true),
			onLog = mockk(relaxed = true),
			onConflict = mockk(relaxed = true),
			onComplete = mockk(relaxed = true),
		)
		assertTrue(isSuccess(result))

		return assertNotNull(syncJournalDatasource.loadSyncDataOrNull())
	}

	@Test
	fun `A lite sync keeps the dirty marks of entities it never offered the server`() = runTest {
		val saved = finalizeLiteSync(leftDirty = produceEntityStateList(1, 3))

		assertEquals(produceEntityStateList(1, 3), saved.dirty)
		assertEquals(emptyList(), saved.newIds)
	}

	@Test
	fun `A lite sync that leaves edits pending caches no project hash`() = runTest {
		val saved = finalizeLiteSync(leftDirty = produceEntityStateList(1, 3))

		assertNull(saved.cachedProjectHash)
	}

	@Test
	fun `A lite sync with nothing left dirty caches the project hash`() = runTest {
		val saved = finalizeLiteSync(leftDirty = emptyList())

		assertEquals(
			ProjectContentHasher.hash(emptySet(), ProjectDataHasher.hash(ProjectData())),
			saved.cachedProjectHash
		)
		assertEquals(ProjectContentHasher.hashBags(emptySet()), saved.cachedBagHash)
	}

	@Test
	fun `a lite sync leaves bagChangedAt set`() = runTest {
		val saved = finalizeLiteSync(leftDirty = emptyList(), snapshot = projectData.copy(bagChangedAt = bagChange))

		assertEquals(bagChange, saved.bagChangedAt)
		assertNull(saved.cachedProjectHash)
		assertNull(saved.cachedBagHash)
	}

	@Test
	fun `A lite sync that leaves project data unsynced caches no project hash`() = runTest {
		val saved = finalizeLiteSync(
			leftDirty = emptyList(),
			storedProjectData = StoredProjectData(ProjectData(authorName = "Local Edit"), lastSyncedHash = "stale-hash"),
		)

		assertNull(saved.cachedProjectHash)
	}

	/** Finalizes a full sync that began from [snapshot] while [onDisk] is what the journal holds by then. */
	private suspend fun finalizeFullSync(
		onDisk: ProjectSynchronizationData,
		storedProjectData: StoredProjectData = StoredProjectData(),
		hashFails: Boolean = false,
		leftDirty: List<EntityOriginalState> = collatedIds.dirtyEntities,
		sceneHashes: Map<Int, String> = emptyMap(),
		onHashed: suspend (Int) -> Unit = {},
		unreadableScenes: Set<Int> = emptySet(),
		serverIds: List<Int> = beganResponse.idSequence,
		snapshot: ProjectSynchronizationData = projectData,
		hashNotes: () -> Set<EntityHash> = { emptySet() },
	): ProjectSynchronizationData {
		val result = executeFullSync(
			onDisk,
			storedProjectData,
			hashFails,
			leftDirty = leftDirty,
			sceneHashes = sceneHashes,
			onHashed = onHashed,
			unreadableScenes = unreadableScenes,
			serverIds = serverIds,
			snapshot = snapshot,
			hashNotes = hashNotes,
		)
		assertTrue(isSuccess(result))

		return assertNotNull(syncJournalDatasource.loadSyncDataOrNull())
	}

	private suspend fun executeFullSync(
		onDisk: ProjectSynchronizationData,
		storedProjectData: StoredProjectData = StoredProjectData(),
		hashFails: Boolean = false,
		endSync: Result<String> = Result.success("ok"),
		leftDirty: List<EntityOriginalState> = collatedIds.dirtyEntities,
		/** The local hashes of the scenes on disk, by id. */
		sceneHashes: Map<Int, String> = emptyMap(),
		/** Runs after a scene is hashed, before finalize sees the hash. */
		onHashed: suspend (Int) -> Unit = {},
		/** Scenes on disk that fail to hash. */
		unreadableScenes: Set<Int> = emptySet(),
		/** The ids the server asked to transfer. */
		serverIds: List<Int> = beganResponse.idSequence,
		/** The journal as the sync read it at its start. */
		snapshot: ProjectSynchronizationData = projectData,
		/** Hashes the notes on disk, once finalize asks for them. */
		hashNotes: () -> Set<EntityHash> = { emptySet() },
		allSuccess: Boolean = true,
	): CResult<SyncOperationState> {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { globalSettingsStore.serverSettingsUpdates } returns sharedFlow {
			emit(mockk<ServerSettings>().apply { every { userId } returns 1L })
		}
		mockSynchronizers.synchronizers.forEach { synchronizer ->
			coEvery { synchronizer.finalizeSync() } just Runs
			if (hashFails) {
				coEvery { synchronizer.hashEntities(any()) } throws IOException("unreadable")
			} else {
				coEvery { synchronizer.hashEntities(any()) } returns emptySet()
			}
			coEvery { synchronizer.ownsEntity(any()) } returns false
		}
		if (!hashFails) coEvery { mockSynchronizers.noteSynchronizer.hashEntities(any()) } answers { hashNotes() }
		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(any()) } answers {
			firstArg<Int>() in sceneHashes || firstArg<Int>() in unreadableScenes
		}
		coEvery { mockSynchronizers.sceneSynchronizer.getEntityHash(any()) } coAnswers {
			val id = firstArg<Int>()
			if (id in unreadableScenes) throw IOException("unreadable")
			sceneHashes[id].also { onHashed(id) }
		}
		coEvery { projectDataDatasource.load() } returns storedProjectData
		syncJournalDatasource.saveSyncData(onDisk)
		coEvery {
			serverProjectApi.endProjectSync(any(), any(), any(), any(), any())
		} returns endSync

		return op.execute(
			state = EntityTransferState(
				onlyNew = false,
				clientSyncData = snapshot,
				entityState = entityState,
				serverSyncData = beganResponse.copy(idSequence = serverIds),
				collatedIds = collatedIds.copy(dirtyEntities = leftDirty.toMutableList()),
				maxId = 12,
				newClientIds = listOf(12),
				allSuccess = allSuccess,
			),
			onProgress = mockk(relaxed = true),
			onLog = mockk(relaxed = true),
			onConflict = mockk(relaxed = true),
			onComplete = mockk(relaxed = true),
		)
	}

	@Test
	fun `a full sync caches both hashes and clears bagChangedAt`() = runTest {
		val pending = projectData.copy(bagChangedAt = bagChange)
		val notes = setOf(EntityHash(20, "note-20", bagHash = "bag-20"))

		val saved = finalizeFullSync(pending, snapshot = pending, hashNotes = { notes })

		assertNull(saved.bagChangedAt)
		assertEquals(ProjectContentHasher.hash(notes, ProjectDataHasher.hash(ProjectData())), saved.cachedProjectHash)
		assertEquals(ProjectContentHasher.hashBags(notes), saved.cachedBagHash)
	}

	@Test
	fun `a bag changed during the sync stays pending and caches no hash`() = runTest {
		for (before in listOf(null, bagChange - 1.milliseconds)) {
			val saved = finalizeFullSync(
				projectData.copy(bagChangedAt = bagChange),
				snapshot = projectData.copy(bagChangedAt = before),
			)

			assertEquals(bagChange, saved.bagChangedAt)
			assertNull(saved.cachedProjectHash)
			assertNull(saved.cachedBagHash)
		}
	}

	@Test
	fun `a bag changed once finalize has hashed the notes stays pending and caches no hash`() = runTest {
		val saved = finalizeFullSync(
			projectData,
			hashNotes = { emptySet<EntityHash>().also { changeBagAsTheBoardWould() } },
		)

		assertEquals(bagChange, saved.bagChangedAt)
		assertNull(saved.cachedProjectHash)
		assertNull(saved.cachedBagHash)
	}

	@Test
	fun `a bag changed while finalize checks its uploads stays pending and caches no hash`() = runTest {
		val saved = finalizeFullSync(
			projectData.copy(syncedHashes = mapOf(1 to "uploaded-1")),
			leftDirty = produceEntityStateList(3, 9, 11),
			sceneHashes = mapOf(1 to "uploaded-1"),
			onHashed = { changeBagAsTheBoardWould() },
		)

		assertEquals(bagChange, saved.bagChangedAt)
		assertNull(saved.cachedProjectHash)
		assertNull(saved.cachedBagHash)
	}

	@Test
	fun `a sync the server refuses to end leaves bagChangedAt set`() = runTest {
		val pending = projectData.copy(bagChangedAt = bagChange)

		executeFullSync(pending, endSync = Result.failure(IOException("offline")), snapshot = pending)

		assertEquals(bagChange, assertNotNull(syncJournalDatasource.loadSyncDataOrNull()).bagChangedAt)
	}

	@Test
	fun `a full sync clears the record of restored boards and a failed or lite one keeps it`() = runTest {
		val restored = projectData.copy(restoredBoards = RestoredBoards(at = 1, boardIds = setOf("a")))

		assertNull(finalizeFullSync(restored, snapshot = restored).restoredBoards)

		val lite = finalizeLiteSync(leftDirty = emptyList(), snapshot = restored)
		assertEquals(restored.restoredBoards, lite.restoredBoards)

		executeFullSync(restored, endSync = Result.failure(IOException("offline")), snapshot = restored)
		assertEquals(restored.restoredBoards, assertNotNull(syncJournalDatasource.loadSyncDataOrNull()).restoredBoards)

		executeFullSync(restored, snapshot = restored, allSuccess = false)
		assertEquals(restored.restoredBoards, assertNotNull(syncJournalDatasource.loadSyncDataOrNull()).restoredBoards)
	}

	@Test
	fun `An entity created during the sync stays new`() = runTest {
		val saved = finalizeFullSync(projectData.copy(newIds = listOf(11, 13)))

		assertEquals(listOf(13), saved.newIds)
		assertNull(saved.cachedProjectHash)
	}

	@Test
	fun `An entity deleted during the sync stays deleted`() = runTest {
		val saved = finalizeFullSync(projectData.copy(deletedIds = setOf(6, 8, 9)))

		assertEquals(setOf(6, 7, 8, 9), saved.deletedIds)
		assertNull(saved.cachedProjectHash)
	}

	@Test
	fun `A server deletion the sync recorded locally leaves nothing pending`() = runTest {
		val saved = finalizeFullSync(projectData.copy(deletedIds = setOf(7, 8, 9)))

		assertEquals(setOf(7, 8, 9), saved.deletedIds)
		assertEquals(ProjectContentHasher.hash(emptySet(), ProjectDataHasher.hash(ProjectData())), saved.cachedProjectHash)
	}

	@Test
	fun `An entity edited during the sync stays dirty`() = runTest {
		val saved = finalizeFullSync(
			projectData.copy(dirty = projectData.dirty + produceEntityState(5), syncedHashes = mapOf(5 to "old-hash-5")),
			sceneHashes = mapOf(5 to "edited-5"),
		)

		assertEquals(listOf(produceEntityState(5)), saved.dirty)
		assertNull(saved.cachedProjectHash)
	}

	@Test
	fun `A mark the sync made storing a download is cleared`() = runTest {
		val saved = finalizeFullSync(
			projectData.copy(dirty = projectData.dirty + EntityOriginalState(5, null), syncedHashes = mapOf(5 to "server-5")),
			sceneHashes = mapOf(5 to "server-5"),
		)

		assertEquals(emptyList(), saved.dirty)
		assertNotNull(saved.cachedProjectHash)
	}

	@Test
	fun `A full sync that leaves project data unsynced caches no project hash`() = runTest {
		val saved = finalizeFullSync(
			projectData,
			storedProjectData = StoredProjectData(ProjectData(authorName = "Local Edit"), lastSyncedHash = "synced-hash"),
		)

		assertNull(saved.cachedProjectHash)
	}

	@Test
	fun `A project hash that can't be computed still records the finished sync`() = runTest {
		val saved = finalizeFullSync(projectData.copy(currentSyncId = beganResponse.syncId), hashFails = true)

		assertNull(saved.currentSyncId)
		assertEquals(12, saved.lastId)
		assertEquals(clock.now(), saved.lastSync)
		assertNull(saved.cachedProjectHash)
	}

	@Test
	fun `A session the server refuses to end fails the sync as an invalid session`() = runTest {
		val sessionGone = HttpFailureException(
			HttpStatusCode.BadRequest,
			HttpResponseError(error = "Invalid Sync ID", displayMessage = "nope", errorCode = ApiErrorCode.SYNC_SESSION_INVALID),
		)

		val result = executeFullSync(projectData, endSync = Result.failure(sessionGone))

		assertTrue(assertIs<ClientResult.Failure<*>>(result).exception.isSyncSessionInvalid())
	}

	@Test
	fun `An entity edited after its upload stays dirty`() = runTest {
		val saved = finalizeFullSync(
			projectData.copy(syncedHashes = mapOf(1 to "uploaded-1")),
			leftDirty = produceEntityStateList(3, 9, 11),
			sceneHashes = mapOf(1 to "edited-1"),
		)

		assertEquals(listOf(EntityOriginalState(1, "uploaded-1")), saved.dirty)
		assertNull(saved.cachedProjectHash)
		assertNull(saved.cachedBagHash)
	}

	@Test
	fun `An uploaded entity left as uploaded is clean`() = runTest {
		val saved = finalizeFullSync(
			projectData.copy(syncedHashes = mapOf(1 to "uploaded-1")),
			leftDirty = produceEntityStateList(3, 9, 11),
			sceneHashes = mapOf(1 to "uploaded-1"),
		)

		assertEquals(emptyList(), saved.dirty)
		assertNotNull(saved.cachedProjectHash)
	}

	@Test
	fun `An entity edited while finalize checks its upload stays dirty`() = runTest {
		val saved = finalizeFullSync(
			projectData.copy(syncedHashes = mapOf(1 to "uploaded-1")),
			leftDirty = produceEntityStateList(3, 9, 11),
			sceneHashes = mapOf(1 to "uploaded-1"),
			onHashed = { id -> markDirtyAsAnEditorWould(id) },
		)

		assertEquals(listOf(EntityOriginalState(1, "uploaded-1")), saved.dirty)
		assertNull(saved.cachedProjectHash)
		assertNull(saved.cachedBagHash)
	}

	@Test
	fun `An entity the server skipped that was edited during the sync stays dirty`() = runTest {
		val saved = finalizeFullSync(
			projectData.copy(syncedHashes = mapOf(3 to "hash-3")),
			leftDirty = produceEntityStateList(3),
			serverIds = serverIdsWithout3,
			sceneHashes = mapOf(3 to "edited-3"),
		)

		assertEquals(listOf(EntityOriginalState(3, "hash-3")), saved.dirty)
		assertNull(saved.cachedProjectHash)
	}

	@Test
	fun `An entity the server skipped that is unchanged is clean`() = runTest {
		val saved = finalizeFullSync(
			projectData.copy(syncedHashes = mapOf(3 to "hash-3")),
			leftDirty = produceEntityStateList(3),
			serverIds = serverIdsWithout3,
			sceneHashes = mapOf(3 to "hash-3"),
		)

		assertEquals(emptyList(), saved.dirty)
		assertNotNull(saved.cachedProjectHash)
	}

	@Test
	fun `A skipped entity's baseline becomes what the server held`() = runTest {
		val saved = finalizeFullSync(
			projectData.copy(syncedHashes = mapOf(3 to "older-3")),
			leftDirty = produceEntityStateList(3),
			serverIds = serverIdsWithout3,
			sceneHashes = mapOf(3 to "edited-3"),
		)

		// The next sync uploads the edit against what the server holds, so it does not conflict.
		assertEquals("hash-3", saved.syncedHashes[3])
		assertEquals(listOf(EntityOriginalState(3, "hash-3")), saved.dirty)
	}

	@Test
	fun `An uploaded entity that can't be hashed stays dirty`() = runTest {
		val saved = finalizeFullSync(
			projectData.copy(syncedHashes = mapOf(1 to "uploaded-1")),
			leftDirty = produceEntityStateList(3, 9, 11),
			unreadableScenes = setOf(1),
		)

		assertEquals(listOf(EntityOriginalState(1, "uploaded-1")), saved.dirty)
		assertNull(saved.cachedProjectHash)
		assertNull(saved.cachedBagHash)
	}

	@Test
	fun `A skipped entity deleted while finalize checks it leaves only its tombstone`() = runTest {
		val saved = finalizeFullSync(
			projectData.copy(syncedHashes = mapOf(3 to "older-3")),
			leftDirty = produceEntityStateList(3),
			sceneHashes = mapOf(3 to "edited-3"),
			onHashed = { id -> deleteAsAnEditorWould(id) },
			serverIds = serverIdsWithout3,
		)

		assertTrue(3 in saved.deletedIds)
		assertTrue(saved.dirty.none { it.id == 3 })
		assertNull(saved.syncedHashes[3])
	}

	@Test
	fun `A finalize stopped before its check commits verifies every entity next sync`() = runTest {
		assertFailsWith<CancellationException> {
			executeFullSync(
				projectData.copy(syncedHashes = mapOf(1 to "uploaded-1")),
				leftDirty = produceEntityStateList(3, 9, 11),
				sceneHashes = mapOf(1 to "edited-1"),
				onHashed = { throw CancellationException("stopped") },
			)
		}

		val saved = assertNotNull(syncJournalDatasource.loadSyncDataOrNull())
		assertTrue(saved.verifyAllEntities)
		assertNull(saved.currentSyncId)
	}

	@Test
	fun `A finalize whose check commits clears the verification flag`() = runTest {
		val saved = finalizeFullSync(
			projectData.copy(syncedHashes = mapOf(1 to "uploaded-1")),
			leftDirty = produceEntityStateList(3, 9, 11),
			sceneHashes = mapOf(1 to "uploaded-1"),
		)

		assertFalse(saved.verifyAllEntities)
	}

	@Test
	fun `A group the server deleted is deleted once empty and recorded`() = runTest {
		every { mockSynchronizers.sceneSynchronizer.groupsInnermostFirst(setOf(7)) } returnsMany listOf(listOf(7), emptyList())
		coEvery { mockSynchronizers.sceneSynchronizer.deleteEntityLocal(7, any()) } just Runs

		val saved = finalizeFullSync(projectData)

		coVerifyOrder {
			mockSynchronizers.sceneSynchronizer.finalizeSync()
			mockSynchronizers.sceneSynchronizer.deleteEntityLocal(7, any())
		}
		assertEquals(setOf(7, 8, 9), saved.deletedIds)
	}

	@Test
	fun `A deleted group that still holds something is not recorded as deleted`() = runTest {
		every { mockSynchronizers.sceneSynchronizer.groupsInnermostFirst(setOf(7)) } returns listOf(7)
		coEvery { mockSynchronizers.sceneSynchronizer.deleteEntityLocal(7, any()) } just Runs

		val saved = finalizeFullSync(projectData)

		assertEquals(setOf(8, 9), saved.deletedIds)
	}

	private val bagChange = Instant.fromEpochSeconds(1_800_000_000)

	/** What [SyncJournal.recordBagChange] writes. */
	private fun changeBagAsTheBoardWould() {
		syncJournalDatasource.update { journal ->
			journal?.copy(bagChangedAt = bagChange)?.withoutCachedHashes()
		}
	}

	private val serverIdsWithout3 = beganResponse.idSequence - 3

	/** What [SyncJournal.recordIdDeletion] writes for an entity the server knows. */
	private fun deleteAsAnEditorWould(id: Int) {
		syncJournalDatasource.update { journal ->
			journal?.copy(
				syncedHashes = journal.syncedHashes - id,
				deletedIds = journal.deletedIds + id,
			)?.withoutCachedHashes()
		}
	}

	/** What [SyncJournal.markEntityAsDirty] writes: nothing for an entity already marked. */
	private fun markDirtyAsAnEditorWould(id: Int) {
		syncJournalDatasource.update { journal ->
			journal?.takeIf { current -> current.dirty.none { it.id == id } }
				?.let { it.copy(dirty = it.dirty + EntityOriginalState(id, it.syncedHashes[id])).withoutCachedHashes() }
				?: journal
		}
	}
}
