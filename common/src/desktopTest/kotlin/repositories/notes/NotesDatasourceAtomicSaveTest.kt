package repositories.notes

import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesDatasource
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContainer
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContent
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.ForwardingFileSystem
import okio.ForwardingSink
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testProjectId
import utils.BaseTest
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.time.Instant

/** A failed or interrupted save must leave a note's file as it was. */
class NotesDatasourceAtomicSaveTest : BaseTest() {

	private lateinit var ffs: FakeFileSystem
	private lateinit var datasource: NotesDatasource

	/** When set, every write gets partway through and then fails. */
	private var failWrites = false

	private val projectDef = ProjectDef(
		id = testProjectId("Test Project"),
		name = "Test Project",
		path = "/projects/Test Project".toPath().toHPath(),
	)

	private val note = NoteContent(id = 5, created = Instant.fromEpochSeconds(0), content = "The original note")

	@BeforeEach
	override fun setup() {
		super.setup()
		setupKoin()
		ffs = FakeFileSystem()
		val failing = object : ForwardingFileSystem(ffs) {
			override fun sink(file: Path, mustCreate: Boolean): Sink {
				val sink = super.sink(file, mustCreate)
				if (!failWrites) return sink
				return object : ForwardingSink(sink) {
					override fun write(source: Buffer, byteCount: Long) {
						super.write(source, minOf(byteCount, 4))
						throw IOException("disk full")
					}
				}
			}
		}
		datasource = NotesDatasource(projectDef, failing, createTomlSerializer())
	}

	@AfterEach
	override fun tearDown() {
		super.tearDown()
		ffs.checkNoOpenFiles()
	}

	private fun notePath(id: Int) = datasource.getNotePath(id).toOkioPath()

	private fun readNote(id: Int): NoteContent =
		createTomlSerializer().decodeFromString(NoteContainer.serializer(), ffs.read(notePath(id)) { readUtf8() }).note

	private fun noteFiles() = ffs.list(notePath(note.id).parent!!)

	@Test
	fun `a failed update keeps the note's old content`() = runTest {
		datasource.storeNote(NoteContainer(note))
		failWrites = true

		assertFailsWith<IOException> { datasource.updateNote(note.copy(content = "An edit that never lands")) }

		assertEquals(note, readNote(note.id))
		assertEquals(listOf(notePath(note.id)), noteFiles())
	}

	@Test
	fun `a failed re-id keeps the note under its old id`() = runTest {
		datasource.storeNote(NoteContainer(note))
		failWrites = true

		assertFailsWith<IOException> { datasource.reIdNote(oldId = note.id, newId = 9) }

		assertEquals(note, readNote(note.id))
		assertEquals(listOf(notePath(note.id)), noteFiles())
	}

	@Test
	fun `a re-id moves the note to its new id`() = runTest {
		datasource.storeNote(NoteContainer(note))

		datasource.reIdNote(oldId = note.id, newId = 9)

		assertEquals(note.copy(id = 9), readNote(9))
		assertEquals(listOf(notePath(9)), noteFiles())
	}

	@Test
	fun `re-running a re-id that was interrupted after the move finishes it`() = runTest {
		datasource.storeNote(NoteContainer(note))
		ffs.atomicMove(notePath(note.id), notePath(9))

		datasource.reIdNote(oldId = note.id, newId = 9)

		assertEquals(note.copy(id = 9), readNote(9))
		assertEquals(listOf(notePath(9)), noteFiles())
	}

	@Test
	fun `a failed create leaves no note file behind`() = runTest {
		failWrites = true

		assertFailsWith<IOException> { datasource.storeNote(NoteContainer(note)) }

		assertFalse(ffs.exists(notePath(note.id)))
		assertEquals(emptyList(), noteFiles())
	}

	@Test
	fun `creating a note over an existing file fails and keeps the existing one`() = runTest {
		datasource.storeNote(NoteContainer(note))

		assertFailsWith<IOException> { datasource.storeNote(NoteContainer(note.copy(content = "A duplicate"))) }

		assertEquals(note, readNote(note.id))
		assertEquals(listOf(notePath(note.id)), noteFiles())
	}
}
