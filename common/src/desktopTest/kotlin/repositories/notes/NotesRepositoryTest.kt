package repositories.notes

import PROJECT_2_NAME
import app.cash.turbine.test
import com.darkrockstudios.apps.hammer.base.http.readToml
import com.darkrockstudios.apps.hammer.base.props.MAX_OWNER_BYTES
import com.darkrockstudios.apps.hammer.base.props.PropertyBag
import com.darkrockstudios.apps.hammer.base.props.PropertyEntry
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.isFailure
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.notesrepository.InvalidNote
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NoteError
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesDatasource
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository.Companion.MAX_NOTE_SIZE
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository.Companion.MAX_TAG_SIZE
import com.darkrockstudios.apps.hammer.common.data.notesrepository.InvalidPropertyName
import com.darkrockstudios.apps.hammer.common.data.notesrepository.PropertyLimitExceeded
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContainer
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContent
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import createProject
import getProjectDef
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.peanuuutz.tomlkt.Toml
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Sink
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import utils.BaseTest
import java.util.stream.Stream
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class NotesRepositoryTest : BaseTest() {

	private val projectDef = getProjectDef(PROJECT_2_NAME)

	private lateinit var idAllocator: IdAllocator
	private lateinit var syncJournal: SyncJournal
	private lateinit var datasource: NotesDatasource
	private lateinit var ffs: FakeFileSystem
	private lateinit var toml: Toml

	@BeforeEach
	override fun setup() {
		super.setup()
		ffs = FakeFileSystem()
		toml = createTomlSerializer()
		idAllocator = mockk()
		syncJournal = mockk()
		setupKoin()
	}

	private fun createRepository(fileSystem: FileSystem = ffs): NotesRepository {
		datasource = NotesDatasource(projectDef, fileSystem, toml)
		return NotesRepository(projectDef, idAllocator, syncJournal, datasource)
	}

	@Test
	fun `Load notes on init`() = runTest {
		createProject(ffs, PROJECT_2_NAME)

		val repo = createRepository()

		repo.notesListFlow.test {
			val notes = awaitItem()
			assertEquals(3, notes.size)
		}
	}

	@Test
	fun `Load notes`() = runTest {
		createProject(ffs, PROJECT_2_NAME)

		val repo = createRepository()
		repo.loadNotes()

		repo.notesListFlow.test {
			// Skip the initial load from the ctor
			skipItems(1)
			val notes = awaitItem()
			assertEquals(3, notes.size)
		}
	}

	@Test
	fun `Delete note`() = runTest {
		createProject(ffs, PROJECT_2_NAME)
		coEvery { syncJournal.recordIdDeletion(any()) } just Runs
		val noteId = 12

		val repo = createRepository()
		val path = datasource.getNotePath(noteId).toOkioPath()
		assertTrue(ffs.exists(path))

		repo.deleteNote(noteId)

		assertFalse(ffs.exists(path))
		// The deletion must land in the journal or the server resurrects the note on next sync.
		coVerify { syncJournal.recordIdDeletion(noteId) }

		repo.notesListFlow.test {
			val notes = awaitItem()
			assertEquals(2, notes.size)
			assertNull(notes.find { it.note.id == noteId })
		}
	}

	@Test
	fun `Update note`() = runTest {
		createProject(ffs, PROJECT_2_NAME)
		coEvery { syncJournal.recordsChanges() } returns false
		val noteId = 12

		val noteContainer = NoteContainer(
			NoteContent(
				id = noteId,
				created = Instant.fromEpochSeconds(123456),
				content = "Updated note content"
			)
		)

		val repo = createRepository()
		val path = datasource.getNotePath(noteId).toOkioPath()
		assertTrue(ffs.exists(path))

		repo.updateNote(noteContainer.note, false)

		val loadedNote: NoteContainer = ffs.readToml(path, toml)
		assertEquals(noteContainer, loadedNote)

		repo.notesListFlow.test {
			val notes = awaitItem()
			assertEquals(3, notes.size)
			assertEquals(noteContainer, notes.find { it.note.id == noteId })
		}
	}

	@Test
	fun `Create note`() = runTest {
		createProject(ffs, PROJECT_2_NAME)
		coEvery { syncJournal.recordIdDeletion(any()) } just Runs
		coEvery { syncJournal.recordsChanges() } returns false
		coEvery { idAllocator.claimNextId() } returns 15

		val noteText = "New note content"

		val repo = createRepository()
		val result = repo.createNote(noteText)
		assertTrue(isSuccess(result))

		val path = datasource.getNotePath(result.data.id).toOkioPath()
		assertTrue(ffs.exists(path))

		repo.notesListFlow.test {
			val notes = awaitItem()
			assertEquals(4, notes.size)
			assertEquals(result.data, notes.find { it.note.id == result.data.id }?.note)
			assertEquals(noteText, notes.find { it.note.id == result.data.id }?.note?.content)
		}
	}

	@Test
	fun `Create note with tags persists cleaned tags`() = runTest {
		createProject(ffs, PROJECT_2_NAME)
		coEvery { syncJournal.recordIdDeletion(any()) } just Runs
		coEvery { syncJournal.recordsChanges() } returns false
		coEvery { idAllocator.claimNextId() } returns 15

		val repo = createRepository()
		val result = repo.createNote(
			noteText = "Note with tags",
			tags = setOf("  alpha  ", "#beta", "alpha", "with space", "")
		)

		assertTrue(isSuccess(result))
		assertEquals(setOf("alpha", "beta"), result.data.tags)

		val path = datasource.getNotePath(result.data.id).toOkioPath()
		val loaded: NoteContainer = ffs.readToml(path, toml)
		assertEquals(setOf("alpha", "beta"), loaded.note.tags)
	}

	@Test
	fun `Create note rejects tag exceeding MAX_TAG_SIZE`() = runTest {
		createProject(ffs, PROJECT_2_NAME)
		coEvery { syncJournal.recordIdDeletion(any()) } just Runs
		coEvery { syncJournal.recordsChanges() } returns false
		coEvery { idAllocator.claimNextId() } returns 15

		val repo = createRepository()
		val result = repo.createNote(
			noteText = "Note",
			tags = setOf("x".repeat(MAX_TAG_SIZE + 1))
		)

		assertTrue(isFailure(result))
		assertEquals(NoteError.TAG_TOO_LONG, (result.exception as InvalidNote).error)
	}

	@Test
	fun `Update note round-trips tags through TOML`() = runTest {
		createProject(ffs, PROJECT_2_NAME)
		coEvery { syncJournal.recordsChanges() } returns false
		val noteId = 12

		val updated = NoteContent(
			id = noteId,
			created = Instant.fromEpochSeconds(123456),
			content = "Updated",
			tags = setOf("foo", "bar"),
		)

		val repo = createRepository()
		repo.updateNote(updated, false)

		val loaded: NoteContainer = ffs.readToml(datasource.getNotePath(noteId).toOkioPath(), toml)
		assertEquals(setOf("foo", "bar"), loaded.note.tags)
	}

	@ParameterizedTest
	@MethodSource("provideCreateFailureTestData")
	fun `Create note failure for invalid name`(noteText: String, error: NoteError) = runTest {
		createProject(ffs, PROJECT_2_NAME)
		coEvery { syncJournal.recordIdDeletion(any()) } just Runs
		coEvery { syncJournal.recordsChanges() } returns false
		coEvery { idAllocator.claimNextId() } returns 15

		val repo = createRepository()
		val result = repo.createNote(noteText)
		assertTrue(isFailure(result))
		assertEquals((result.exception as InvalidNote).error, error)

		repo.notesListFlow.test {
			val notes = awaitItem()
			assertEquals(3, notes.size)
		}
	}

	@Test
	fun `Get Note by Id`() = runTest {
		createProject(ffs, PROJECT_2_NAME)
		val noteId = 12

		val repo = createRepository()
		val note = repo.getNoteById(noteId)

		assertNotNull(note)
		assertEquals("Content of the first note!", note.note.content)
	}

	@Test
	fun `ReId Note`() = runTest {
		createProject(ffs, PROJECT_2_NAME)

		val repo = createRepository()
		advanceUntilIdle()

		val oldPath = datasource.getNotePath(14).toOkioPath()
		val newPath = datasource.getNotePath(15).toOkioPath()
		assertTrue(ffs.exists(oldPath))
		assertFalse(ffs.exists(newPath))

		repo.reIdNote(14, 15)

		assertFalse(ffs.exists(oldPath))
		assertTrue(ffs.exists(newPath))
		// The id is also embedded in the file contents and must be rewritten, not just the filename.
		val rewritten: NoteContainer = ffs.readToml(newPath, toml)
		assertEquals(15, rewritten.note.id)
	}

	@Test
	fun `noteContentChangedFlow emits on create update and delete`() = runTest {
		createProject(ffs, PROJECT_2_NAME)
		coEvery { syncJournal.recordIdDeletion(any()) } just Runs
		coEvery { syncJournal.recordsChanges() } returns false
		coEvery { idAllocator.claimNextId() } returns 20

		val repo = createRepository()
		advanceUntilIdle()

		repo.noteContentChangedFlow.test {
			repo.createNote("a note")
			awaitItem()

			repo.updateNote(
				NoteContent(id = 12, created = Instant.fromEpochSeconds(1), content = "x"),
				markForSync = false,
			)
			awaitItem()

			repo.deleteNote(13)
			awaitItem()
		}
	}

	private val redBag: PropertyBag = mapOf("board" to mapOf("color" to PropertyEntry("red", at = 1)))

	/** A loaded repository whose journal accepts bag changes and records nothing else. */
	private fun TestScope.createLoadedRepository(fileSystem: FileSystem = ffs): NotesRepository {
		createProject(ffs, PROJECT_2_NAME)
		coEvery { syncJournal.recordBagChange() } just Runs
		coEvery { syncJournal.recordsChanges() } returns false
		return createRepository(fileSystem).also { advanceUntilIdle() }
	}

	private fun storedNote(id: Int): NoteContent = ffs.readToml<NoteContainer>(datasource.getNotePath(id).toOkioPath(), toml).note

	private fun NoteContent.values(owner: String = "board"): Map<String, String?>? =
		props[owner]?.mapValues { it.value.value }

	@Test
	fun `setProperty stores the value without marking the note dirty`() = runTest {
		val repo = createLoadedRepository()
		coEvery { syncJournal.recordsChanges() } returns true
		val before = storedNote(12)

		val result = repo.setProperty(12, "board", "place:0a1b2c3d", "1,-2,0")

		assertTrue(isSuccess(result))
		assertEquals(mapOf<String, String?>("place:0a1b2c3d" to "1,-2,0"), storedNote(12).values())
		assertEquals(before, storedNote(12).copy(props = emptyMap()))
		coVerify(exactly = 1) { syncJournal.recordBagChange() }
		coVerify(exactly = 0) { syncJournal.markEntityAsDirty(any()) }
	}

	@Test
	fun `setProperty leaves tags as they are stored`() = runTest {
		val repo = createLoadedRepository()
		val untidy = storedNote(12).copy(tags = setOf("#beta", " spaced "))
		datasource.updateNote(untidy)

		repo.setProperty(12, "board", "color", "teal")

		assertEquals(untidy, storedNote(12).copy(props = emptyMap()))
	}

	@Test
	fun `bag changes update the list and don't count as content`() = runTest {
		val repo = createLoadedRepository()

		repo.noteContentChangedFlow.test {
			repo.setProperty(12, "board", "color", "teal")
			repo.mergeSyncedBag(12, storedNote(12).created, mapOf("board" to mapOf("place:a" to PropertyEntry("1,2,0", at = 1))))
			expectNoEvents()
		}
		repo.notesListFlow.test {
			assertEquals(storedNote(12), awaitItem().find { it.note.id == 12 }?.note)
		}
		assertEquals(mapOf<String, String?>("color" to "teal", "place:a" to "1,2,0"), repo.findNoteForId(12)?.values())
	}

	@Test
	fun `a removed value is stored as an entry with a null value`() = runTest {
		val repo = createLoadedRepository()
		repo.setProperty(12, "board", "color", "teal")
		val setAt = storedNote(12).props.getValue("board").getValue("color").at

		repo.setProperty(12, "board", "color", null)

		val removed = storedNote(12).props.getValue("board").getValue("color")
		assertNull(removed.value)
		assertTrue(removed.at > setAt)
	}

	@Test
	fun `updateNote keeps the current bag`() = runTest {
		val repo = createLoadedRepository()
		repo.setProperty(12, "board", "color", "red")
		val heldByEditor = repo.findNoteForId(12)!!
		repo.setProperty(12, "board", "color", "teal")

		repo.updateNote(heldByEditor.copy(content = "Edited"), markForSync = false)

		assertEquals("Edited", storedNote(12).content)
		assertEquals(mapOf<String, String?>("color" to "teal"), storedNote(12).values())
		assertEquals(storedNote(12), repo.findNoteForId(12))
	}

	@Test
	fun `a text save and a bag change at the same moment both survive`() = runTest {
		val repo = createLoadedRepository()
		val held = repo.findNoteForId(12)!!

		launch { repo.updateNote(held.copy(content = "Edited"), markForSync = false) }
		launch { repo.setProperty(12, "board", "color", "teal") }
		launch { repo.setProperty(12, "board", "place:0a1b2c3d", "1,2,0") }
		advanceUntilIdle()

		assertEquals("Edited", storedNote(12).content)
		assertEquals(mapOf<String, String?>("color" to "teal", "place:0a1b2c3d" to "1,2,0"), storedNote(12).values())
		assertEquals(storedNote(12), repo.findNoteForId(12))
	}

	@Test
	fun `a note deleted during a bag change stays deleted`() = runTest {
		val repo = createLoadedRepository()
		coEvery { syncJournal.recordIdDeletion(any()) } just Runs

		launch { repo.setProperty(12, "board", "color", "teal") }
		launch { repo.deleteNote(12) }
		advanceUntilIdle()

		assertFalse(ffs.exists(datasource.getNotePath(12).toOkioPath()))
	}

	@Test
	fun `a note re-IDed during a bag change keeps the change and leaves no copy`() = runTest {
		val repo = createLoadedRepository()

		launch { repo.setProperty(14, "board", "color", "teal") }
		launch { repo.reIdNote(14, 15) }
		advanceUntilIdle()

		assertFalse(ffs.exists(datasource.getNotePath(14).toOkioPath()))
		assertEquals(mapOf<String, String?>("color" to "teal"), storedNote(15).values())
	}

	@Test
	fun `a re-ID started before the first load finishes`() = runTest {
		createProject(ffs, PROJECT_2_NAME)
		val repo = createRepository()

		repo.reIdNote(14, 15)
		advanceUntilIdle()

		assertEquals(setOf(12, 13, 15), repo.getNotes().map { it.note.id }.toSet())
	}

	@Test
	fun `setProperty past 16 KB fails with PropertyLimitExceeded and changes nothing`() = runTest {
		val repo = createLoadedRepository()
		repo.setProperty(12, "board", "k", "x".repeat(MAX_OWNER_BYTES - 1))
		repo.setProperty(12, "plugin.z", "other owner", "x")
		val before = storedNote(12)

		val result = repo.setProperty(12, "board", "k", "x".repeat(MAX_OWNER_BYTES))

		assertTrue(isFailure(result))
		assertIs<PropertyLimitExceeded>(result.exception)
		assertEquals(before, storedNote(12))
		assertEquals(before, repo.findNoteForId(12))
		coVerify(exactly = 2) { syncJournal.recordBagChange() }
	}

	@Test
	fun `setProperty refuses an owner or key the server would`() = runTest {
		val repo = createLoadedRepository()
		val before = storedNote(12)

		for ((owner, key) in listOf("board" to "a\u0001", "board\n" to "a", "board" to "\uD800")) {
			val result = repo.setProperty(12, owner, key, "x")

			assertTrue(isFailure(result))
			assertIs<InvalidPropertyName>(result.exception)
		}

		assertEquals(before, storedNote(12))
		coVerify(exactly = 0) { syncJournal.recordBagChange() }
	}

	@Test
	fun `a bag merged past 16 KB can still shrink`() = runTest {
		val repo = createLoadedRepository()
		val held = repo.findNoteForId(12)!!
		val half = "x".repeat(MAX_OWNER_BYTES / 2)
		repo.storeSynced(held, mapOf("board" to listOf("a", "b", "c").associateWith { PropertyEntry(half, at = 1) }))

		assertTrue(isFailure(repo.setProperty(12, "board", "d", "")))
		assertTrue(isSuccess(repo.setProperty(12, "board", "a", null)))

		assertEquals(mapOf("a" to null, "b" to half, "c" to half), storedNote(12).values())
	}

	@Test
	fun `a bag change whose caller is cancelled during the write is still recorded`() = runTest {
		var onWrite: () -> Unit = {}
		val repo = createLoadedRepository(object : ForwardingFileSystem(ffs) {
			override fun sink(file: Path, mustCreate: Boolean): Sink = super.sink(file, mustCreate).also { onWrite() }
		})
		val caller = launch(start = CoroutineStart.LAZY) { repo.setProperty(12, "board", "color", "teal") }
		onWrite = { caller.cancel() }

		caller.join()

		assertTrue(caller.isCancelled)
		assertEquals(mapOf<String, String?>("color" to "teal"), storedNote(12).values())
		assertEquals(storedNote(12), repo.findNoteForId(12))
		coVerify(exactly = 1) { syncJournal.recordBagChange() }
	}

	@Test
	fun `saving a note with no file of its own searches the folder once`() = runTest {
		var searches = 0
		val repo = createLoadedRepository(object : ForwardingFileSystem(ffs) {
			override fun listRecursively(dir: Path, followSymlinks: Boolean): Sequence<Path> {
				searches++
				return super.listRecursively(dir, followSymlinks)
			}
		})
		searches = 0

		repo.storeSynced(NoteContent(id = 40, created = Instant.fromEpochSeconds(1), content = "New here"), incoming = null)
		assertEquals(1, searches)

		repo.updateNote(NoteContent(id = 41, created = Instant.fromEpochSeconds(1), content = "Also new"), markForSync = false)
		assertEquals(2, searches)
	}

	@Test
	fun `a note in a misnamed file keeps its bag and moves to its own file`() = runTest {
		val repo = createLoadedRepository()
		val misnamed = datasource.getNotePath(77).toOkioPath()
		repo.setProperty(12, "board", "color", "teal")
		ffs.atomicMove(datasource.getNotePath(12).toOkioPath(), misnamed)

		repo.updateNote(repo.findNoteForId(12)!!.copy(content = "Edited", props = emptyMap()), markForSync = false)

		assertFalse(ffs.exists(misnamed))
		assertEquals("Edited", storedNote(12).content)
		assertEquals(mapOf<String, String?>("color" to "teal"), storedNote(12).values())
	}

	@Test
	fun `setProperty on a missing note fails`() = runTest {
		val repo = createLoadedRepository()

		assertTrue(isFailure(repo.setProperty(99, "board", "color", "teal")))

		assertFalse(ffs.exists(datasource.getNotePath(99).toOkioPath()))
		coVerify(exactly = 0) { syncJournal.recordBagChange() }
	}

	@Test
	fun `storeSynced with no incoming bag keeps the local one`() = runTest {
		val repo = createLoadedRepository()
		val downloaded = repo.findNoteForId(12)!!.copy(content = "From the server")
		repo.setProperty(12, "board", "color", "teal")

		repo.storeSynced(downloaded, incoming = null)

		assertEquals("From the server", storedNote(12).content)
		assertEquals(mapOf<String, String?>("color" to "teal"), storedNote(12).values())
	}

	@Test
	fun `storeSynced merges the incoming bag and records no change`() = runTest {
		val repo = createLoadedRepository()
		coEvery { syncJournal.recordsChanges() } returns true
		repo.setProperty(12, "board", "color", "teal")
		val incoming: PropertyBag = mapOf(
			"board" to mapOf("color" to PropertyEntry("red", at = 1), "place:0a1b2c3d" to PropertyEntry("1,2,0", at = 1)),
			"plugin.z" to mapOf("k" to PropertyEntry("v", at = 1)),
		)

		repo.storeSynced(repo.findNoteForId(12)!!, incoming)

		assertEquals(mapOf<String, String?>("color" to "teal", "place:0a1b2c3d" to "1,2,0"), storedNote(12).values())
		assertEquals(mapOf<String, String?>("k" to "v"), storedNote(12).values("plugin.z"))
		assertEquals(storedNote(12), repo.findNoteForId(12))
		coVerify(exactly = 1) { syncJournal.recordBagChange() }
		coVerify(exactly = 0) { syncJournal.markEntityAsDirty(any()) }
	}

	@Test
	fun `storeSynced over another note with its id takes only the incoming bag`() = runTest {
		val repo = createLoadedRepository()
		repo.setProperty(12, "board", "place:0a1b2c3d", "1,2,0")
		val held = repo.findNoteForId(12)!!
		val otherNote = held.copy(created = held.created + 1.seconds, content = "Another note")

		repo.storeSynced(otherNote, redBag)
		assertEquals(otherNote.copy(props = redBag), storedNote(12))

		repo.storeSynced(held, incoming = null)
		assertEquals(emptyMap(), storedNote(12).props)
	}

	@Test
	fun `storeSynced merges the bags of copies created within the same second`() = runTest {
		val repo = createLoadedRepository()
		repo.setProperty(12, "board", "color", "teal")
		val held = repo.findNoteForId(12)!!

		repo.storeSynced(held.copy(created = held.otherInstantInSameSecond()), incoming = null)

		assertEquals(mapOf<String, String?>("color" to "teal"), storedNote(12).values())
	}

	@Test
	fun `storeSynced stores a note this device did not have`() = runTest {
		val repo = createLoadedRepository()
		val downloaded = NoteContent(id = 40, created = Instant.fromEpochSeconds(1), content = "New here")

		repo.storeSynced(downloaded, redBag)

		assertEquals(downloaded.copy(props = redBag), storedNote(40))
	}

	@Test
	fun `mergeSyncedBag changes only the bag and records no change`() = runTest {
		val repo = createLoadedRepository()
		coEvery { syncJournal.recordsChanges() } returns true
		repo.setProperty(12, "board", "color", "teal")
		val edited = storedNote(12).copy(content = "Edited", tags = setOf("#beta", " spaced "))
		datasource.updateNote(edited)
		val incoming: PropertyBag =
			mapOf("board" to mapOf("color" to PropertyEntry("red", at = 1), "place:0a1b2c3d" to PropertyEntry("1,2,0", at = 1)))

		repo.mergeSyncedBag(12, edited.created, incoming)

		assertEquals(mapOf<String, String?>("color" to "teal", "place:0a1b2c3d" to "1,2,0"), storedNote(12).values())
		assertEquals(edited, storedNote(12).copy(props = edited.props))
		assertEquals(storedNote(12), repo.findNoteForId(12))
		coVerify(exactly = 1) { syncJournal.recordBagChange() }
		coVerify(exactly = 0) { syncJournal.markEntityAsDirty(any()) }
	}

	@Test
	fun `mergeSyncedBag writes nothing when the bag has nothing new`() = runTest {
		var writes = 0
		val repo = createLoadedRepository(object : ForwardingFileSystem(ffs) {
			override fun sink(file: Path, mustCreate: Boolean): Sink = super.sink(file, mustCreate).also { writes++ }
		})
		repo.setProperty(12, "board", "color", "teal")
		val before = storedNote(12)
		writes = 0

		for (incoming in listOf(emptyMap(), before.props, redBag)) {
			repo.mergeSyncedBag(12, before.created, incoming)
		}

		assertEquals(0, writes)
		assertEquals(before, storedNote(12))
	}

	@Test
	fun `mergeSyncedBag leaves another note with the id alone`() = runTest {
		val repo = createLoadedRepository()
		val before = storedNote(12)

		repo.mergeSyncedBag(12, before.created + 1.seconds, redBag)

		assertEquals(before, storedNote(12))
	}

	@Test
	fun `mergeSyncedBag merges into a copy created within the same second`() = runTest {
		val repo = createLoadedRepository()

		repo.mergeSyncedBag(12, storedNote(12).otherInstantInSameSecond(), redBag)

		assertEquals(mapOf<String, String?>("color" to "red"), storedNote(12).values())
	}

	@Test
	fun `mergeSyncedBag does nothing for a note that is gone`() = runTest {
		val repo = createLoadedRepository()
		coEvery { syncJournal.recordIdDeletion(any()) } just Runs
		val created = storedNote(12).created
		repo.deleteNote(12)

		repo.mergeSyncedBag(12, created, redBag)

		assertFalse(ffs.exists(datasource.getNotePath(12).toOkioPath()))
	}

	private fun NoteContent.otherInstantInSameSecond(): Instant =
		Instant.fromEpochSeconds(created.epochSeconds, (created.nanosecondsOfSecond + 1) % 1_000_000_000)

	companion object {
		@JvmStatic
		fun provideCreateFailureTestData(): Stream<Arguments> {
			return Stream.of(
				Arguments.of(
					"",
					NoteError.EMPTY
				),
				Arguments.of(
					"x".repeat(MAX_NOTE_SIZE + 1),
					NoteError.TOO_LONG
				),
			)
		}
	}
}