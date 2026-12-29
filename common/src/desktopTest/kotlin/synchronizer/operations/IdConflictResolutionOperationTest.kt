package synchronizer.operations

import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncStatisticsRefresher
import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.base.http.ApiErrorCode
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.EntityType
import com.darkrockstudios.apps.hammer.base.http.HttpResponseError
import com.darkrockstudios.apps.hammer.base.http.LoadEntityResponse
import com.darkrockstudios.apps.hammer.base.http.ProjectSynchronizationBegan
import com.darkrockstudios.apps.hammer.base.http.createJsonSerializer
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.id.datasources.*
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.*
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.IdConflictResolutionOperation
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.common.server.EntityNotFoundException
import com.darkrockstudios.apps.hammer.common.server.EntityNotModifiedException
import com.darkrockstudios.apps.hammer.common.server.HttpFailureException
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import getProjectDef
import io.ktor.http.HttpStatusCode
import io.mockk.*
import io.mockk.impl.annotations.MockK
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import synchronizer.MockSynchronizers
import synchronizer.addSynchronizers
import utils.BaseTest
import utils.TestStrRes
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

class IdConflictResolutionOperationTest : BaseTest() {

	private lateinit var mockSynchronizers: MockSynchronizers

	@MockK(relaxed = true)
	private lateinit var idAllocator: IdAllocator

	@MockK
	private lateinit var serverProjectApi: ServerProjectApi

	private lateinit var strRes: TestStrRes

	@MockK(relaxed = true)
	private lateinit var syncStatisticsRefresher: SyncStatisticsRefresher

	@BeforeEach
	override fun setup() {
		super.setup()
		MockKAnnotations.init(this)

		strRes = TestStrRes()
		mockSynchronizers = MockSynchronizers(false)
		mockSynchronizers.synchronizers.forEach { coEvery { it.getEntityHash(any()) } returns "local-hash" }
		coEvery { serverProjectApi.downloadEntity(any(), any(), any(), any()) } answers {
			Result.failure(EntityNotFoundException(secondArg()))
		}
	}

