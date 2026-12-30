package synchronizer.operations

import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.LoadEntityResponse
import com.darkrockstudios.apps.hammer.base.http.createJsonSerializer
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.id.datasources.*
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.*
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.EntityDeleteOperation
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.common.server.EntityNotFoundException
import com.darkrockstudios.apps.hammer.common.server.EntityNotModifiedException
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import getProjectDef
import io.mockk.*
import io.mockk.impl.annotations.MockK
import kotlinx.coroutines.test.runTest
import okio.IOException
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import synchronizer.MockSynchronizers
import utils.BaseTest
import utils.TestStrRes
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

class EntityDeleteOperationTest : BaseTest() {

	private lateinit var mockSynchronizers: MockSynchronizers

	@MockK(relaxed = true)
	private lateinit var serverProjectApi: ServerProjectApi

	private lateinit var strRes: TestStrRes

	@BeforeEach
	override fun setup() {
		super.setup()
		MockKAnnotations.init(this)

		strRes = TestStrRes()
		mockSynchronizers = MockSynchronizers(false)
	}

	private fun createOperation(
		projectDef: ProjectDef,
		syncJournal: SyncJournal = mockk(relaxed = true),
	): EntityDeleteOperation {
		return EntityDeleteOperation(
			projectDef = projectDef,
			serverProjectApi = serverProjectApi,
			strRes = strRes,
			syncJournal = syncJournal,
		)
	}

	/** A journal on disk holding [data], as a deletion of new entity 12 after a failed sync uploaded it leaves it. */
	private fun createJournal(projectDef: ProjectDef, data: ProjectSynchronizationData): SyncJournalDatasource {
		setupKoin(module {
			scope<ProjectDefScope> {
				// A real SyncJournal looks these up when it is created.
				scoped<SceneIdDatasource> { mockk() }
				scoped<NotesIdDatasource> { mockk() }
				scoped<EncyclopediaIdDatasource> { mockk() }
				scoped<TimeLineEventIdDatasource> { mockk() }
				scoped<SceneDraftIdDatasource> { mockk() }
				scoped<ImageIdDatasource> { mockk() }
			}
		})
		val ffs = FakeFileSystem()
		ffs.createDirectories(projectDef.path.toOkioPath())
		return SyncJournalDatasource(projectDef, ffs, createJsonSerializer()).also { it.saveSyncData(data) }
	}

	private val uploadedThenDeleted = ProjectSynchronizationData(
		lastId = 11,
		newIds = emptyList(),
		lastSync = Instant.fromEpochSeconds(123456),
		dirty = emptyList(),
		deletedIds = setOf(12),
		syncedHashes = mapOf(3 to "synced-3", 12 to "uploaded-12"),
	)

	private suspend fun deleteUploadedThenDeleted(projectDef: ProjectDef, journalFile: SyncJournalDatasource): EntityDeleteOperationState {
		val journal = SyncJournal(projectDef, mockk { every { hasServer } returns true }, mockk(), journalFile)
		val result = createOperation(projectDef, journal).execute(
			state = IdConflictResolutionState(
				onlyNew = false,
				clientSyncData = uploadedThenDeleted,
				entityState = entityState,
				serverSyncData = beganResponse.copy(lastId = 12, idSequence = listOf(3, 12), deletedIds = emptySet()),
				collatedIds = CollateIdsState.CollatedIds(
					combinedDeletions = setOf(12),
					serverDeletedIds = emptySet(),
					newlyDeletedIds = setOf(12),
					dirtyEntities = mutableListOf(),
				),
				maxId = 12,
				newClientIds = emptyList(),
			),
			onProgress = { _, _ -> },
			onLog = {},
			onConflict = mockk(relaxed = true),
			onComplete = {},
		)
		assertTrue(isSuccess(result))
		return assertIs<EntityDeleteOperationState>(result.data)
	}

	@Test
	fun `An uploaded new entity deleted since is deleted when the server still holds this device's copy`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val journalFile = createJournal(projectDef, uploadedThenDeleted)
		coEvery { serverProjectApi.downloadEntity(any(), 12, "uploaded-12", any(), any()) } returns
			Result.failure(EntityNotModifiedException(12))

		val data = deleteUploadedThenDeleted(projectDef, journalFile)

