package repositories

import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.duplicateids.DuplicateIdKind
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.EncyclopediaIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.NotesIdDatasource
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesDatasource
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneDatasource
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import org.junit.jupiter.api.Test
import repositories.duplicateids.RationalizerTestBase
import testProjectId
import kotlin.test.assertEquals

/** Hidden folders above a project don't affect it; hidden folders inside its content are skipped. */
class HiddenFoldersTest : RationalizerTestBase() {

	// ".archived" is also the name of the folder archived scenes live in.
	override val projectDef = ProjectDef(
		id = testProjectId("Test Project"),
		name = "Test Project",
		path = "/home/.stories/.archived/Test Project".toPath().toHPath(),
	)

	private fun writeNotes() {
		write("notes/note-3.toml", noteToml(3, "Visible"))
		write("notes/.trash/note-8.toml", noteToml(8, "Hidden"))
		write("notes/.trash/old/note-9.toml", noteToml(9, "Hidden deeper"))
	}

	private fun writeEntries() {
		write("encyclopedia/person/person~5~Bob.toml", entryToml(5, "Bob", "Visible"))
		write("encyclopedia/.trash/person~8~Ann.toml", entryToml(8, "Ann", "Hidden"))
		write("encyclopedia/person/.trash/person~9~Joe.toml", entryToml(9, "Joe", "Hidden deeper"))
	}

	@Test
	fun `Notes load`() = runTest {
		writeNotes()

		val notes = NotesDatasource(projectDef, ffs, toml).loadNotes()

		assertEquals(listOf(3), notes.map { it.note.id })
	}

	@Test
	fun `Note ids are found`() {
		writeNotes()

		assertEquals(setOf(3), NotesIdDatasource(ffs).findIds(projectDef))
	}

	@Test
	fun `Entries load`() = runTest {
		writeEntries()

		val entries = EncyclopediaDatasource(projectDef, toml, ffs).loadEntriesImperative()

		assertEquals(listOf(5), entries.map { it.id })
	}

	@Test
	fun `Entry ids are found`() {
		writeEntries()

		assertEquals(setOf(5), EncyclopediaIdDatasource(ffs).findIds(projectDef))
	}

	@Test
	fun `Duplicate notes and entries are found`() {
		write("notes/note-3.toml", noteToml(3, "One"))
		write("notes/note-4.toml", noteToml(3, "Two"))
		write("notes/.trash/note-3.toml", noteToml(3, "Hidden"))
		write("encyclopedia/person/person~5~Bob.toml", entryToml(5, "Bob", "One"))
		write("encyclopedia/person/person~5~Bobby.toml", entryToml(5, "Bobby", "Two"))
		write("encyclopedia/person/.trash/person~5~Bob.toml", entryToml(5, "Bob", "Hidden"))

		assertEquals(2, onlySet(DuplicateIdKind.Note).copies.size)
		assertEquals(2, onlySet(DuplicateIdKind.Entry).copies.size)
	}

	@Test
	fun `Scenes load and archived ones stay apart`() {
		write("scenes/0~Opening~1.md", "Visible")
		write("scenes/.archived/Cut~2.md", "Archived")

		val datasource = SceneDatasource(projectDef, ffs)

		assertEquals(listOf(1), datasource.getAllScenes().map { it.id })
		assertEquals(listOf(2), datasource.getArchivedScenes().map { it.id })
	}
}
