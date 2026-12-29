package synchronizer

import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.EntityType
import com.darkrockstudios.apps.hammer.base.http.createJsonSerializer
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.id.datasources.*
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.*
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import getProjectDef
import io.mockk.*
import kotlinx.coroutines.test.runTest
import okio.IOException
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import utils.BaseTest
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant

class EntityReIdServiceTest : BaseTest() {

	private val projectDef = getProjectDef(PROJECT_2_NAME)
	private val told = mutableListOf<EntityIdChange>()
	private val pending = PendingReId(EntityType.EncyclopediaEntry, oldId = 11, newId = 12)
	private lateinit var mocks: MockSynchronizers
	private lateinit var journal: SyncJournal
	private lateinit var service: EntityReIdService

	@BeforeEach
	override fun setup() {
		super.setup()
		mocks = MockSynchronizers(false)
		mocks.synchronizers.forEach {
			coEvery { it.ownsEntity(any()) } returns false
			coEvery { it.reloadFromDisk() } just Runs
		}
		val ids = mockk<NotesIdDatasource> { every { findIds(any()) } returns setOf(5, 6, 7) }
		setupKoin(module {
			single<EntityIdChangeListener> { EntityIdChangeListener { _, changes -> told += changes } }
			scope<ProjectDefScope> {
				scoped<ProjectDef> { projectDef }
				addSynchronizers(mocks)
				scoped<SceneIdDatasource> { mockk { every { findIds(any()) } returns emptySet() } }
				scoped<NotesIdDatasource> { ids }
				scoped<EncyclopediaIdDatasource> { mockk { every { findIds(any()) } returns emptySet() } }
				scoped<TimeLineEventIdDatasource> { mockk { every { findIds(any()) } returns emptySet() } }
				scoped<SceneDraftIdDatasource> { mockk { every { findIds(any()) } returns emptySet() } }
				scoped<ImageIdDatasource> { mockk { every { findIds(any()) } returns emptySet() } }
			}
		})
		val ffs = FakeFileSystem()
		ffs.createDirectories(projectDef.path.toOkioPath())
		journal = SyncJournal(
			projectDef,
			mockk { every { isServerSynchronized() } returns true },
			mockk(),
			SyncJournalDatasource(projectDef, ffs, createJsonSerializer()),
		)
		service = EntityReIdService(projectDef, EntitySynchronizers(projectDef), journal, mockk(relaxed = true))
	}

	private fun journalOf(pendingReId: PendingReId?) = journal.saveSyncData(
		ProjectSynchronizationData(
			lastId = 11,
			newIds = listOfNotNull(11, pendingReId?.newId),
			lastSync = Instant.DISTANT_PAST,
			dirty = emptyList(),
			deletedIds = emptySet(),
			pendingReIds = listOfNotNull(pendingReId),
		)
	)

	private suspend fun dirtyIds() = journal.loadSyncData().dirty.map { it.id }.toSet()

	private fun stubNote(id: Int, content: String) {
		coEvery { mocks.noteSynchronizer.ownsEntity(id) } returns true
		coEvery { mocks.noteSynchronizer.createEntityForId(id) } returns
			ApiProjectEntity.NoteEntity(id = id, content = content, created = Instant.DISTANT_PAST)
	}

	@Test
	fun `a re-ID is journaled before anything moves, until it is done`() = runTest {
		journalOf(null)
		coEvery { mocks.encyclopediaSynchronizer.ownsEntity(11) } returns true
		var whileMoving = emptyList<PendingReId>()
		coEvery { mocks.encyclopediaSynchronizer.reIdEntity(11, 12) } coAnswers {
			whileMoving = journal.pendingReIds()
			setOf(5)
		}

		service.reId(11, 12)

		assertEquals(listOf(pending), whileMoving)
		assertEquals(emptyList(), journal.pendingReIds())
		assertEquals(listOf(12), journal.loadSyncData().newIds)
	}

	@Test
	fun `a re-ID that fails stays journaled`() = runTest {
		journalOf(null)
		coEvery { mocks.encyclopediaSynchronizer.ownsEntity(11) } returns true
		coEvery { mocks.encyclopediaSynchronizer.reIdEntity(11, 12) } throws IOException("stopped")

		assertFailsWith<IOException> { service.reId(11, 12) }

		assertEquals(listOf(pending), journal.pendingReIds())
	}