		coVerify(exactly = 1) { serverProjectApi.deleteId(any(), 12, any()) }
		assertEquals(setOf(12), data.collatedIds.combinedDeletions)
		assertEquals(uploadedThenDeleted, journalFile.loadSyncDataOrNull())
	}

	@Test
	fun `An uploaded new entity deleted since that the server no longer holds needs no delete`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val journalFile = createJournal(projectDef, uploadedThenDeleted)
		coEvery { serverProjectApi.downloadEntity(any(), 12, "uploaded-12", any(), any()) } returns
			Result.failure(EntityNotFoundException(12))

		val data = deleteUploadedThenDeleted(projectDef, journalFile)

		coVerify(exactly = 0) { serverProjectApi.deleteId(any(), any(), any()) }
		assertEquals(setOf(12), data.collatedIds.combinedDeletions)
		assertEquals(uploadedThenDeleted, journalFile.loadSyncDataOrNull())
	}

	@Test
	fun `An uploaded new entity deleted since keeps another device's entity that replaced it`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val journalFile = createJournal(projectDef, uploadedThenDeleted)
		val theirs = ApiProjectEntity.NoteEntity(id = 12, content = "Theirs", created = Instant.fromEpochSeconds(0))
		coEvery { serverProjectApi.downloadEntity(any(), 12, "uploaded-12", any(), any()) } returns
			Result.success(LoadEntityResponse(theirs))

		val data = deleteUploadedThenDeleted(projectDef, journalFile)

		coVerify(exactly = 0) { serverProjectApi.deleteId(any(), any(), any()) }
		assertEquals(emptySet(), data.collatedIds.combinedDeletions)
		assertEquals(emptySet(), data.collatedIds.newlyDeletedIds)
		assertEquals(
			uploadedThenDeleted.copy(deletedIds = emptySet(), syncedHashes = mapOf(3 to "synced-3")),
			journalFile.loadSyncDataOrNull(),
		)
	}

	@Test
	fun `An uploaded new entity deleted since stops the sync when the server can't be asked about it`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val journalFile = createJournal(projectDef, uploadedThenDeleted)
		coEvery { serverProjectApi.downloadEntity(any(), 12, "uploaded-12", any(), any()) } returns
			Result.failure(IOException("offline"))

		assertFailsWith<IOException> { deleteUploadedThenDeleted(projectDef, journalFile) }

		coVerify(exactly = 0) { serverProjectApi.deleteId(any(), any(), any()) }
		assertEquals(uploadedThenDeleted, journalFile.loadSyncDataOrNull())
	}

	@Test
	fun `Golden Path`() = runTest {
		val op = createOperation(getProjectDef(PROJECT_2_NAME))

		coEvery { mockSynchronizers.sceneSynchronizer.ownsEntity(11) } returns true
		coEvery { mockSynchronizers.sceneSynchronizer.deleteEntityLocal(any(), any()) } just Runs
		coEvery { mockSynchronizers.sceneSynchronizer.reIdEntity(any(), any()) } returns emptySet()

		val onProgress = mockk<suspend (Float, SyncLogMessage?) -> Unit>(relaxed = true)
		val onLog = mockk<OnSyncLog>(relaxed = true)
		val onConflict = mockk<EntityConflictHandler<ApiProjectEntity>>(relaxed = true)
		val onComplete = mockk<suspend (Boolean) -> Unit>(relaxed = true)

		val initialState = IdConflictResolutionState(
			onlyNew = false,
			clientSyncData = projectData,
			entityState = entityState,
			serverSyncData = beganResponse,
			collatedIds = collatedIds,
			maxId = 12,
			newClientIds = listOf(12),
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
		assertIs<EntityDeleteOperationState>(data)

		// Only the dirty entry for the deleted id 9 is dropped; 1, 3, 11 survive untouched.
		assertEquals(produceEntityStateList(1, 3, 11), data.collatedIds.dirtyEntities)
		// Only the newly-deleted id goes to the server; server-known deletions (7) and
		// previously-synced deletions (8) must not be re-deleted.
		coVerify(exactly = 1) { serverProjectApi.deleteId(any(), any(), any()) }
		coVerify { serverProjectApi.deleteId(projId, 9, any()) }
	}
}