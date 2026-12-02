package repositories.encyclopedia

import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaDatasource
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryContainer
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryContent
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import kotlinx.coroutines.test.runTest
import okio.ForwardingFileSystem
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
import kotlin.test.assertTrue

/**
 * Saving an entry must never leave it without a file: the reference index reads entries in the
 * background while they are edited, and a crash mid-save must not lose one.
 */
class EncyclopediaDatasourceAtomicSaveTest : BaseTest() {

	private lateinit var ffs: FakeFileSystem
	private lateinit var personDir: Path

	/** After every delete and move, how many files entry 5 had. */
	private val filesAfterEachChange = mutableListOf<Int>()

	/** Fails the next write of a file whose name ends with this, when set. */
	private var failWritesEndingWith: String? = null

	private val projectDef = ProjectDef(
		id = testProjectId("Test Project"),
		name = "Test Project",
		path = "/projects/Test Project".toPath().toHPath(),
	)

	private val bob = EntryContent(id = 5, name = "Bob", type = EntryType.PERSON, text = "The real Bob", tags = emptySet())

	private fun entryFileCount(): Int =
		ffs.list(personDir).count { it.name.startsWith("person~5~") && it.name.endsWith(".toml") }

	private val watched by lazy {
		object : ForwardingFileSystem(ffs) {
			override fun delete(path: Path, mustExist: Boolean) {
				super.delete(path, mustExist)
				filesAfterEachChange += entryFileCount()
			}

			override fun atomicMove(source: Path, target: Path) {
				super.atomicMove(source, target)
				filesAfterEachChange += entryFileCount()
			}

			override fun sink(file: Path, mustCreate: Boolean): Sink {
				failWritesEndingWith?.let { if (file.name.endsWith(it)) throw IOException("disk full") }
				return super.sink(file, mustCreate)
			}
		}
	}

	private lateinit var datasource: EncyclopediaDatasource

	@BeforeEach
	override fun setup() {
		super.setup()
		ffs = FakeFileSystem()
		ffs.createDirectories(projectDef.path.toOkioPath())
		datasource = EncyclopediaDatasource(projectDef, createTomlSerializer(), watched)
		personDir = projectDef.path.toOkioPath() / "encyclopedia" / "person"
	}

	@AfterEach
	override fun tearDown() {
		super.tearDown()
		ffs.checkNoOpenFiles()
	}

	private suspend fun save(name: String, text: String) = datasource.updateEntry(
		oldEntryDef = datasource.loadEntriesImperative().single { it.id == 5 },
		name = name,
		text = text,
		tags = emptySet(),
		aliases = emptyList(),
		excludeFromDictionary = false,
		images = emptyList(),
	)

	private fun storedText(): String = datasource.loadEntry(datasource.getEntryPath(5)).entry.text

	@Test
	fun `an edited entry has a file the whole time`() = runTest {
		datasource.createEntry(EntryContainer(bob))

		save(name = "Bob", text = "Bob, edited")

		assertEquals("Bob, edited", storedText())
		assertTrue(filesAfterEachChange.isNotEmpty())
		assertTrue(filesAfterEachChange.all { it == 1 }, "the entry didn't have exactly one file during the save")
	}

	@Test
	fun `a renamed entry has one file the whole time and ends up only under its new name`() = runTest {
		datasource.createEntry(EntryContainer(bob))

		save(name = "Robert", text = "Bob, renamed")

		assertTrue(filesAfterEachChange.all { it == 1 }, "the entry didn't have exactly one file during the save")
		assertEquals(listOf("person~5~Robert.toml"), ffs.list(personDir).map { it.name })
		assertEquals("Bob, renamed", storedText())
	}

	@Test
	fun `a rename that fails to write keeps the old name and content and leaves no temp file`() = runTest {
		datasource.createEntry(EntryContainer(bob))
		failWritesEndingWith = ".tmp"

		assertFailsWith<IOException> { save(name = "Robert", text = "never written") }

		assertEquals("The real Bob", storedText())
		assertEquals(listOf("person~5~Bob.toml"), ffs.list(personDir).map { it.name })
	}
}
