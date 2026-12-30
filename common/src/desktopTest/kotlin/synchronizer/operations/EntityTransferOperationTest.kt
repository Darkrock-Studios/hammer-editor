package synchronizer.operations

import io.mockk.coVerifyOrder
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CancellationException
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncStatisticsRefresher
import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.base.http.ApiErrorCode
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ClientEntityState
import com.darkrockstudios.apps.hammer.base.http.DeleteIdsResponse
import com.darkrockstudios.apps.hammer.base.http.HttpResponseError
import com.darkrockstudios.apps.hammer.base.http.LoadEntityResponse
import com.darkrockstudios.apps.hammer.base.http.ProjectSynchronizationBegan
import com.darkrockstudios.apps.hammer.base.http.synchronizer.PropertyBagHasher
import com.darkrockstudios.apps.hammer.base.props.PropertyBag
import com.darkrockstudios.apps.hammer.base.props.PropertyEntry
import com.darkrockstudios.apps.hammer.common.data.CResult
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.projectbackup.RestoredBoards
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.*
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.EntityTransferOperation
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.server.EntityNotFoundException
import com.darkrockstudios.apps.hammer.common.server.EntityNotModifiedException
import com.darkrockstudios.apps.hammer.common.server.HttpFailureException
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import getProjectDef
import io.mockk.*
import io.mockk.impl.annotations.MockK
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.koin.dsl.module
import synchronizer.MockSynchronizers
import synchronizer.addSynchronizers
import utils.BaseTest
import utils.TestClock
import utils.TestStrRes
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

class EntityTransferOperationTest : BaseTest() {

	private lateinit var mockSynchronizers: MockSynchronizers

	@MockK(relaxed = false)
	private lateinit var serverProjectApi: ServerProjectApi

	@MockK(relaxed = true)
	private lateinit var syncJournal: SyncJournal

	private lateinit var strRes: TestStrRes

	private lateinit var clock: TestClock

	@MockK(relaxed = true)
	private lateinit var syncStatisticsRefresher: SyncStatisticsRefresher

	@BeforeEach
	override fun setup() {
		super.setup()
		MockKAnnotations.init(this)

		strRes = TestStrRes()
		clock = TestClock(Clock.System)
		mockSynchronizers = MockSynchronizers(true)
	}

	private fun configureKoin(projectDef: ProjectDef) {
		setupKoin(module {
			scope<ProjectDefScope> {
				scoped<ProjectDef> { projectDef }

				addSynchronizers(mockSynchronizers)
			}
		})
	}

	private fun createOperation(projectDef: ProjectDef): EntityTransferOperation {
		configureKoin(projectDef)
		return EntityTransferOperation(
			projectDef = projectDef,
			serverProjectApi = serverProjectApi,
			strRes = strRes,
			entitySynchronizers = EntitySynchronizers(projectDef),
			syncJournal = syncJournal,
			syncStatisticsRefresher = syncStatisticsRefresher,
		)
	}

