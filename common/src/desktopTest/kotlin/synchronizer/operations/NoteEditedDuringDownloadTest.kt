package synchronizer.operations

import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ClientEntityState
import com.darkrockstudios.apps.hammer.base.http.LoadEntityResponse
import com.darkrockstudios.apps.hammer.base.http.ProjectSynchronizationBegan
import com.darkrockstudios.apps.hammer.base.http.SaveEntityResponse
import com.darkrockstudios.apps.hammer.base.http.createJsonSerializer
import com.darkrockstudios.apps.hammer.base.http.readToml
import com.darkrockstudios.apps.hammer.base.props.PropertyBag
import com.darkrockstudios.apps.hammer.base.props.PropertyEntry
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.id.datasources.*
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesDatasource
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContainer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.*
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.EntityTransferOperation
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers.ClientNoteSynchronizer
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import createProject
import getProjectDef
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.koin.core.component.get
import org.koin.dsl.module
import synchronizer.MockSynchronizers
import synchronizer.addSynchronizers
import utils.BaseTest
import utils.TestStrRes
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

/** The note and the journal are the real ones, so what each leaves on disk can be checked. */
class NoteEditedDuringDownloadTest : BaseTest() {

	private val projectDef = getProjectDef(PROJECT_2_NAME)
	private val noteId = 12

	@ParameterizedTest
	@ValueSource(booleans = [true, false])
	fun `text saved just before a downloaded bag is stored survives with its mark`(uploadAccepted: Boolean) = runTest {
		val ffs = FakeFileSystem()
		val toml = createTomlSerializer()
		createProject(ffs, PROJECT_2_NAME)
		val journalFile = SyncJournalDatasource(projectDef, ffs, createJsonSerializer())
		val api = mockk<ServerProjectApi>()
		val mocks = MockSynchronizers(true)
		setupKoin(module {
			scope<ProjectDefScope> {
				scoped<ProjectDef> { projectDef }
				scoped<SceneIdDatasource> { mockk { every { findIds(any()) } returns emptySet() } }
				scoped<NotesIdDatasource> { mockk { every { findIds(any()) } returns setOf(noteId) } }
				scoped<EncyclopediaIdDatasource> { mockk { every { findIds(any()) } returns emptySet() } }
				scoped<TimeLineEventIdDatasource> { mockk { every { findIds(any()) } returns emptySet() } }
				scoped<SceneDraftIdDatasource> { mockk { every { findIds(any()) } returns emptySet() } }
				scoped<ImageIdDatasource> { mockk { every { findIds(any()) } returns emptySet() } }
				scoped { SyncJournal(projectDef, mockk { every { hasServer } returns true }, mockk(), journalFile) }
				scoped { NotesDatasource(projectDef, ffs, toml) }
				scoped { NotesRepository(projectDef, mockk(), get(), get()) }
				addSynchronizers(mocks)
			}
		})
		val real = ClientNoteSynchronizer(projectDef, api, TestStrRes())
		val synchronizer = spyk(real)
		mocks.noteSynchronizer = synchronizer
		val projectScope = ProjectDefScope(projectDef)
		val journal: SyncJournal = projectScope.get()
		val notes: NotesRepository = projectScope.get()
		advanceUntilIdle()

		val before = notes.findNoteForId(noteId)!!
		val serverBag: PropertyBag = mapOf("board" to mapOf("color" to PropertyEntry("red", at = 1)))
		val serverNote = ApiProjectEntity.NoteEntity(
			id = noteId,
			content = before.content,
			created = before.created,
			tags = before.tags,
			props = serverBag,
		)
		val syncData = ProjectSynchronizationData(
			lastId = noteId,
			newIds = emptyList(),
			lastSync = Instant.fromEpochSeconds(1),
			dirty = emptyList(),
			deletedIds = emptySet(),
			syncedHashes = mapOf(noteId to serverNote.hash()),
		)
		journalFile.saveSyncData(syncData)

		val saveText = suspend { notes.updateNote(before.copy(content = "Edited")) }
		coEvery { synchronizer.storeEntity(any(), any(), any()) } coAnswers {
			saveText()
			real.storeEntity(firstArg(), secondArg(), thirdArg())
		}
		coEvery { synchronizer.mergeUnhashed(any()) } coAnswers {
			saveText()
			real.mergeUnhashed(firstArg())
		}
		coEvery { api.downloadEntity(any(), noteId, any(), any(), any()) } returns Result.success(LoadEntityResponse(serverNote))
		coEvery { api.uploadEntity(any(), any(), any(), any(), any()) } returns
			if (uploadAccepted) Result.success(SaveEntityResponse(true)) else Result.failure(IllegalStateException("offline"))

		val result = EntityTransferOperation(
			projectDef, TestStrRes(), EntitySynchronizers(projectDef), api, journal, mockk(relaxed = true),
		).execute(transferState(syncData), { _, _ -> }, {}, {}, {})

		assertTrue(isSuccess(result))
		assertTrue(assertIs<EntityTransferState>(result.data).allSuccess)
		val stored = ffs.readToml<NoteContainer>(projectScope.get<NotesDatasource>().getNotePath(noteId).toOkioPath(), toml).note
		assertEquals(before.copy(content = "Edited", props = serverBag), stored)
		assertEquals(stored, notes.findNoteForId(noteId))
		assertTrue(journal.isEntityDirty(noteId))
		// The baseline is what the server holds, so finalize drops the mark only once the edit was uploaded.
		val uploaded = serverNote.copy(content = "Edited")
		coVerify(exactly = 1) { api.uploadEntity(any(), uploaded, serverNote.hash(), any(), any()) }
		assertEquals(
			if (uploadAccepted) uploaded.hash() else serverNote.hash(),
			journal.loadSyncData().syncedHashes[noteId],
		)
	}

	private fun transferState(syncData: ProjectSynchronizationData) = EntityDeleteOperationState(
		onlyNew = false,
		clientSyncData = syncData,
		entityState = ClientEntityState(emptySet()),
		serverSyncData = ProjectSynchronizationBegan(
			syncId = "sync-id",
			lastSync = Instant.fromEpochSeconds(1),
			lastId = noteId,
			idSequence = listOf(noteId),
			deletedIds = emptySet(),
		),
		collatedIds = CollateIdsState.CollatedIds(
			combinedDeletions = emptySet(),
			serverDeletedIds = emptySet(),
			newlyDeletedIds = emptySet(),
			dirtyEntities = mutableListOf(),
		),
		maxId = noteId,
		newClientIds = emptyList(),
	)
}