	private fun configureKoin(projectDef: ProjectDef) {
		setupKoin(module {
			scope<ProjectDefScope> {
				scoped<ProjectDef> { projectDef }

				addSynchronizers(mockSynchronizers)

				// A real SyncJournal looks these up when it is created.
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
		createJournal: () -> SyncJournal = { mockk(relaxed = true) },
	): IdConflictResolutionOperation {
		configureKoin(projectDef)
		val entitySynchronizers = EntitySynchronizers(projectDef)
		val syncJournal = createJournal()
		return IdConflictResolutionOperation(
			projectDef = projectDef,
			idAllocator = idAllocator,
			entitySynchronizers = entitySynchronizers,
			syncStatisticsRefresher = syncStatisticsRefresher,
			syncJournal = syncJournal,
			serverProjectApi = serverProjectApi,
			entityReIdService = EntityReIdService(projectDef, entitySynchronizers, syncJournal, syncStatisticsRefresher),
		)
	}

	@Test
	fun `Golden Path`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val op = createOperation(projectDef)
		val told = mutableListOf<Pair<ProjectDef, List<EntityIdChange>>>()
		loadKoinModules(module { single<EntityIdChangeListener> { EntityIdChangeListener { project, changes -> told += project to changes } } })
		coEvery { idAllocator.findNextId() } just Runs
		coEvery { idAllocator.peekLastId() } returns 11

		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(11) } returns true
		coEvery { mockSynchronizers.sceneSynchronizer.deleteEntityLocal(any(), any()) } just Runs
		coEvery { mockSynchronizers.sceneSynchronizer.reIdEntity(any(), any()) } returns emptySet()

		val onProgress = mockk<suspend (Float, SyncLogMessage?) -> Unit>(relaxed = true)
		val onLog = mockk<OnSyncLog>(relaxed = true)
		val onConflict = mockk<EntityConflictHandler<ApiProjectEntity>>(relaxed = true)
		val onComplete = mockk<suspend (Boolean) -> Unit>(relaxed = true)

		val initialState = CollateIdsState(
			onlyNew = false,
			clientSyncData = projectData,
			entityState = entityState,
			serverSyncData = beganResponse,
			collatedIds = collatedIds,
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
		assertIs<IdConflictResolutionState>(data)

		assertEquals(12, data.maxId)
		assertEquals(listOf(12), data.newClientIds)
		// The remap must also land in the client sync data that later operations persist.
		assertEquals(listOf(12), data.clientSyncData.newIds)
		assertEquals(12, data.clientSyncData.lastId)
		assertEquals(
			produceEntityStateList(1, 3) + EntityOriginalState(12, "old-hash-11"),
			data.clientSyncData.dirty
		)

		// The deletion needs its own mark: a recount after the re-ID clears the first one.
		coVerifyOrder {
			syncStatisticsRefresher.contentChanged()
			mockSynchronizers.sceneSynchronizer.reIdEntity(11, 12)
			syncStatisticsRefresher.contentChanged()
			mockSynchronizers.sceneSynchronizer.deleteEntityLocal(11, any())
		}
		assertEquals(listOf(projectDef to listOf(EntityIdChange(EntityType.Scene, 11, 12))), told)
	}

	@Test
	fun `Phantom newId owned by no synchronizer is skipped, not fatal`() = runTest {
		// Reproduces the production "Entity X not found for reId" wedge: a newId
		// that no local entity backs (created then deleted before a successful
		// sync). Once the server's lastId climbs past it, the re-ID branch fires
		// and used to throw, aborting every sync forever. It must instead skip
		// the phantom so the sync can finish and clear it.
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { idAllocator.findNextId() } just Runs
		coEvery { idAllocator.peekLastId() } returns 50

		// No synchronizer owns the phantom id.
		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(any()) } returns false
		coEvery { mockSynchronizers.noteSynchronizer.ownsEntity(any()) } returns false
		coEvery { mockSynchronizers.timelineSynchronizer.ownsEntity(any()) } returns false
		coEvery { mockSynchronizers.encyclopediaSynchronizer.ownsEntity(any()) } returns false
		coEvery { mockSynchronizers.sceneDraftSynchronizer.ownsEntity(any()) } returns false
		coEvery { mockSynchronizers.imageSynchronizer.ownsEntity(any()) } returns false

		val phantomClientData = ProjectSynchronizationData(
			lastId = 50,
			newIds = listOf(50),
			lastSync = Instant.fromEpochSeconds(123456),
			dirty = emptyList(),
			deletedIds = emptySet(),
		)
		// Server lastId is past the phantom, so the re-ID branch activates.
		val serverBegan = ProjectSynchronizationBegan(
			syncId = "sync-id",
			lastSync = Instant.fromEpochSeconds(1234567),
			lastId = 60,
			idSequence = emptyList(),
			deletedIds = emptySet(),
		)
		val emptyCollatedIds = CollateIdsState.CollatedIds(
			combinedDeletions = emptySet(),
			serverDeletedIds = emptySet(),
			newlyDeletedIds = emptySet(),
			dirtyEntities = mutableListOf(),
		)

		val onProgress = mockk<suspend (Float, SyncLogMessage?) -> Unit>(relaxed = true)
		val onLog = mockk<OnSyncLog>(relaxed = true)
		val onConflict = mockk<EntityConflictHandler<ApiProjectEntity>>(relaxed = true)
		val onComplete = mockk<suspend (Boolean) -> Unit>(relaxed = true)

		val initialState = CollateIdsState(
			onlyNew = false,
			clientSyncData = phantomClientData,
			entityState = entityState,
			serverSyncData = serverBegan,
			collatedIds = emptyCollatedIds,
		)

		val result = op.execute(
			state = initialState,
			onProgress = onProgress,
			onLog = onLog,
			onConflict = onConflict,
			onComplete = onComplete,
		)

		assertTrue(isSuccess(result))
		coVerify(exactly = 0) { mockSynchronizers.sceneSynchronizer.reIdEntity(any(), any()) }
		coVerify(exactly = 0) { mockSynchronizers.encyclopediaSynchronizer.reIdEntity(any(), any()) }
	}

	@Test
	fun `New IDs are assigned above local max when server lastId regressed`() = runTest {
		// Guards against server-side data loss: if the server reports a lastId
		// lower than an existing local entity's ID, new IDs must still be assigned
		// above the local max. Seeding only from serverLastId would hand out IDs
		// that collide with - and clobber - real local entities.
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { idAllocator.findNextId() } just Runs
		coEvery { idAllocator.peekLastId() } returns 100 // local max entity id

		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(30) } returns true
		coEvery { mockSynchronizers.sceneSynchronizer.reIdEntity(any(), any()) } returns emptySet()

		val clientData = ProjectSynchronizationData(
			lastId = 100,
			newIds = listOf(30),
			lastSync = Instant.fromEpochSeconds(123456),
			dirty = emptyList(),
			deletedIds = emptySet(),
		)
		// Server reports a lastId below the local max - the regression we guard against.
		val serverBegan = ProjectSynchronizationBegan(
			syncId = "sync-id",
			lastSync = Instant.fromEpochSeconds(1234567),
			lastId = 50,
			idSequence = emptyList(),
			deletedIds = emptySet(),
		)
		val emptyCollatedIds = CollateIdsState.CollatedIds(
			combinedDeletions = emptySet(),
			serverDeletedIds = emptySet(),
			newlyDeletedIds = emptySet(),
			dirtyEntities = mutableListOf(),
		)

		val onProgress = mockk<suspend (Float, SyncLogMessage?) -> Unit>(relaxed = true)
		val onLog = mockk<OnSyncLog>(relaxed = true)
		val onConflict = mockk<EntityConflictHandler<ApiProjectEntity>>(relaxed = true)
		val onComplete = mockk<suspend (Boolean) -> Unit>(relaxed = true)

		val initialState = CollateIdsState(
			onlyNew = false,
			clientSyncData = clientData,
			entityState = entityState,
			serverSyncData = serverBegan,
			collatedIds = emptyCollatedIds,
		)

		val result = op.execute(
			state = initialState,
			onProgress = onProgress,
			onLog = onLog,
			onConflict = onConflict,
			onComplete = onComplete,
		)

		assertTrue(isSuccess(result))
		// Must land above the local max (101), not 51 which would clobber a real entity.
		coVerify { mockSynchronizers.sceneSynchronizer.reIdEntity(30, 101) }
	}

