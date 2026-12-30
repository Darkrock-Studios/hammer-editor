package synchronizer

import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.EntityType
import com.darkrockstudios.apps.hammer.base.http.synchronizer.PropertyBagHasher
import com.darkrockstudios.apps.hammer.base.props.PropertyBag
import com.darkrockstudios.apps.hammer.base.props.PropertyEntry
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContainer
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContent
import com.darkrockstudios.apps.hammer.common.data.projectbackup.RestoredBoards
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogLevel
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogMessage
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers.ClientNoteSynchronizer
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import com.darkrockstudios.apps.hammer.common.util.StrRes
import io.mockk.MockKAnnotations
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import testProjectId
import utils.BaseTest
import utils.TestStrRes
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class ClientNoteSynchronizerTest : BaseTest() {

	private val projectDef = ProjectDef(id = testProjectId("Test"), name = "Test", path = HPath("/projects/Test", "Test", false))
	private val strRes: StrRes = TestStrRes()

	@MockK
	private lateinit var serverProjectApi: ServerProjectApi

	@MockK(relaxed = true)
	private lateinit var notesRepository: NotesRepository

	@MockK(relaxed = true)
	private lateinit var syncJournal: SyncJournal

	private val bag: PropertyBag = mapOf("board" to mapOf("color" to PropertyEntry("teal", at = 1)))

	private fun noteContainer(
		id: Int,
		content: String = "body",
		tags: Set<String> = setOf("a"),
		props: PropertyBag = emptyMap(),
	) = NoteContainer(
		NoteContent(id = id, created = Instant.fromEpochSeconds(100), content = content, tags = tags, props = props)
	)

	private fun repositoryHolds(vararg notes: NoteContainer) {
		every { notesRepository.getNotes() } returns notes.toList()
		notes.forEach { container ->
			every { notesRepository.findNoteForId(container.note.id) } returns container.note
			coEvery { notesRepository.getNoteById(container.note.id) } returns container
		}
	}

	@BeforeEach
	override fun setup() {
		super.setup()
		MockKAnnotations.init(this)
		coEvery { syncJournal.restoredBoards() } returns null

		setupKoin(module {
			scope<ProjectDefScope> {
				scoped<ProjectDef> { projectDef }
				scoped { notesRepository }
				scoped { syncJournal }
			}
		})
	}

	private fun newSynchronizer() = ClientNoteSynchronizer(
		projectDef = projectDef,
		serverProjectApi = serverProjectApi,
		strRes = strRes,
	)

	@Test
	fun `getEntityType is Note`() {
		assertEquals(EntityType.Note, newSynchronizer().getEntityType())
	}

	@Test
	fun `ownsEntity reflects whether the note exists`() = runTest {
		every { notesRepository.notesListFlow } returns MutableStateFlow(listOf(noteContainer(5)))
		val sync = newSynchronizer()
		assertTrue(sync.ownsEntity(5))
		assertFalse(sync.ownsEntity(99))
	}

	@Test
	fun `createEntityForId maps the note fields`() = runTest {
		coEvery { notesRepository.getNoteById(5) } returns noteContainer(5, content = "hello", tags = setOf("x"))

		val entity = newSynchronizer().createEntityForId(5)

		assertEquals(5, entity.id)
		assertEquals("hello", entity.content)
		assertEquals(setOf("x"), entity.tags)
		assertEquals(Instant.fromEpochSeconds(100), entity.created)
	}

	@Test
	fun `createEntityForId throws when the note is missing`() = runTest {
		coEvery { notesRepository.getNoteById(99) } returns null
		assertFailsWith<IllegalStateException> { newSynchronizer().createEntityForId(99) }
	}

	@Test
	fun `storeEntity writes the server note without marking it for sync`() = runTest {
		val serverEntity = ApiProjectEntity.NoteEntity(
			id = 5,
			content = "server body",
			created = Instant.fromEpochSeconds(200),
			tags = setOf("srv"),
		)

		val result = newSynchronizer().storeEntity(serverEntity, "sync-1", {})

		assertTrue(result)
		coVerify {
			notesRepository.storeSynced(
				NoteContent(
					id = 5,
					created = Instant.fromEpochSeconds(200),
					content = "server body",
					tags = setOf("srv")
				),
				incoming = null,
			)
		}
		coVerify(exactly = 0) { notesRepository.updateNote(any(), any()) }
	}

	@Test
	fun `storeEntity merges the server's bag`() = runTest {
		val serverEntity = ApiProjectEntity.NoteEntity(
			id = 5,
			content = "server body",
			created = Instant.fromEpochSeconds(200),
			props = bag,
		)

		assertTrue(newSynchronizer().storeEntity(serverEntity, "sync-1", {}))

		coVerify(exactly = 1) { notesRepository.storeSynced(match { it.id == 5 }, incoming = bag) }
	}

	@Test
	fun `mergeBag merges the server's bag and never stores the note`() = runTest {
		val created = Instant.fromEpochSeconds(200)
		val serverEntity = ApiProjectEntity.NoteEntity(id = 5, content = "server body", created = created, props = bag)

		newSynchronizer().mergeBag(serverEntity)
		newSynchronizer().mergeBag(serverEntity.copy(id = 6, props = null))

		coVerify(exactly = 1) { notesRepository.mergeSyncedBag(any(), any(), any()) }
		coVerify(exactly = 1) { notesRepository.mergeSyncedBag(5, created, bag) }
		coVerify(exactly = 0) { notesRepository.storeSynced(any(), any()) }
	}

	private val restored = RestoredBoards(at = 100, boardIds = setOf("a"))
	private val placed: PropertyBag = mapOf("board" to mapOf("place:a" to PropertyEntry("1,2,0", at = 50)))
	private val takenOff: PropertyBag = mapOf("board" to mapOf("place:a" to PropertyEntry(null, at = 100)))

	private fun serverNote(createdSecond: Long) = ApiProjectEntity.NoteEntity(
		id = 5,
		content = "server body",
		created = Instant.fromEpochSeconds(createdSecond),
		props = placed,
	)

	@Test
	fun `a restored note merges the server's bag without the placements added since the backup`() = runTest {
		coEvery { syncJournal.restoredBoards() } returns restored
		repositoryHolds(noteContainer(5))

		newSynchronizer().mergeBag(serverNote(createdSecond = 100))
		newSynchronizer().storeEntity(serverNote(createdSecond = 100), "sync-1", {})

		coVerify(exactly = 1) { notesRepository.mergeSyncedBag(5, any(), takenOff) }
		coVerify(exactly = 1) { notesRepository.storeSynced(match { it.id == 5 }, incoming = takenOff) }
	}

	@Test
	fun `an empty bag is taken without reading the journal`() = runTest {
		val note = serverNote(createdSecond = 100).copy(props = emptyMap())

		newSynchronizer().storeEntity(note, "sync-1", {})

		coVerify(exactly = 1) { notesRepository.storeSynced(match { it.id == 5 }, incoming = emptyMap()) }
		coVerify(exactly = 0) { syncJournal.restoredBoards() }
	}

	@Test
	fun `a note added since the backup keeps its placements`() = runTest {
		coEvery { syncJournal.restoredBoards() } returns restored
		every { notesRepository.findNoteForId(5) } returns null

		newSynchronizer().storeEntity(serverNote(createdSecond = 100), "sync-1", {})

		coVerify(exactly = 1) { notesRepository.storeSynced(any(), incoming = placed) }
	}

	@Test
	fun `another note under a restored note's id keeps its placements`() = runTest {
		coEvery { syncJournal.restoredBoards() } returns restored
		repositoryHolds(noteContainer(5))

		newSynchronizer().storeEntity(serverNote(createdSecond = 101), "sync-1", {})

		coVerify(exactly = 1) { notesRepository.storeSynced(any(), incoming = placed) }
	}

	@Test
	fun `createEntityForId carries the bag`() = runTest {
		repositoryHolds(noteContainer(5, props = bag), noteContainer(6))

		assertEquals(bag, newSynchronizer().createEntityForId(5).props)
		assertEquals(emptyMap(), newSynchronizer().createEntityForId(6).props)
	}

	@Test
	fun `hashEntities sends the bag hash`() = runTest {
		repositoryHolds(noteContainer(5, props = bag), noteContainer(6), noteContainer(7, props = bag))

		val hashes = newSynchronizer().hashEntities(newIds = listOf(7))

		assertEquals(
			mapOf(5 to PropertyBagHasher.hash(bag), 6 to PropertyBagHasher.EMPTY),
			hashes.associate { it.id to it.bagHash },
		)
	}

	@Test
	fun `getBagHash is null only when there is no such note`() = runTest {
		repositoryHolds(noteContainer(5, props = bag), noteContainer(6))
		every { notesRepository.findNoteForId(99) } returns null
		val sync = newSynchronizer()

		assertEquals(PropertyBagHasher.hash(bag), sync.getBagHash(5))
		assertEquals(PropertyBagHasher.EMPTY, sync.getBagHash(6))
		assertNull(sync.getBagHash(99))
	}

	@Test
	fun `a note marked dirty has unsaved edits`() = runTest {
		coEvery { syncJournal.isEntityDirty(5) } returns true
		coEvery { syncJournal.isEntityDirty(6) } returns false

		assertTrue(newSynchronizer().hasUnsavedEdits(5))
		assertFalse(newSynchronizer().hasUnsavedEdits(6))
	}

	@Test
	fun `getEntityHash matches the entity's hash with a bag present`() = runTest {
		repositoryHolds(noteContainer(5, props = bag))
		val sync = newSynchronizer()

		val entity = sync.createEntityForId(5)

		assertEquals(bag, entity.props)
		assertEquals(entity.hash(), sync.getEntityHash(5))
		assertEquals(PropertyBagHasher.hash(entity.props), sync.getBagHash(5))
	}

	@Test
	fun `reIdEntity delegates to the repository`() = runTest {
		newSynchronizer().reIdEntity(oldId = 3, newId = 9)
		coVerify { notesRepository.reIdNote(3, 9) }
	}

	@Test
	fun `a note has nothing left to finish once it has moved`() = runTest {
		val synchronizer = newSynchronizer()

		synchronizer.finishMovingFiles(oldId = 3, newId = 9)

		assertEquals(emptySet(), synchronizer.finishReId(oldId = 3, newId = 9))
		coVerify(exactly = 0) { notesRepository.reIdNote(any(), any()) }
	}

	@Test
	fun `deleteEntityLocal deletes the note and logs`() = runTest {
		val logs = mutableListOf<SyncLogMessage>()

		newSynchronizer().deleteEntityLocal(7) { logs.add(it) }

		coVerify { notesRepository.deleteNote(7) }
		assertEquals(1, logs.size)
		assertEquals(SyncLogLevel.INFO, logs.first().level)
	}
}
