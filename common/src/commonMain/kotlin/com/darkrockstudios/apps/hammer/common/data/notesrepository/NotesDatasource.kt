package com.darkrockstudios.apps.hammer.common.data.notesrepository

import com.darkrockstudios.apps.hammer.base.http.readToml
import com.darkrockstudios.apps.hammer.base.http.readTomlOrNull
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContainer
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContent
import com.darkrockstudios.apps.hammer.common.data.projectbackup.stampedAt
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.InvalidSceneFilename
import com.darkrockstudios.apps.hammer.common.dependencyinjection.injectIoDispatcherNow
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.writeAtomically
import io.github.aakira.napier.Napier
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import net.peanuuutz.tomlkt.Toml
import okio.FileSystem
import okio.IOException
import okio.Path
import org.koin.core.component.KoinComponent

class NotesDatasource(
	private val projectDef: ProjectDef,
	private val fileSystem: FileSystem,
	private val toml: Toml
) : KoinComponent {
	private val ioDispatcher = injectIoDispatcherNow()

	private fun getNotesDirectory() = getNotesDirectory(projectDef, fileSystem)
	fun getNotePath(id: Int): HPath = getNotePath(id, projectDef, fileSystem)

	suspend fun loadNotes(): List<NoteContainer> = withContext(ioDispatcher) {
		val dir = getNotesDirectory().toOkioPath()
		val files = fileSystem.listRecursively(dir)
		val noteFiles = files.filterNotePathsOkio()

		val notes = noteFiles.mapNotNull { path -> loadNoteOrNull(path) }.toList()
		return@withContext notes
	}

	private fun loadNoteOrNull(path: Path): NoteContainer? =
		fileSystem.readTomlOrNull<NoteContainer>(path, toml) { e ->
			Napier.e("Skipping malformed note file: ${path.toHPath().path}", e)
		}

	/** The [note] with an id, null when it has none that can be read, and the [path] saving it replaces. */
	class StoredNote internal constructor(val note: NoteContent?, internal val path: Path)

	suspend fun findNote(id: Int): StoredNote = withContext(ioDispatcher) {
		val path = findNotePath(id)
		// The file named for an id can hold a note with another one.
		val note = if (fileSystem.exists(path)) loadNoteOrNull(path)?.note?.takeIf { it.id == id } else null
		StoredNote(note, path)
	}

	suspend fun storeNote(newNote: NoteContainer) = withContext(ioDispatcher) {
		val path = getNotePath(newNote.note.id).toOkioPath()
		if (fileSystem.exists(path)) throw IOException("Note file already exists: $path")
		writeNote(path, newNote)
	}

	suspend fun deleteNote(id: Int) = withContext(ioDispatcher) {
		fileSystem.delete(findNotePath(id), true)
	}

	/** Pass what [findNote] gave for the note as [replacing], if it has been looked up: finding it can read every note. */
	suspend fun updateNote(noteContent: NoteContent, replacing: StoredNote? = null) = withContext(ioDispatcher) {
		val path = getNotePath(noteContent.id).toOkioPath()
		writeNote(path, NoteContainer(noteContent), movingFrom = replacing?.path ?: findNotePath(noteContent.id))
	}

	suspend fun reIdNote(oldId: Int, newId: Int): NoteContent = withContext(ioDispatcher) {
		val oldPath = findNotePath(oldId)
		val newNote = fileSystem.readToml<NoteContainer>(oldPath, toml).note.copy(id = newId)
		writeNote(getNotePath(newId).toOkioPath(), NoteContainer(newNote), movingFrom = oldPath)
		return@withContext newNote
	}

	/**
	 * Makes what last changed in a note's bag before [at] count as changed then, for a project just restored from
	 * a backup. Works by file, not by id, as two files can hold the same one. A file that can't be read or written
	 * is left as it is.
	 */
	suspend fun stampBags(at: Long) = withContext(ioDispatcher) {
		val paths = fileSystem.listRecursively(getNotesDirectory().toOkioPath()).filterNotePathsOkio()
		paths.forEach { path ->
			val note = loadNoteOrNull(path)?.note ?: return@forEach
			val stamped = note.copy(props = note.props.stampedAt(at))
			if (stamped == note) return@forEach
			try {
				writeNote(path, NoteContainer(stamped))
			} catch (e: IOException) {
				Napier.e("Failed to update the property bag of restored note: ${path.toHPath().path}", e)
			}
		}
	}

	private fun writeNote(path: Path, note: NoteContainer, movingFrom: Path? = null) {
		val noteToml = encodeNote(note, toml)
		fileSystem.writeAtomically(path, movingFrom) {
			writeUtf8(noteToml)
		}
	}

	// The loader reads every note file and takes the id from its content, so the file can sit elsewhere.
	private fun findNotePath(id: Int): Path {
		val expected = getNotePath(id).toOkioPath()
		if (fileSystem.exists(expected)) return expected
		return fileSystem.listRecursively(getNotesDirectory().toOkioPath()).filterNotePathsOkio()
			.firstOrNull { path -> loadNoteOrNull(path)?.note?.id == id }
			?: expected
	}

	companion object {
		val NOTE_FILENAME_PATTERN = Regex("""note-(\d+)\.toml""")
		const val NOTES_FILENAME_EXTENSION = ".toml"
		const val NOTES_DIRECTORY = "notes"

		/** Leaves the value of a removed property out of the file: TOML has no null. */
		fun encodeNote(note: NoteContainer, toml: Toml): String =
			Toml(from = toml) { explicitNulls = false }.encodeToString(note)

		fun getNoteFilenameFromId(id: Int): String {
			return "note-$id.toml"
		}

		fun getNoteIdFromFilename(fileName: String): Int {
			val captures = NOTE_FILENAME_PATTERN.matchEntire(fileName)
				?: throw IllegalStateException("Note filename was bad: $fileName")
			try {
				val sceneId = captures.groupValues[1].toInt()
				return sceneId
			} catch (e: NumberFormatException) {
				throw InvalidSceneFilename("Number format exception", fileName, e)
			} catch (e: IllegalStateException) {
				throw InvalidSceneFilename("Invalid filename", fileName, e)
			}
		}

		fun getNotePath(id: Int, projectDef: ProjectDef, fileSystem: FileSystem): HPath {
			val dir = getNotesDirectory(projectDef, fileSystem).toOkioPath()
			val path = dir / getNoteFilenameFromId(id)
			return path.toHPath()
		}

		fun getNotesDirectory(projectDef: ProjectDef, fileSystem: FileSystem): HPath {
			val projOkPath = projectDef.path.toOkioPath()
			val sceneDirPath = projOkPath.div(NOTES_DIRECTORY)
			if (!fileSystem.exists(sceneDirPath)) {
				fileSystem.createDirectories(sceneDirPath)
			}
			return sceneDirPath.toHPath()
		}
	}
}

fun Sequence<HPath>.filterNotesPaths() = filter {
	!it.name.startsWith(".") && NotesDatasource.NOTE_FILENAME_PATTERN.matches(it.name)
}.sortedBy { it.name }

fun Sequence<Path>.filterNotePathsOkio() =
	map { it.toHPath() }
		.filterNotesPaths()
		.map { it.toOkioPath() }
		.filter { path -> !path.segments.any { part -> part.startsWith(".") } }