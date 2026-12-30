package repositories.notes

import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.base.props.PropertyBag
import com.darkrockstudios.apps.hammer.base.props.PropertyEntry
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesDatasource
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContainer
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContent
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import createProject
import getProjectDef
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import net.peanuuutz.tomlkt.Toml
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import testProjectId
import utils.BaseTest
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Instant

class NotesDatasourceTest : BaseTest() {

	private val projectDef = getProjectDef(PROJECT_2_NAME)

	private lateinit var ffs: FakeFileSystem
	private lateinit var toml: Toml
	private lateinit var datasource: NotesDatasource

	@BeforeEach
	override fun setup() {
		super.setup()
		ffs = FakeFileSystem()
		toml = createTomlSerializer()
		setupKoin()
		datasource = NotesDatasource(projectDef, ffs, toml)
	}

	private fun writeNoteFile(id: Int, contents: String) {
		val path = datasource.getNotePath(id).toOkioPath()
		ffs.write(path, mustCreate = true) {
			writeUtf8(contents)
		}
	}

	@Test
	fun `Malformed note file is skipped and other notes still load`() = runTest {
		createProject(ffs, PROJECT_2_NAME)
		writeNoteFile(99, "this is not valid toml @@@")

		val notes = datasource.loadNotes()

		assertEquals(3, notes.size)
		assertNull(notes.find { it.note.id == 99 })
	}

	@Test
	fun `Note with non-integer id is skipped and other notes still load`() = runTest {
		createProject(ffs, PROJECT_2_NAME)
		writeNoteFile(
			98,
			"""
				[note]
				id = "not-an-int"
				created = 0
				content = "broken"
			""".trimIndent()
		)

		val notes = datasource.loadNotes()

		assertEquals(3, notes.size)
		assertNull(notes.find { it.note.id == 98 })
	}

	private val bag: PropertyBag = mapOf(
		"board" to mapOf(
			"color" to PropertyEntry("teal", at = 1_767_000_000_000),
			"place:0a1b2c3d" to PropertyEntry("-3,12,0", at = 1_767_000_000_001),
			"place:removed1" to PropertyEntry(null, at = 1_767_000_000_002),
		),
		"plugin.z" to mapOf(
			"needs \"quotes\" = [here] # and \\" to PropertyEntry("line one\nline \"two\" \\ 'three' \u00e9", at = 1),
			"" to PropertyEntry("", at = 2),
		),
	)

	private fun note(id: Int = 5, props: PropertyBag = bag) = NoteContent(
		id = id,
		created = Instant.fromEpochSeconds(1000),
		content = "First line\n\nSecond [note.props] line",
		tags = setOf("a", "b"),
		props = props,
	)

	private fun noteText(id: Int): String = ffs.read(datasource.getNotePath(id).toOkioPath()) { readUtf8() }

	@Test
	fun `a note's bag survives a save and load`(@TempDir dir: Path) = runTest {
		val realProject = ProjectDef(testProjectId("Real"), "Real", dir.toOkioPath().toHPath())
		val onDisk = NotesDatasource(realProject, FileSystem.SYSTEM, toml)

		onDisk.storeNote(NoteContainer(note()))

		assertEquals(listOf(NoteContainer(note())), onDisk.loadNotes())
		assertEquals(note(), onDisk.findNote(5).note)
	}

	@Test
	fun `a removed entry is written without a value`() = runTest {
		datasource.storeNote(NoteContainer(note()))

		assertFalse(noteText(5).contains("null"))
	}

	@Test
	fun `a note file without a bag loads with an empty one`() = runTest {
		createProject(ffs, PROJECT_2_NAME)

		assertEquals(listOf<PropertyBag>(emptyMap(), emptyMap(), emptyMap()), datasource.loadNotes().map { it.note.props })
	}

	@Test
	fun `an empty bag adds nothing to the file`() = runTest {
		datasource.storeNote(NoteContainer(note(props = emptyMap()).copy(content = "Text")))

		assertFalse(noteText(5).contains("props"))
	}

	@Test
	fun `a note without a bag is written in the format it always had`() = runTest {
		datasource.storeNote(NoteContainer(note(props = emptyMap())))

		val quotes = "\"\"\""
		val expected = "\n" + """
			[note]
			id = 5
			created = "1970-01-01T00:16:40Z"
			content = $quotes
			First line

			Second [note.props] line$quotes
			tags = [
				"a",
				"b"
			]
		""".trimIndent()
		assertEquals(expected, noteText(5))
	}

	@Test
	fun `re-ID keeps the bag`() = runTest {
		datasource.storeNote(NoteContainer(note()))

		assertEquals(note(id = 9), datasource.reIdNote(5, 9))

		assertEquals(listOf(NoteContainer(note(id = 9))), datasource.loadNotes())
	}

	/** The note file as apps without property bags read it. */
	@Serializable
	private data class BaglessContainer(val note: BaglessNote)

	@Serializable
	private data class BaglessNote(val id: Int, val created: Instant, val content: String, val tags: Set<String>)

	@Test
	fun `an app without bags can read a note that has one`() = runTest {
		datasource.storeNote(NoteContainer(note()))

		val read = toml.decodeFromString<BaglessContainer>(noteText(5)).note

		assertEquals(BaglessNote(5, note().created, note().content, note().tags), read)
	}
}