	private fun stubNobodyOwns() {
		mockSynchronizers.synchronizers.forEach { sync ->
			coEvery { sync.ownsEntity(any()) } returns false
		}
	}

	private suspend fun runResolution(
		op: IdConflictResolutionOperation,
		clientData: ProjectSynchronizationData,
		serverLastId: Int,
		collatedDirty: List<EntityOriginalState> = emptyList(),
		serverDeletedIds: Set<Int> = emptySet(),
	): IdConflictResolutionState {
		val state = CollateIdsState(
			onlyNew = false,
			clientSyncData = clientData,
			entityState = entityState,
			serverSyncData = ProjectSynchronizationBegan(
				syncId = "sync-id",
				lastSync = Instant.fromEpochSeconds(1234567),
				lastId = serverLastId,
				idSequence = emptyList(),
				deletedIds = serverDeletedIds,
			),
			collatedIds = CollateIdsState.CollatedIds(
				combinedDeletions = serverDeletedIds,
				serverDeletedIds = serverDeletedIds,
				newlyDeletedIds = emptySet(),
				dirtyEntities = collatedDirty.toMutableList(),
			),
		)
		val result = op.execute(state, { _, _ -> }, {}, {}, {})
		assertTrue(isSuccess(result))
		return assertIs<IdConflictResolutionState>(result.data)
	}