	@Test
	fun `Golden Path`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))

		val hasEntityIdSLot = slot<Int>()
		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(capture(hasEntityIdSLot)) } answers {
			when (hasEntityIdSLot.captured) {
				in 1..6 -> true
				10 -> true
				12 -> true
				else -> false
			}
		}
		coEvery {
			mockSynchronizers.sceneSynchronizer.storeEntity(
				any(),
				any(),
				any()
			)
		} returns true
		coEvery {
			mockSynchronizers.sceneSynchronizer.uploadEntity(any(), any(), any(), any(), any(), any(), any(), any())
		} returns true

		coEvery {
			serverProjectApi.downloadEntity(
				any(),
				4,
				any(),
				any(),
				any()
			)
		} returns Result.success(
			LoadEntityResponse(mockk<ApiProjectEntity.SceneEntity> {
				every { id } returns 4
				every { type } returns ApiProjectEntity.Type.SCENE
				every { hash() } returns "downloaded-hash-4"
			})
		)
		coEvery {
			serverProjectApi.downloadEntity(
				any(),
				11,
				any(),
				any(),
				any()
			)
		} returns Result.success(
			LoadEntityResponse(mockk<ApiProjectEntity.SceneEntity> {
				every { id } returns 11
				every { type } returns ApiProjectEntity.Type.SCENE
				every { hash() } returns "downloaded-hash-11"
			})
		)

		val onProgress = mockk<suspend (Float, SyncLogMessage?) -> Unit>(relaxed = true)
		val onLog = mockk<OnSyncLog>(relaxed = true)
		val onConflict = mockk<EntityConflictHandler<ApiProjectEntity>>(relaxed = true)
		val onComplete = mockk<suspend (Boolean) -> Unit>(relaxed = true)

		val initialState = EntityDeleteOperationState(
			onlyNew = false,
			clientSyncData = projectData,
			entityState = entityState,
			serverSyncData = beganResponse,
			collatedIds = collatedIds,
			maxId = 12,
			newClientIds = listOf(12),
		)

		/**
		 * 1, 3, 4, 11, 12
		 * 1 UPLOAD
		 * 3 UPLOAD / CONFLICT
		 * 4 DOWNLOAD
		 * 11 DOWNLOAD
		 * 12 UPLOAD
		 */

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
		assertTrue(data.allSuccess)
		// Successfully uploaded dirty entities (1, 3) are cleared; 9 (deleted) and 11
		// (downloaded, not uploaded) remain for later handling.
		assertEquals(produceEntityStateList(9, 11), data.collatedIds.dirtyEntities)

		coVerify { mockSynchronizers.sceneSynchronizer.uploadEntity(1, any(), any(), any(), any(), any(), any(), any()) }
		coVerify { mockSynchronizers.sceneSynchronizer.uploadEntity(3, any(), any(), any(), any(), any(), any(), any()) }
		coVerify {
			mockSynchronizers.sceneSynchronizer.uploadEntity(
				12,
				any(),
				any(),
				any(),
				any(),
				any(),
				any(),
				any()
			)
		}

		coVerify { serverProjectApi.downloadEntity(any(), 4, any(), any(), any()) }
		coVerify { serverProjectApi.downloadEntity(any(), 11, any(), any(), any()) }

		// The downloaded entities are actually persisted locally.
		val stored = mutableListOf<ApiProjectEntity.SceneEntity>()
		coVerify { mockSynchronizers.sceneSynchronizer.storeEntity(capture(stored), any(), any()) }
		assertEquals(setOf(4, 11), stored.map { it.id }.toSet())
	}

	/**
	 * Minimal state whose combined ID sequence is a single [downloadId] that the client does
	 * not own — so [EntityTransferOperation] takes the download branch for it, letting each
	 * test drive a specific server-response path.
	 */
	private fun singleDownloadState(
		downloadId: Int,
		onlyNew: Boolean = false,
		newClientIds: List<Int> = emptyList(),
		idSequence: List<Int> = listOf(downloadId),
	) = EntityDeleteOperationState(
		onlyNew = onlyNew,
		clientSyncData = ProjectSynchronizationData(
			lastId = downloadId,
			newIds = emptyList(),
			lastSync = Instant.fromEpochSeconds(1),
			dirty = emptyList(),
			deletedIds = emptySet(),
		),
		entityState = ClientEntityState(emptySet()),
		serverSyncData = ProjectSynchronizationBegan(
			syncId = "sync-id",
			lastSync = Instant.fromEpochSeconds(1),
			lastId = downloadId,
			idSequence = idSequence,
			deletedIds = emptySet(),
		),
		collatedIds = CollateIdsState.CollatedIds(
			combinedDeletions = emptySet(),
			serverDeletedIds = emptySet(),
			newlyDeletedIds = emptySet(),
			dirtyEntities = mutableListOf(),
		),
		maxId = downloadId,
		newClientIds = newClientIds,
	)

	private suspend fun EntityTransferOperation.run(state: EntityDeleteOperationState) = execute(
		state = state,
		onProgress = { _, _ -> },
		onLog = {},
		onConflict = {},
		onComplete = {},
	)

	@Test
	fun `download - server reports not modified, transfer still succeeds`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery {
			serverProjectApi.downloadEntity(any(), 4, any(), any(), any())
		} returns Result.failure(EntityNotModifiedException(4))

		val result = op.run(singleDownloadState(4))

		assertTrue(isSuccess(result))
		assertTrue(assertIs<EntityTransferState>(result.data).allSuccess)
	}

	@Test
	fun `download - not modified records the local hash as the baseline`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(4) } returns true
		coEvery { mockSynchronizers.sceneSynchronizer.getEntityHash(4) } returns "local-hash-4"
		coEvery {
			serverProjectApi.downloadEntity(any(), 4, "local-hash-4", any(), any())
		} returns Result.failure(EntityNotModifiedException(4))

		val result = op.run(singleDownloadState(4))

		assertTrue(isSuccess(result))
		assertTrue(assertIs<EntityTransferState>(result.data).allSuccess)
		// The server matched our hash, so it replaces a baseline a hasher change left stale.
		coVerify(exactly = 1) { syncJournal.recordSyncedHash(4, "local-hash-4") }
	}

	@Test
	fun `download - not modified without a local entity records nothing`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery {
			serverProjectApi.downloadEntity(any(), 4, null, any(), any())
		} returns Result.failure(EntityNotModifiedException(4))

		op.run(singleDownloadState(4))

		coVerify(exactly = 0) { syncJournal.recordSyncedHash(any(), any()) }
	}

	@Test
	fun `An entity rewritten during id resolution is uploaded even when the server sequence skips it`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(any()) } returns true
		coEvery { mockSynchronizers.sceneSynchronizer.getEntityHash(4) } returns "local-hash-4"
		coEvery {
			serverProjectApi.downloadEntity(any(), 4, any(), any(), any())
		} returns Result.failure(EntityNotModifiedException(4))
		coEvery {
			mockSynchronizers.sceneSynchronizer.uploadEntity(2, any(), any(), any(), any(), any(), any(), any())
		} returns true

		val base = singleDownloadState(4)
		val state = EntityDeleteOperationState(
			onlyNew = false,
			clientSyncData = base.clientSyncData.copy(
				dirty = listOf(EntityOriginalState(2, "synced-2")),
				syncedHashes = mapOf(2 to "synced-2"),
			),
			entityState = base.entityState,
			serverSyncData = base.serverSyncData,
			collatedIds = base.collatedIds.copy(
				dirtyEntities = mutableListOf(EntityOriginalState(2, "synced-2")),
				rewrittenIds = mutableSetOf(2),
			),
			maxId = base.maxId,
			newClientIds = emptyList(),
		)

		val result = op.run(state)

		assertTrue(isSuccess(result))
		assertTrue(assertIs<EntityTransferState>(result.data).allSuccess)
		coVerify(exactly = 1) {
			mockSynchronizers.sceneSynchronizer.uploadEntity(2, any(), "synced-2", any(), any(), any(), any(), any())
		}
		assertTrue(assertIs<EntityTransferState>(result.data).collatedIds.dirtyEntities.isEmpty())
	}

	@Test
	fun `download - entity missing from server and client is deleted remotely`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery {
			serverProjectApi.downloadEntity(any(), 4, any(), any(), any())
		} returns Result.failure(EntityNotFoundException(4))
		coEvery { serverProjectApi.deleteId(any(), 4, any()) } returns
			Result.success(DeleteIdsResponse(deleted = true))

		val result = op.run(singleDownloadState(4))

		assertTrue(isSuccess(result))
		assertTrue(assertIs<EntityTransferState>(result.data).allSuccess)
		coVerify(exactly = 1) { serverProjectApi.deleteId(any(), 4, any()) }
	}

	@Test
	fun `download - a failed store logs an error but does not record a synced hash`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery {
			serverProjectApi.downloadEntity(any(), 4, any(), any(), any())
		} returns Result.success(
			LoadEntityResponse(mockk<ApiProjectEntity.SceneEntity> {
				every { id } returns 4
				every { type } returns ApiProjectEntity.Type.SCENE
				every { hash() } returns "h-4"
			})
		)
		coEvery {
			mockSynchronizers.sceneSynchronizer.storeEntity(any(), any(), any())
		} returns false

		val logs = mutableListOf<SyncLogMessage>()
		val result = op.execute(
			state = singleDownloadState(4),
			onProgress = { _, _ -> },
			onLog = { logs.add(it) },
			onConflict = {},
			onComplete = {},
		)

		assertTrue(isSuccess(result))
		// A failed store is logged but never recorded as the conflict baseline.
		coVerify(exactly = 0) { syncJournal.recordSyncedHash(4, any()) }
		assertTrue(logs.any { it.level == SyncLogLevel.ERROR })
	}

	@Test
	fun `download - a failed store marks the transfer unsuccessful`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery {
			serverProjectApi.downloadEntity(any(), 4, any(), any(), any())
		} returns Result.success(
			LoadEntityResponse(mockk<ApiProjectEntity.SceneEntity> {
				every { id } returns 4
				every { type } returns ApiProjectEntity.Type.SCENE
				every { hash() } returns "h-4"
			})
		)
		coEvery {
			mockSynchronizers.sceneSynchronizer.storeEntity(any(), any(), any())
		} returns false

		val result = op.run(singleDownloadState(4))

		assertTrue(isSuccess(result))
		assertFalse(
			assertIs<EntityTransferState>(result.data).allSuccess,
			"A download whose store failed must not report the transfer as fully successful",
		)
	}

	private val redBag: PropertyBag = mapOf("board" to mapOf("color" to PropertyEntry("red", at = 1)))
	private val redAndPlacedBag: PropertyBag =
		mapOf("board" to redBag.getValue("board") + ("place:0a1b2c3d" to PropertyEntry("1,2,0", at = 2)))

	/** Serves note 4 with [serverBag] to a device whose copy, once stored, has the same text and [localBag]. */
	private fun serveNote(serverBag: PropertyBag?, localBag: PropertyBag): ApiProjectEntity.NoteEntity {
		val note = ApiProjectEntity.NoteEntity(
			id = 4,
			content = "text",
			created = Instant.fromEpochSeconds(1),
			props = serverBag,
		)
		coEvery { serverProjectApi.downloadEntity(any(), 4, any(), any(), any()) } returns
			Result.success(LoadEntityResponse(note))
		mockSynchronizers.noteSynchronizer.let { notes ->
			coEvery { notes.ownsEntity(4) } returns true
			coEvery { notes.getEntityHash(4) } returns note.hash()
			coEvery { notes.getBagHash(4) } returns PropertyBagHasher.hash(localBag)
			coEvery { notes.storeEntity(any(), any(), any()) } returns true
			coEvery { notes.uploadEntity(4, any(), any(), any(), any(), any(), any(), any()) } returns true
		}
		return note
	}

	private fun verifyNoteUploads(count: Int, originalHash: String? = null) = coVerify(exactly = count) {
		mockSynchronizers.noteSynchronizer.uploadEntity(
			4, any(), originalHash ?: any(), any(), any(), false, any(), any()
		)
	}

	@Test
	fun `a download sends the local bag hash`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		val note = serveNote(serverBag = redBag, localBag = redBag)

		op.run(singleDownloadState(4))

		coVerify(exactly = 1) {
			serverProjectApi.downloadEntity(any(), 4, note.hash(), PropertyBagHasher.hash(redBag), "sync-id")
		}
	}

	@Test
	fun `a downloaded note is pushed back when the local bag has more`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		val note = serveNote(serverBag = redBag, localBag = redAndPlacedBag)

		op.run(singleDownloadState(4))

		verifyNoteUploads(1, originalHash = note.hash())
		coVerify(exactly = 0) { syncJournal.recordBagChange() }
	}

	@Test
	fun `a downloaded note is not pushed back when the bags match`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		serveNote(serverBag = redBag, localBag = redBag)

		op.run(singleDownloadState(4))

		verifyNoteUploads(0)
	}

	@Test
	fun `a downloaded note is not pushed back when the server sent no bag`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		serveNote(serverBag = null, localBag = redBag)

		op.run(singleDownloadState(4))

		verifyNoteUploads(0)
	}

	@Test
	fun `a failed push of a bag leaves the server's hash as the baseline and the sync successful`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		val note = serveNote(serverBag = redBag, localBag = redAndPlacedBag)
		coEvery {
			mockSynchronizers.noteSynchronizer.uploadEntity(4, any(), any(), any(), any(), any(), any(), any())
		} returns false

		val result = op.run(singleDownloadState(4))

		assertTrue(isSuccess(result))
		assertTrue(assertIs<EntityTransferState>(result.data).allSuccess)
		verifyNoteUploads(1)
		coVerify(exactly = 1) { syncJournal.recordSyncedHash(any(), any()) }
		coVerify(exactly = 1) { syncJournal.recordSyncedHash(4, note.hash()) }
		coVerify(exactly = 1) { syncJournal.recordBagChange() }
	}

	@Test
	fun `a conflicting push of a bag asks nothing and leaves the server's hash as the baseline`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		val note = serveNote(serverBag = redBag, localBag = redAndPlacedBag)
		coEvery {
			mockSynchronizers.noteSynchronizer.uploadEntity(4, any(), any(), any(), any(), any(), any(), any())
		} coAnswers {
			arg<EntityConflictHandler<ApiProjectEntity.NoteEntity>>(3).invoke(note)
			true
		}
		val shownToUser = mutableListOf<ApiProjectEntity>()

		val result = op.execute(
			state = singleDownloadState(4),
			onProgress = { _, _ -> },
			onLog = {},
			onConflict = { shownToUser += it },
			onComplete = {},
		)

		assertTrue(isSuccess(result))
		assertTrue(assertIs<EntityTransferState>(result.data).allSuccess)
		verifyNoteUploads(1)
		assertEquals(emptyList(), shownToUser)
		coVerify(exactly = 1) { syncJournal.recordSyncedHash(4, note.hash()) }
		coVerify(exactly = 1) { syncJournal.recordBagChange() }
	}

	@Test
	fun `a failed push of a note whose bags match records no bag change`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		serveNote(serverBag = redBag, localBag = redBag)
		mockSynchronizers.noteSynchronizer.let { notes ->
			coEvery { notes.getEntityHash(4) } returns "enriched"
			coEvery { notes.hasUnsavedEdits(4) } returns false
			coEvery { notes.uploadEntity(4, any(), any(), any(), any(), any(), any(), any()) } returns false
		}

		op.run(singleDownloadState(4))

		verifyNoteUploads(1)
		coVerify(exactly = 0) { syncJournal.recordBagChange() }
	}

	@Test
	fun `a note whose text matches the server's has only its bag merged`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		val note = serveNote(serverBag = redBag, localBag = redBag)
		// Marked by an edit made after the text was hashed.
		coEvery { mockSynchronizers.noteSynchronizer.hasUnsavedEdits(4) } returns true

		val result = op.run(singleDownloadState(4))

		assertTrue(isSuccess(result))
		assertTrue(assertIs<EntityTransferState>(result.data).allSuccess)
		coVerify(exactly = 1) { mockSynchronizers.noteSynchronizer.mergeUnhashed(note) }
		coVerify(exactly = 0) { mockSynchronizers.noteSynchronizer.storeEntity(any(), any(), any()) }
		coVerify(exactly = 1) { syncJournal.recordSyncedHash(4, note.hash()) }
	}

	private val restoredBoards = RestoredBoards(at = 100, boardIds = setOf("0a1b2c3d"))

	/** Note [id] was restored, so it is dirty against the hash the backup's journal had for it. */
	private fun restoredNoteState(
		id: Int = 4,
		restored: RestoredBoards? = restoredBoards,
		newClientIds: List<Int> = emptyList(),
	): EntityDeleteOperationState {
		val base = singleDownloadState(id, newClientIds = newClientIds)
		val dirty = EntityOriginalState(id, "backup-hash")
		return EntityDeleteOperationState(
			onlyNew = false,
			clientSyncData = base.clientSyncData.copy(
				dirty = listOf(dirty),
				syncedHashes = mapOf(id to "backup-hash"),
				verifyAllEntities = true,
				restoredBoards = restored,
			),
			entityState = base.entityState,
			serverSyncData = base.serverSyncData,
			collatedIds = base.collatedIds.copy(dirtyEntities = mutableListOf(dirty)),
			maxId = id,
			newClientIds = newClientIds,
		)
	}

	private fun assertTransferred(expected: Boolean, result: CResult<SyncOperationState>) {
		assertTrue(isSuccess(result))
		assertEquals(expected, assertIs<EntityTransferState>(result.data).allSuccess)
	}

	@Test
	fun `a restored note takes the server's bag before it is uploaded`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		val note = serveNote(serverBag = redAndPlacedBag, localBag = redBag)
		coEvery { mockSynchronizers.noteSynchronizer.getEntityHash(4) } returns "restored-text"

		assertTransferred(true, op.run(restoredNoteState()))

		coVerifyOrder {
			serverProjectApi.downloadEntity(any(), 4, null, null, "sync-id")
			mockSynchronizers.noteSynchronizer.mergeUnhashed(note)
			mockSynchronizers.noteSynchronizer.uploadEntity(4, "sync-id", "backup-hash", any(), any(), false, any(), any())
		}
		verifyNoteUploads(1)
		coVerify(exactly = 0) { mockSynchronizers.noteSynchronizer.storeEntity(any(), any(), any()) }
		// The server's copy has not been agreed to: its text still has to be conflict-checked.
		coVerify(exactly = 0) { syncJournal.recordSyncedHash(any(), any()) }
	}

	@Test
	fun `a restored note the backup still lists as new takes the server's bag too`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		val note = serveNote(serverBag = redAndPlacedBag, localBag = redBag)

		assertTransferred(true, op.run(restoredNoteState(newClientIds = listOf(4))))

		coVerify(exactly = 1) { mockSynchronizers.noteSynchronizer.mergeUnhashed(note) }
		verifyNoteUploads(1, originalHash = "backup-hash")
	}

	@Test
	fun `a dirty note is uploaded without a download when no backup with boards was restored`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		serveNote(serverBag = redAndPlacedBag, localBag = redBag)

		for (restored in listOf(null, restoredBoards.copy(boardIds = emptySet()))) {
			assertTransferred(true, op.run(restoredNoteState(restored = restored)))
		}

		coVerify(exactly = 0) { serverProjectApi.downloadEntity(any(), any(), any(), any(), any()) }
		verifyNoteUploads(2, originalHash = "backup-hash")
	}

	@Test
	fun `only notes are downloaded before their upload after a restore`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(4) } returns true
		coEvery {
			mockSynchronizers.sceneSynchronizer.uploadEntity(4, any(), any(), any(), any(), any(), any(), any())
		} returns true

		assertTransferred(true, op.run(restoredNoteState()))

		coVerify(exactly = 0) { serverProjectApi.downloadEntity(any(), any(), any(), any(), any()) }
	}

	@Test
	fun `a note the server lacks is just uploaded`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		serveNote(serverBag = null, localBag = redBag)
		coEvery { serverProjectApi.downloadEntity(any(), 4, any(), any(), any()) } returns
			Result.failure(EntityNotFoundException(4))

		assertTransferred(true, op.run(restoredNoteState()))

		coVerify(exactly = 0) { mockSynchronizers.noteSynchronizer.mergeUnhashed(any()) }
		verifyNoteUploads(1, originalHash = "backup-hash")
	}

	@Test
	fun `a restored note whose bag can't be fetched is uploaded and the sync stays unfinished`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		serveNote(serverBag = null, localBag = redBag)
		coEvery { serverProjectApi.downloadEntity(any(), 4, any(), any(), any()) } returns
			Result.failure(IllegalStateException("timed out"))
		val state = restoredNoteState()

		assertTransferred(false, op.run(state))

		verifyNoteUploads(1, originalHash = "backup-hash")
		assertEquals(emptyList(), state.collatedIds.dirtyEntities)
	}

	@Test
	fun `a restored note whose bag can't be stored is uploaded and the sync stays unfinished`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		serveNote(serverBag = redAndPlacedBag, localBag = redBag)
		coEvery { mockSynchronizers.noteSynchronizer.mergeUnhashed(any()) } throws IllegalStateException("disk full")

		assertTransferred(false, op.run(restoredNoteState()))

		verifyNoteUploads(1, originalHash = "backup-hash")
	}

	@Test
	fun `a restored note ignores the bag of another entity sent in its place`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		val note = serveNote(serverBag = redAndPlacedBag, localBag = redBag)
		val scene = mockk<ApiProjectEntity.SceneEntity> {
			every { id } returns 4
			every { type } returns ApiProjectEntity.Type.SCENE
		}

		for (wrong in listOf(LoadEntityResponse(note.copy(id = 5)), LoadEntityResponse(scene))) {
			coEvery { serverProjectApi.downloadEntity(any(), 4, any(), any(), any()) } returns
				Result.success(wrong)
			assertTransferred(false, op.run(restoredNoteState()))
		}

		coVerify(exactly = 0) { mockSynchronizers.noteSynchronizer.mergeUnhashed(any()) }
		coVerify(exactly = 0) { mockSynchronizers.sceneSynchronizer.mergeUnhashed(any()) }
	}

	@Test
	fun `a dead sync session found while fetching a restored note's bag stops the transfer`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		serveNote(serverBag = null, localBag = redBag)
		coEvery { serverProjectApi.downloadEntity(any(), 4, any(), any(), any()) } returns
			Result.failure(
				HttpFailureException(
					HttpStatusCode.BadRequest,
					HttpResponseError("Error", "Invalid session", ApiErrorCode.SYNC_SESSION_INVALID),
				)
			)

		assertFailsWith<HttpFailureException> { op.run(restoredNoteState()) }

		verifyNoteUploads(0)
	}

	@Test
	fun `a note whose text matches the server's leaves the statistics alone`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		serveNote(serverBag = redBag, localBag = redBag)

		op.run(singleDownloadState(4))

		coVerify(exactly = 0) { syncStatisticsRefresher.contentChanged() }
	}

	@Test
	fun `a note whose text differs from the server's is stored whole`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		val note = serveNote(serverBag = redBag, localBag = redBag)
		coEvery { mockSynchronizers.noteSynchronizer.getEntityHash(4) } returns "older-text"

		op.run(singleDownloadState(4))

		coVerify(exactly = 1) { mockSynchronizers.noteSynchronizer.storeEntity(note, any(), any()) }
		coVerify(exactly = 0) { mockSynchronizers.noteSynchronizer.mergeUnhashed(any()) }
		coVerify(exactly = 1) { syncStatisticsRefresher.contentChanged() }
	}

	@Test
	fun `a failed merge of a bag records no baseline and fails the transfer`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		serveNote(serverBag = redBag, localBag = redBag)
		coEvery { mockSynchronizers.noteSynchronizer.mergeUnhashed(any()) } throws IllegalStateException("disk full")

		val result = op.run(singleDownloadState(4))

		assertTrue(isSuccess(result))
		assertFalse(assertIs<EntityTransferState>(result.data).allSuccess)
		coVerify(exactly = 0) { syncJournal.recordSyncedHash(any(), any()) }
	}

	@ParameterizedTest
	@EnumSource(ApiProjectEntity.Type::class)
	fun `an entity deleted here during the sync is not stored again`(entityType: ApiProjectEntity.Type) = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		val entityClass = when (entityType) {
			ApiProjectEntity.Type.SCENE -> ApiProjectEntity.SceneEntity::class
			ApiProjectEntity.Type.NOTE -> ApiProjectEntity.NoteEntity::class
			ApiProjectEntity.Type.TIMELINE_EVENT -> ApiProjectEntity.TimelineEventEntity::class
			ApiProjectEntity.Type.ENCYCLOPEDIA_ENTRY -> ApiProjectEntity.EncyclopediaEntryEntity::class
			ApiProjectEntity.Type.SCENE_DRAFT -> ApiProjectEntity.SceneDraftEntity::class
			ApiProjectEntity.Type.IMAGE -> ApiProjectEntity.ImageEntity::class
		}
		val entity: ApiProjectEntity = mockkClass(entityClass)
		every { entity.id } returns 4
		every { entity.type } returns entityType
		every { entity.hash() } returns "server-hash-4"
		coEvery { serverProjectApi.downloadEntity(any(), 4, any(), any(), any()) } returns
			Result.success(mockk { every { this@mockk.entity } returns entity })
		coEvery { syncJournal.deletedIds() } returns setOf(4)

		val result = op.run(singleDownloadState(4))

		coVerify(exactly = 0) {
			mockSynchronizers.sceneSynchronizer.storeEntity(any(), any(), any())
			mockSynchronizers.noteSynchronizer.storeEntity(any(), any(), any())
			mockSynchronizers.timelineSynchronizer.storeEntity(any(), any(), any())
			mockSynchronizers.encyclopediaSynchronizer.storeEntity(any(), any(), any())
			mockSynchronizers.sceneDraftSynchronizer.storeEntity(any(), any(), any())
			mockSynchronizers.imageSynchronizer.storeEntity(any(), any(), any())
			syncJournal.recordSyncedHash(any(), any())
			syncStatisticsRefresher.contentChanged()
		}
		assertTrue(isSuccess(result))
		assertTrue(assertIs<EntityTransferState>(result.data).allSuccess)
	}

	private fun serveScene(sceneId: Int) {
		coEvery { serverProjectApi.downloadEntity(any(), sceneId, any(), any(), any()) } returns Result.success(
			LoadEntityResponse(mockk<ApiProjectEntity.SceneEntity> {
				every { id } returns sceneId
				every { type } returns ApiProjectEntity.Type.SCENE
				every { hash() } returns "server-hash-$sceneId"
			})
		)
	}

	@Test
	fun `download - an entity that throws while being stored fails alone and the rest still transfer`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		serveScene(4)
		serveScene(5)
		coEvery {
			mockSynchronizers.sceneSynchronizer.storeEntity(match { it.id == 4 }, any(), any())
		} throws IllegalArgumentException("Illegal char in path")
		coEvery {
			mockSynchronizers.sceneSynchronizer.storeEntity(match { it.id == 5 }, any(), any())
		} returns true

		val result = op.run(singleDownloadState(5, idSequence = listOf(4, 5)))

		assertTrue(isSuccess(result))
		assertFalse(assertIs<EntityTransferState>(result.data).allSuccess)
		coVerify(exactly = 0) { syncJournal.recordSyncedHash(4, any()) }
		coVerify(exactly = 1) { syncJournal.recordSyncedHash(5, "server-hash-5") }
	}

	@Test
	fun `download - a dead sync session found while storing stops the transfer`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		serveScene(4)
		coEvery { mockSynchronizers.sceneSynchronizer.storeEntity(any(), any(), any()) } throws
			HttpFailureException(
				statusCode = HttpStatusCode.BadRequest,
				error = HttpResponseError("Error", "Invalid session", ApiErrorCode.SYNC_SESSION_INVALID),
			)

		assertFailsWith<HttpFailureException> { op.run(singleDownloadState(4)) }
	}

	@Test
	fun `download - server returns a different id than requested is rejected`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		// Requested id 4, but a hostile server answers with a forged entity carrying id 7.
		coEvery {
			serverProjectApi.downloadEntity(any(), 4, any(), any(), any())
		} returns Result.success(
			LoadEntityResponse(mockk<ApiProjectEntity.SceneEntity> {
				every { id } returns 7
				every { type } returns ApiProjectEntity.Type.SCENE
				every { hash() } returns "forged-hash-7"
			})
		)

		val logs = mutableListOf<SyncLogMessage>()
		val result = op.execute(
			state = singleDownloadState(4),
			onProgress = { _, _ -> },
			onLog = { logs.add(it) },
			onConflict = {},
			onComplete = {},
		)

		assertTrue(isSuccess(result))
		assertFalse(assertIs<EntityTransferState>(result.data).allSuccess)
		// The forged entity is never stored and never poisons the conflict baseline.
		coVerify(exactly = 0) { mockSynchronizers.sceneSynchronizer.storeEntity(any(), any(), any()) }
		coVerify(exactly = 0) { syncJournal.recordSyncedHash(7, any()) }
		coVerify(exactly = 0) { syncJournal.recordSyncedHash(4, any()) }
		assertTrue(logs.any { it.level == SyncLogLevel.ERROR })
	}

	@Test
	fun `download - server returns a different type than the client owns is rejected`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		// The client already owns id 4 as a Scene...
		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(4) } returns true
		// ...but the server steers the same id into a Note, attempting a type confusion.
		coEvery {
			serverProjectApi.downloadEntity(any(), 4, any(), any(), any())
		} returns Result.success(
			LoadEntityResponse(mockk<ApiProjectEntity.NoteEntity> {
				every { id } returns 4
				every { type } returns ApiProjectEntity.Type.NOTE
				every { hash() } returns "wrong-type-hash-4"
			})
		)

		val logs = mutableListOf<SyncLogMessage>()
		val result = op.execute(
			state = singleDownloadState(4),
			onProgress = { _, _ -> },
			onLog = { logs.add(it) },
			onConflict = {},
			onComplete = {},
		)

		assertTrue(isSuccess(result))
		assertFalse(assertIs<EntityTransferState>(result.data).allSuccess)
		// Neither repository is written, and no hash is recorded for the contested id.
		coVerify(exactly = 0) { mockSynchronizers.noteSynchronizer.storeEntity(any(), any(), any()) }
		coVerify(exactly = 0) { mockSynchronizers.sceneSynchronizer.storeEntity(any(), any(), any()) }
		coVerify(exactly = 0) { syncJournal.recordSyncedHash(4, any()) }
		assertTrue(logs.any { it.level == SyncLogLevel.ERROR })
	}

	@Test
	fun `download - a new entity the client does not own is stored and its hash recorded`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		// No synchronizer owns id 4 (findEntityType == null), so the type check must allow it.
		coEvery {
			serverProjectApi.downloadEntity(any(), 4, any(), any(), any())
		} returns Result.success(
			LoadEntityResponse(mockk<ApiProjectEntity.SceneEntity> {
				every { id } returns 4
				every { type } returns ApiProjectEntity.Type.SCENE
				every { hash() } returns "new-hash-4"
			})
		)
		coEvery {
			mockSynchronizers.sceneSynchronizer.storeEntity(any(), any(), any())
		} returns true

		val result = op.run(singleDownloadState(4))

		assertTrue(isSuccess(result))
		assertTrue(assertIs<EntityTransferState>(result.data).allSuccess)
		coVerify(exactly = 1) { mockSynchronizers.sceneSynchronizer.storeEntity(any(), any(), any()) }
		coVerify(exactly = 1) { syncJournal.recordSyncedHash(4, "new-hash-4") }
	}

	@Test
	fun `download - matching id and owned type is stored and its hash recorded`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		// Client owns id 4 as a Scene and the server agrees on both id and type.
		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(4) } returns true
		coEvery {
			serverProjectApi.downloadEntity(any(), 4, any(), any(), any())
		} returns Result.success(
			LoadEntityResponse(mockk<ApiProjectEntity.SceneEntity> {
				every { id } returns 4
				every { type } returns ApiProjectEntity.Type.SCENE
				every { hash() } returns "matching-hash-4"
			})
		)
		coEvery {
			mockSynchronizers.sceneSynchronizer.storeEntity(any(), any(), any())
		} returns true

		val result = op.run(singleDownloadState(4))

		assertTrue(isSuccess(result))
		assertTrue(assertIs<EntityTransferState>(result.data).allSuccess)
		coVerify(exactly = 1) { mockSynchronizers.sceneSynchronizer.storeEntity(any(), any(), any()) }
		coVerify(exactly = 1) { syncJournal.recordSyncedHash(4, "matching-hash-4") }
	}

	@Test
	fun `download - a stored scene marks the statistics stale`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { serverProjectApi.downloadEntity(any(), 4, any(), any(), any()) } returns Result.success(
			LoadEntityResponse(mockk<ApiProjectEntity.SceneEntity> {
				every { id } returns 4
				every { type } returns ApiProjectEntity.Type.SCENE
				every { hash() } returns "hash-4"
			})
		)
		coEvery { mockSynchronizers.sceneSynchronizer.storeEntity(any(), any(), any()) } returns true

		op.run(singleDownloadState(4))

		coVerify(exactly = 1) { syncStatisticsRefresher.contentChanged() }
	}

	@Test
	fun `download - a stored note marks the statistics stale`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { serverProjectApi.downloadEntity(any(), 4, any(), any(), any()) } returns Result.success(
			LoadEntityResponse(mockk<ApiProjectEntity.NoteEntity> {
				every { id } returns 4
				every { type } returns ApiProjectEntity.Type.NOTE
				every { hash() } returns "hash-4"
			})
		)
		coEvery { mockSynchronizers.noteSynchronizer.storeEntity(any(), any(), any()) } returns true

		op.run(singleDownloadState(4))

		coVerify(exactly = 1) { syncStatisticsRefresher.contentChanged() }
	}

	@Test
	fun `download - a stored timeline event marks the statistics stale`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { serverProjectApi.downloadEntity(any(), 4, any(), any(), any()) } returns Result.success(
			LoadEntityResponse(mockk<ApiProjectEntity.TimelineEventEntity> {
				every { id } returns 4
				every { type } returns ApiProjectEntity.Type.TIMELINE_EVENT
				every { hash() } returns "hash-4"
			})
		)
		coEvery { mockSynchronizers.timelineSynchronizer.storeEntity(any(), any(), any()) } returns true

		op.run(singleDownloadState(4))

		coVerify(exactly = 1) { syncStatisticsRefresher.contentChanged() }
	}

	@Test
	fun `download - the mark is saved before the scene is stored, so a cancel between keeps it`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { serverProjectApi.downloadEntity(any(), 4, any(), any(), any()) } returns Result.success(
			LoadEntityResponse(mockk<ApiProjectEntity.SceneEntity> {
				every { id } returns 4
				every { type } returns ApiProjectEntity.Type.SCENE
				every { hash() } returns "hash-4"
			})
		)
		coEvery { mockSynchronizers.sceneSynchronizer.storeEntity(any(), any(), any()) } throws
			CancellationException("Sync cancelled")

		assertFailsWith<CancellationException> { op.run(singleDownloadState(4)) }

		coVerify(exactly = 1) { syncStatisticsRefresher.contentChanged() }
		coVerifyOrder {
			syncStatisticsRefresher.contentChanged()
			mockSynchronizers.sceneSynchronizer.storeEntity(any(), any(), any())
		}
	}

	@Test
	fun `upload - the version chosen for a scene conflict marks the statistics stale before it is stored`() =
		runTest {
			val op = createOperation(getProjectDef(PROJECT_2_NAME))
			val serverCopy = mockk<ApiProjectEntity.SceneEntity> {
				every { id } returns 4
				every { type } returns ApiProjectEntity.Type.SCENE
			}
			coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(4) } returns true
			// The upload meets a conflict: the synchronizer shows the server's copy, then stores the choice.
			coEvery {
				mockSynchronizers.sceneSynchronizer.uploadEntity(4, any(), any(), any(), any(), any(), any(), any())
			} coAnswers {
				arg<EntityConflictHandler<ApiProjectEntity.SceneEntity>>(3).invoke(serverCopy)
				arg<suspend (ApiProjectEntity.SceneEntity) -> Unit>(7).invoke(serverCopy)
				true
			}
			val shownToUser = mutableListOf<ApiProjectEntity>()

			op.execute(
				state = singleDownloadState(4, newClientIds = listOf(4)),
				onProgress = { _, _ -> },
				onLog = {},
				onConflict = { shownToUser += it },
				onComplete = {},
			)

			coVerify(exactly = 1) { syncStatisticsRefresher.contentChanged() }
			assertEquals(listOf<ApiProjectEntity>(serverCopy), shownToUser)
		}

	@Test
	fun `download - a scene with unsaved edits is left alone and keeps its baseline`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(4) } returns true
		coEvery { mockSynchronizers.sceneSynchronizer.hasUnsavedEdits(4) } returns true
		coEvery {
			serverProjectApi.downloadEntity(any(), 4, any(), any(), any())
		} returns Result.success(
			LoadEntityResponse(mockk<ApiProjectEntity.SceneEntity> {
				every { id } returns 4
				every { type } returns ApiProjectEntity.Type.SCENE
				every { hash() } returns "server-hash-4"
			})
		)

		val result = op.run(singleDownloadState(4))

		assertTrue(isSuccess(result))
		assertTrue(assertIs<EntityTransferState>(result.data).allSuccess)
		coVerify(exactly = 0) { mockSynchronizers.sceneSynchronizer.storeEntity(any(), any(), any()) }
		coVerify(exactly = 0) { syncJournal.recordSyncedHash(any(), any()) }
	}

	@Test
	fun `download - entity missing from server but present locally is re-uploaded to heal`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		// Owned locally, but not dirty/new and not newer than the server, so it takes the
		// download branch — then the server reports it gone while we still hold a copy.
		// Known deletions never reach this point, so the local copy is the surviving truth.
		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(4) } returns true
		coEvery {
			mockSynchronizers.sceneSynchronizer.uploadEntity(4, any(), null, any(), any(), false, any(), any())
		} returns true

		coEvery {
			serverProjectApi.downloadEntity(any(), 4, any(), any(), any())
		} returns Result.failure(EntityNotFoundException(4))

		val result = op.run(singleDownloadState(4))

		assertTrue(isSuccess(result))
		assertTrue(assertIs<EntityTransferState>(result.data).allSuccess)
		coVerify(exactly = 1) {
			mockSynchronizers.sceneSynchronizer.uploadEntity(4, any(), null, any(), any(), false, any(), any())
		}
		coVerify(exactly = 0) { serverProjectApi.deleteId(any(), 4, any()) }
	}

	@Test
	fun `download - a generic server failure marks the transfer unsuccessful`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery {
			serverProjectApi.downloadEntity(any(), 4, any(), any(), any())
		} returns Result.failure(RuntimeException("network down"))

		val result = op.run(singleDownloadState(4))

		assertTrue(isSuccess(result))
		assertFalse(assertIs<EntityTransferState>(result.data).allSuccess)
	}

	@Test
	fun `download - a sync session the server no longer has stops the transfer`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery {
			serverProjectApi.downloadEntity(any(), 4, any(), any(), any())
		} returns Result.failure(
			HttpFailureException(
				HttpStatusCode.BadRequest,
				HttpResponseError(error = "Invalid Sync ID", displayMessage = "nope", errorCode = ApiErrorCode.SYNC_SESSION_INVALID),
			)
		)

		val thrown = assertFailsWith<HttpFailureException> { op.run(singleDownloadState(4)) }

		assertEquals(ApiErrorCode.SYNC_SESSION_INVALID, thrown.error.errorCode)
	}

	@Test
	fun `upload - a failed entity upload marks the transfer unsuccessful`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		// Owned and newly created, so it takes the upload branch — which then fails.
		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(4) } returns true
		coEvery {
			mockSynchronizers.sceneSynchronizer.uploadEntity(4, any(), any(), any(), any(), any(), any(), any())
		} returns false

		val result = op.run(singleDownloadState(4, newClientIds = listOf(4)))

		assertTrue(isSuccess(result))
		assertFalse(assertIs<EntityTransferState>(result.data).allSuccess)
	}

	@Test
	fun `onlyNew - an unowned new id is skipped as a successful no-op`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		// No synchronizer owns 99, so the upload helper logs a warning and skips it.

		val result = op.run(singleDownloadState(99, onlyNew = true, newClientIds = listOf(99)))

		assertTrue(isSuccess(result))
		assertTrue(assertIs<EntityTransferState>(result.data).allSuccess)
		coVerify(exactly = 0) {
			mockSynchronizers.sceneSynchronizer.uploadEntity(99, any(), any(), any(), any(), any(), any(), any())
		}
	}

	@Test
	fun `download - a failed remote delete during cleanup still completes the transfer`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		// Missing from both server and client, so it's cleaned up remotely — but the delete fails.
		coEvery {
			serverProjectApi.downloadEntity(any(), 4, any(), any(), any())
		} returns Result.failure(EntityNotFoundException(4))
		coEvery { serverProjectApi.deleteId(any(), 4, any()) } returns
			Result.failure(RuntimeException("delete rejected"))

		val logs = mutableListOf<SyncLogMessage>()
		val result = op.execute(
			state = singleDownloadState(4),
			onProgress = { _, _ -> },
			onLog = { logs.add(it) },
			onConflict = {},
			onComplete = {},
		)

		assertTrue(isSuccess(result))
		assertTrue(assertIs<EntityTransferState>(result.data).allSuccess)
		assertTrue(logs.any { it.level == SyncLogLevel.ERROR })
	}

	@Test
	fun `onlyNew - uploads each new client entity`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(20) } returns true
		coEvery {
			mockSynchronizers.sceneSynchronizer.uploadEntity(20, any(), any(), any(), any(), any(), any(), any())
		} returns true

		val state = singleDownloadState(20, onlyNew = true, newClientIds = listOf(20))
		val result = op.run(state)

		assertTrue(isSuccess(result))
		assertTrue(assertIs<EntityTransferState>(result.data).allSuccess)
		coVerify(exactly = 1) {
			mockSynchronizers.sceneSynchronizer.uploadEntity(20, any(), any(), any(), any(), any(), any(), any())
		}
	}
}