	@Test
	fun `an entity still at its old id is moved`() = runTest {
		journalOf(pending)
		coEvery { mocks.encyclopediaSynchronizer.ownsEntity(11) } returns true
		coEvery { mocks.encyclopediaSynchronizer.reIdEntity(11, 12) } returns setOf(5)

		service.finishPending()

		assertEquals(emptyList(), journal.pendingReIds())
		assertEquals(listOf(12), journal.loadSyncData().newIds)
		assertEquals(setOf(5), dirtyIds())
		assertEquals(listOf(EntityIdChange(EntityType.EncyclopediaEntry, 11, 12, setOf(5))), told)
	}

	@Test
	fun `what refers to an entity that had moved is marked, whenever it was rewritten`() = runTest {
		journalOf(pending)
		coEvery { mocks.encyclopediaSynchronizer.ownsEntity(12) } returns true
		coEvery { mocks.encyclopediaSynchronizer.finishReId(11, 12) } returns setOf(5)
		stubNote(5, "nothing")
		stubNote(6, "![a](hammer://image/12)")
		coEvery { mocks.noteSynchronizer.ownsEntity(7) } returns true
		coEvery { mocks.noteSynchronizer.createEntityForId(7) } throws IOException("unreadable")

		service.finishPending()

		assertEquals(setOf(5, 6), dirtyIds())
		coVerify(exactly = 0) { mocks.encyclopediaSynchronizer.reIdEntity(any(), any()) }
	}

	@Test
	fun `an entity edited since it moved is marked once`() = runTest {
		journalOf(pending)
		coEvery { mocks.encyclopediaSynchronizer.ownsEntity(12) } returns true
		coEvery { mocks.encyclopediaSynchronizer.finishReId(11, 12) } returns emptySet()
		journal.markEntityAsDirty(11)
		journal.markEntityAsDirty(12)

		service.finishPending()

		assertEquals(listOf(12), journal.loadSyncData().dirty.map { it.id })
	}

	@Test
	fun `only the files of an entity that had moved are finished while files share an id`() = runTest {
		journalOf(pending)
		coEvery { mocks.encyclopediaSynchronizer.ownsEntity(12) } returns true
		coEvery { mocks.encyclopediaSynchronizer.finishMovingFiles(11, 12) } just Runs

		service.finishPendingOnOpen(filesShareIds = true)

		coVerify { mocks.encyclopediaSynchronizer.finishMovingFiles(11, 12) }
		coVerify(exactly = 0) { mocks.encyclopediaSynchronizer.finishReId(any(), any()) }
		assertEquals(listOf(pending), journal.pendingReIds())
	}

	@Test
	fun `every pending re-ID is finished, except one that fails`() = runTest {
		val other = PendingReId(EntityType.Note, oldId = 8, newId = 13)
		journalOf(pending)
		journal.beginReId(other)
		coEvery { mocks.encyclopediaSynchronizer.ownsEntity(11) } returns true
		coEvery { mocks.encyclopediaSynchronizer.reIdEntity(11, 12) } returns emptySet()
		coEvery { mocks.noteSynchronizer.ownsEntity(8) } returns true
		coEvery { mocks.noteSynchronizer.reIdEntity(8, 13) } throws IOException("stopped") andThen emptySet()

		assertFailsWith<IOException> { service.finishPending() }
		assertEquals(listOf(other), journal.pendingReIds())

		service.finishPending()
		assertEquals(emptyList(), journal.pendingReIds())
	}

	@Test
	fun `an entity deleted since is forgotten`() = runTest {
		journalOf(pending)

		service.finishPending()

		assertEquals(emptyList(), journal.pendingReIds())
		assertEquals(emptyList(), told)
	}

	@Test
	fun `an entity is left where it is when something else took the new id`() = runTest {
		journalOf(pending)
		coEvery { mocks.encyclopediaSynchronizer.ownsEntity(11) } returns true
		coEvery { mocks.noteSynchronizer.ownsEntity(12) } returns true

		service.finishPending()

		assertEquals(emptyList(), journal.pendingReIds())
		assertEquals(listOf(11, 12), journal.loadSyncData().newIds)
		coVerify(exactly = 0) { mocks.encyclopediaSynchronizer.reIdEntity(any(), any()) }
	}

	@Test
	fun `a project still opens when finishing fails, and the next sync tries again`() = runTest {
		journalOf(pending)
		coEvery { mocks.encyclopediaSynchronizer.ownsEntity(11) } returns true
		coEvery { mocks.encyclopediaSynchronizer.reIdEntity(11, 12) } throws IOException("stopped")

		service.finishPendingOnOpen(filesShareIds = false)

		assertEquals(listOf(pending), journal.pendingReIds())
	}
}