	@Test
	fun `Only new ids whose server copy isn't ours are re-IDed`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { idAllocator.findNextId() } just Runs
		coEvery { idAllocator.peekLastId() } returns 11
		stubNobodyOwns()
		coEvery { mockSynchronizers.noteSynchronizer.ownsEntity(any()) } returns true
		coEvery { mockSynchronizers.noteSynchronizer.reIdEntity(any(), any()) } returns emptySet()
		coEvery { mockSynchronizers.noteSynchronizer.createEntityForId(10) } returns
			ApiProjectEntity.NoteEntity(id = 10, content = "", created = Instant.fromEpochSeconds(0))
		coEvery { serverProjectApi.downloadEntity(any(), 10, "uploaded-10", "sync-id") } returns
			Result.failure(EntityNotModifiedException(10))

		val clientData = ProjectSynchronizationData(
			lastId = 11,
			newIds = listOf(10, 11),
			lastSync = Instant.fromEpochSeconds(123456),
			dirty = listOf(EntityOriginalState(10, null), EntityOriginalState(11, null)),
			deletedIds = emptySet(),
			syncedHashes = mapOf(10 to "uploaded-10"),
		)

		val data = runResolution(op, clientData, serverLastId = 11)

		assertEquals(listOf(10, 12), data.newClientIds)
		assertEquals(listOf(10, 12), data.clientSyncData.dirty.map { it.id })
		coVerify(exactly = 1) { mockSynchronizers.noteSynchronizer.reIdEntity(any(), any()) }
	}

	@Test
	fun `A server error that isn't about the entity's content stops before any re-ID`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		stubNobodyOwns()
		coEvery { mockSynchronizers.noteSynchronizer.ownsEntity(11) } returns true
		coEvery { serverProjectApi.downloadEntity(any(), any(), any(), any()) } returns
			Result.failure(HttpFailureException(HttpStatusCode.InternalServerError, HttpResponseError("", "")))

		assertFailsWith<HttpFailureException> { runResolution(op, newIdsData(11), serverLastId = 11) }

		coVerify(exactly = 0) { mockSynchronizers.noteSynchronizer.reIdEntity(any(), any()) }
	}

	@Test
	fun `A server error about the entity's content re-IDs it`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { idAllocator.peekLastId() } returns 11
		stubNobodyOwns()
		coEvery { mockSynchronizers.noteSynchronizer.ownsEntity(11) } returns true
		coEvery { mockSynchronizers.noteSynchronizer.reIdEntity(11, 12) } returns emptySet()
		val unreadable = HttpResponseError("", "", errorCode = ApiErrorCode.ENTITY_UNREADABLE)
		coEvery { serverProjectApi.downloadEntity(any(), 11, any(), any()) } returns
			Result.failure(HttpFailureException(HttpStatusCode.InternalServerError, unreadable))

		val data = runResolution(op, newIdsData(11), serverLastId = 11)

		assertEquals(listOf(12), data.newClientIds)
	}

	@Test
	fun `A server copy that matches the local entity keeps its id and becomes the baseline`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { idAllocator.peekLastId() } returns 11
		stubNobodyOwns()
		val note = ApiProjectEntity.NoteEntity(id = 11, content = "Edited", created = Instant.fromEpochSeconds(0))
		coEvery { mockSynchronizers.noteSynchronizer.ownsEntity(11) } returns true
		coEvery { mockSynchronizers.noteSynchronizer.getEntityHash(11) } returns note.hash()
		coEvery { serverProjectApi.downloadEntity(any(), 11, "first-upload", any()) } returns
			Result.success(LoadEntityResponse(note))
		val clientData = newIdsData(11).copy(syncedHashes = mapOf(11 to "first-upload"))

		val data = runResolution(op, clientData, serverLastId = 11)

		assertEquals(listOf(11), data.newClientIds)
		assertEquals(mapOf(11 to note.hash()), data.clientSyncData.syncedHashes)
	}

	@Test
	fun `A matching entity is re-IDed if it refers to a re-IDed one, even through others`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { idAllocator.peekLastId() } returns 13
		stubNobodyOwns()
		val timeline = mockSynchronizers.timelineSynchronizer
		coEvery { timeline.ownsEntity(any()) } returns true
		coEvery { timeline.reIdEntity(any(), any()) } returns emptySet()
		// 10 refers to 11, which refers to 12, which isn't on the server. 13 refers to none of them.
		for ((id, references) in mapOf(10 to setOf(11), 11 to setOf(12), 13 to emptySet())) {
			coEvery { timeline.createEntityForId(id) } returns ApiProjectEntity.TimelineEventEntity(
				id = id,
				order = 0,
				label = null,
				content = "",
				references = references,
			)
			coEvery { serverProjectApi.downloadEntity(any(), id, any(), any()) } returns
				Result.failure(EntityNotModifiedException(id))
		}
		val clientData = newIdsData(10, 11, 12, 13)
			.copy(syncedHashes = mapOf(10 to "synced-10", 11 to "synced-11", 13 to "synced-13"))

		val data = runResolution(op, clientData, serverLastId = 13)

		assertEquals(listOf(14, 15, 16, 13), data.newClientIds)
		assertEquals(mapOf(13 to "synced-13"), data.clientSyncData.syncedHashes)
	}

	@Test
	fun `A restored project keeps an entity the server deleted as a new one`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { idAllocator.findNextId() } just Runs
		coEvery { idAllocator.peekLastId() } returns 12
		stubNobodyOwns()
		coEvery { mockSynchronizers.noteSynchronizer.ownsEntity(5) } returns true
		coEvery { mockSynchronizers.noteSynchronizer.reIdEntity(5, 13) } coAnswers {
			coEvery { mockSynchronizers.noteSynchronizer.ownsEntity(5) } returns false
			emptySet()
		}
		val restored = newIdsData(12).copy(newIds = emptyList(), verifyAllEntities = true)

		val data = runResolution(op, restored, serverLastId = 12, serverDeletedIds = setOf(5, 6))

		assertEquals(listOf(13), data.newClientIds)
		coVerify(exactly = 0) { mockSynchronizers.noteSynchronizer.deleteEntityLocal(any(), any()) }
	}

	@Test
	fun `A deleted group that holds a new scene is kept as a new one`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { idAllocator.findNextId() } just Runs
		coEvery { idAllocator.peekLastId() } returns 13
		stubNobodyOwns()
		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(5) } returns true
		every { mockSynchronizers.sceneSynchronizer.groupsHolding(setOf(13), setOf(5)) } returns setOf(5)
		coEvery { mockSynchronizers.sceneSynchronizer.reIdEntity(5, 14) } coAnswers {
			coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(5) } returns false
			emptySet()
		}

		val data = runResolution(op, newIdsData(13), serverLastId = 12, serverDeletedIds = setOf(5))

		assertEquals(setOf(13, 14), data.newClientIds.toSet())
	}

	@Test
	fun `Groups the server deleted are left for finalize`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { idAllocator.findNextId() } just Runs
		coEvery { idAllocator.peekLastId() } returns 12
		stubNobodyOwns()
		listOf(5, 6).forEach { coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(it) } returns true }
		every { mockSynchronizers.sceneSynchronizer.groupsInnermostFirst(setOf(5, 6)) } returns listOf(5)
		coEvery { mockSynchronizers.sceneSynchronizer.deleteEntityLocal(any(), any()) } just Runs

		runResolution(op, newIdsData(12).copy(newIds = emptyList()), serverLastId = 12, serverDeletedIds = setOf(5, 6))

		coVerify(exactly = 1) { mockSynchronizers.sceneSynchronizer.deleteEntityLocal(6, any()) }
		coVerify(exactly = 0) { mockSynchronizers.sceneSynchronizer.deleteEntityLocal(5, any()) }
	}

	@Test
	fun `An entity whose id the journal lists as deleted is kept as a new one`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { idAllocator.findNextId() } just Runs
		coEvery { idAllocator.peekLastId() } returns 12
		stubNobodyOwns()
		coEvery { mockSynchronizers.noteSynchronizer.ownsEntity(5) } returns true
		coEvery { mockSynchronizers.noteSynchronizer.reIdEntity(any(), any()) } returns emptySet()
		val journal = newIdsData(12).copy(newIds = emptyList(), deletedIds = setOf(5))

		// Below the id, as when the server never saw it.
		val data = runResolution(op, journal, serverLastId = 4)

		assertEquals(listOf(13), data.newClientIds)
		coVerify(exactly = 1) { mockSynchronizers.noteSynchronizer.reIdEntity(5, 13) }
	}

	@Test
	fun `A group the journal lists as deleted is only kept for something that stays in it`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { idAllocator.findNextId() } just Runs
		coEvery { idAllocator.peekLastId() } returns 12
		stubNobodyOwns()
		every { mockSynchronizers.sceneSynchronizer.groupsInnermostFirst(setOf(5)) } returns listOf(5)
		val journal = newIdsData(12).copy(newIds = emptyList(), deletedIds = setOf(5))

		val data = runResolution(op, journal, serverLastId = 12, serverDeletedIds = setOf(5, 6))

		assertEquals(emptyList(), data.newClientIds)
		// Neither the group itself nor 6, which this sync deletes, counts as staying.
		verify { mockSynchronizers.sceneSynchronizer.groupsHolding(setOf(1, 2, 3, 4, 7, 10), setOf(5)) }
	}

	@Test
	fun `The hash kept with a deletion survives its id's reuse`() = runTest {
		val journal = mockk<SyncJournal>(relaxed = true)
		val op = createOperation(getProjectDef(PROJECT_2_NAME)) { journal }
		coEvery { idAllocator.findNextId() } just Runs
		coEvery { idAllocator.peekLastId() } returns 12
		stubNobodyOwns()
		coEvery { mockSynchronizers.noteSynchronizer.ownsEntity(5) } returns true
		coEvery { mockSynchronizers.noteSynchronizer.reIdEntity(5, 13) } returns emptySet()
		val syncData = newIdsData(12)
			.copy(newIds = emptyList(), deletedIds = setOf(5), syncedHashes = mapOf(5 to "deleted-hash"))

		val data = runResolution(op, syncData, serverLastId = 12)

		assertEquals(mapOf(5 to "deleted-hash"), data.clientSyncData.syncedHashes)
		coVerify(exactly = 0) { journal.forgetSyncedHashes(match { 5 in it }) }
	}

	@Test
	fun `What is inside a group is marked for upload before the group moves`() = runTest {
		val journal = mockk<SyncJournal>(relaxed = true)
		val op = createOperation(getProjectDef(PROJECT_2_NAME)) { journal }
		coEvery { idAllocator.findNextId() } just Runs
		coEvery { idAllocator.peekLastId() } returns 12
		stubNobodyOwns()
		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(12) } returns true
		every { mockSynchronizers.sceneSynchronizer.idsHoldingIdOf(12) } returns setOf(3)
		coEvery { mockSynchronizers.sceneSynchronizer.reIdEntity(12, 13) } returns setOf(3)

		runResolution(op, newIdsData(12), serverLastId = 12)

		coVerifyOrder {
			journal.markEntityAsDirty(3)
			mockSynchronizers.sceneSynchronizer.reIdEntity(12, 13)
		}
	}

	private fun newIdsData(vararg ids: Int) = ProjectSynchronizationData(
		lastId = ids.max(),
		newIds = ids.toList(),
		lastSync = Instant.fromEpochSeconds(123456),
		dirty = emptyList(),
		deletedIds = emptySet(),
	)

	@Test
	fun `Entities a re-ID rewrote become dirty with their synced baseline and are recorded`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { idAllocator.findNextId() } just Runs
		coEvery { idAllocator.peekLastId() } returns 12

		stubNobodyOwns()
		coEvery { mockSynchronizers.encyclopediaSynchronizer.ownsEntity(11) } returns true
		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(12) } returns true
		// Re-IDing entry 11 rewrites scene 5 (synced) and scene 12 (new, re-IDed after it).
		coEvery { mockSynchronizers.encyclopediaSynchronizer.reIdEntity(11, 13) } returns setOf(5, 12)
		coEvery { mockSynchronizers.sceneSynchronizer.reIdEntity(12, 14) } returns emptySet()

		val clientData = ProjectSynchronizationData(
			lastId = 12,
			newIds = listOf(11, 12),
			lastSync = Instant.fromEpochSeconds(123456),
			dirty = listOf(EntityOriginalState(3, "synced-3")),
			deletedIds = emptySet(),
			syncedHashes = mapOf(3 to "synced-3", 5 to "synced-5"),
		)

		val data = runResolution(op, clientData, serverLastId = 12)

		assertEquals(listOf(13, 14), data.newClientIds)
		// Scene 12 was itself re-IDed later in the loop, so it is recorded under its final id.
		assertEquals(setOf(5, 14), data.collatedIds.rewrittenIds)
		assertEquals(
			listOf(
				EntityOriginalState(3, "synced-3"),
				EntityOriginalState(5, "synced-5"),
				EntityOriginalState(14, null),
			),
			data.clientSyncData.dirty,
		)
	}

	@Test
	fun `A rewritten entity that is already dirty keeps its one dirty record`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { idAllocator.findNextId() } just Runs
		coEvery { idAllocator.peekLastId() } returns 11

		stubNobodyOwns()
		coEvery { mockSynchronizers.encyclopediaSynchronizer.ownsEntity(11) } returns true
		coEvery { mockSynchronizers.encyclopediaSynchronizer.reIdEntity(11, 12) } returns setOf(5)

		val clientData = ProjectSynchronizationData(
			lastId = 11,
			newIds = listOf(11),
			lastSync = Instant.fromEpochSeconds(123456),
			dirty = listOf(EntityOriginalState(5, "older-baseline")),
			deletedIds = emptySet(),
			syncedHashes = mapOf(5 to "synced-5"),
		)

		val data = runResolution(op, clientData, serverLastId = 11)

		assertEquals(setOf(5), data.collatedIds.rewrittenIds)
		assertEquals(listOf(EntityOriginalState(5, "older-baseline")), data.clientSyncData.dirty)
	}

	@Test
	fun `A re-IDed dirty entity is dirty under its new id in the collated list`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { idAllocator.peekLastId() } returns 12
		stubNobodyOwns()
		coEvery { mockSynchronizers.noteSynchronizer.ownsEntity(12) } returns true
		coEvery { mockSynchronizers.noteSynchronizer.reIdEntity(12, 13) } returns emptySet()
		val dirty = listOf(EntityOriginalState(3, "synced-3"), EntityOriginalState(12, null))
		val clientData = newIdsData(12).copy(dirty = dirty)

		val data = runResolution(op, clientData, serverLastId = 12, collatedDirty = dirty)

		assertEquals(
			listOf(EntityOriginalState(3, "synced-3"), EntityOriginalState(13, null)),
			data.collatedIds.dirtyEntities,
		)
	}

	@Test
	fun `Entities a re-ID rewrote are dirty in the collated list`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { idAllocator.peekLastId() } returns 11
		stubNobodyOwns()
		coEvery { mockSynchronizers.encyclopediaSynchronizer.ownsEntity(11) } returns true
		coEvery { mockSynchronizers.encyclopediaSynchronizer.reIdEntity(11, 12) } returns setOf(5)
		val clientData = newIdsData(11).copy(syncedHashes = mapOf(5 to "synced-5"))

		val data = runResolution(op, clientData, serverLastId = 11)

		assertEquals(listOf(EntityOriginalState(5, "synced-5")), data.collatedIds.dirtyEntities)
	}

	@Test
	fun `A re-ID cancelled partway is recorded before the entity moves and finished after`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val ffs = FakeFileSystem()
		ffs.createDirectories(projectDef.path.toOkioPath())
		val journalFile = SyncJournalDatasource(projectDef, ffs, createJsonSerializer())
		val op = createOperation(projectDef) {
			SyncJournal(projectDef, mockk { every { isServerSynchronized() } returns true }, mockk(), journalFile)
		}
		coEvery { idAllocator.peekLastId() } returns 11
		stubNobodyOwns()
		coEvery { mockSynchronizers.encyclopediaSynchronizer.ownsEntity(11) } returns true
		val moving = CompletableDeferred<Unit>()
		val finishMove = CompletableDeferred<Unit>()
		coEvery { mockSynchronizers.encyclopediaSynchronizer.reIdEntity(11, 12) } coAnswers {
			moving.complete(Unit)
			finishMove.await()
			setOf(5)
		}
		val clientData = ProjectSynchronizationData(
			lastId = 11,
			newIds = listOf(11),
			lastSync = Instant.fromEpochSeconds(123456),
			dirty = listOf(EntityOriginalState(11, null)),
			deletedIds = emptySet(),
			syncedHashes = mapOf(5 to "synced-5"),
		)
		journalFile.saveSyncData(clientData)

		val sync = launch { runResolution(op, clientData, serverLastId = 11) }
		moving.await()
		val newIdsDuringMove = journalFile.loadSyncDataOrNull()?.newIds
		sync.cancel()
		finishMove.complete(Unit)
		sync.join()

		// Checked only now: a failure while the uncancellable move waits would hang the test.
		assertEquals(listOf(11, 12), newIdsDuringMove)
		val journal = journalFile.loadSyncDataOrNull()
		assertEquals(listOf(12), journal?.newIds)
		assertEquals(
			setOf(EntityOriginalState(12, null), EntityOriginalState(5, "synced-5")),
			journal?.dirty?.toSet(),
		)
	}

	@Test
	fun `Cancelling stops before the next re-ID and reports the ones already made`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		val told = mutableListOf<EntityIdChange>()
		loadKoinModules(module { single<EntityIdChangeListener> { EntityIdChangeListener { _, changes -> told += changes } } })
		coEvery { idAllocator.peekLastId() } returns 12
		stubNobodyOwns()
		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(or(11, 12)) } returns true
		lateinit var sync: Job
		coEvery { mockSynchronizers.sceneSynchronizer.reIdEntity(any(), any()) } coAnswers {
			sync.cancel()
			emptySet()
		}
		val clientData = ProjectSynchronizationData(
			lastId = 12,
			newIds = listOf(11, 12),
			lastSync = Instant.fromEpochSeconds(123456),
			dirty = emptyList(),
			deletedIds = emptySet(),
		)

		sync = launch { runResolution(op, clientData, serverLastId = 12) }
		sync.join()

		coVerify(exactly = 0) { mockSynchronizers.sceneSynchronizer.reIdEntity(12, any()) }
		assertEquals(listOf(EntityIdChange(EntityType.Scene, 11, 13)), told)
	}

	@Test
	fun `A new ID already recorded with no entity is used only once`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { idAllocator.peekLastId() } returns 11
		stubNobodyOwns()
		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(11) } returns true
		coEvery { mockSynchronizers.sceneSynchronizer.reIdEntity(11, 12) } returns emptySet()
		val clientData = ProjectSynchronizationData(
			lastId = 11,
			newIds = listOf(11, 12),
			lastSync = Instant.fromEpochSeconds(123456),
			dirty = emptyList(),
			deletedIds = emptySet(),
		)

		val data = runResolution(op, clientData, serverLastId = 11)

		assertEquals(listOf(12), data.newClientIds)
	}

	@Test
	fun `No re-ID means nothing is recorded as rewritten`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))
		coEvery { idAllocator.findNextId() } just Runs
		coEvery { idAllocator.peekLastId() } returns 11

		val clientData = ProjectSynchronizationData(
			lastId = 11,
			newIds = listOf(11),
			lastSync = Instant.fromEpochSeconds(123456),
			dirty = emptyList(),
			deletedIds = emptySet(),
		)

		val data = runResolution(op, clientData, serverLastId = 10)

		assertTrue(data.collatedIds.rewrittenIds.isEmpty())
	}
}
