package com.darkrockstudios.apps.hammer.common.data.encyclopediarepository

import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryContainer
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryContent
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryDef
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.InvalidSceneFilename
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.isHiddenWithin
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.writeAtomically
import io.github.aakira.napier.Napier
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import net.peanuuutz.tomlkt.Toml
import okio.*

class EncyclopediaDatasource(
	private val projectDef: ProjectDef,
	private val toml: Toml,
	private val fileSystem: FileSystem,
) {
	private fun getTypeDirectory(type: EntryType): HPath {
		return getTypeDirectory(projectDef, type, fileSystem)
	}

	private fun getEncyclopediaDirectory(): HPath {
		return getEncyclopediaDirectory(projectDef, fileSystem)
	}

	fun getEntryPath(entryContent: EntryContent): HPath =
		resolveEntryPath(entryContent.id, entryContent.type, entryContent.name).toHPath()

	fun getEntryPath(entryDef: EntryDef): HPath =
		resolveEntryPath(entryDef.id, entryDef.type, entryDef.name).toHPath()

	/** Where a new or saved entry belongs: its type's directory. */
	private fun canonicalEntryPath(id: Int, type: EntryType, name: String): Path =
		getTypeDirectory(type).toOkioPath() / getEntryFilename(id, type, name)

	/**
	 * Where this entry lives on disk: its type's directory or, failing that, another type's. Falls
	 * back to its own type's so callers writing a new file always put it there.
	 */
	private fun resolveEntryPath(id: Int, type: EntryType, name: String): Path {
		val canonical = canonicalEntryPath(id, type, name)
		if (fileSystem.exists(canonical)) return canonical

		val misplaced = listEntryPaths().firstOrNull { it.name == canonical.name }
		if (misplaced != null) {
			Napier.w("Entry $id lives at $misplaced, not in its ${type.text} directory")
			return misplaced
		}
		return canonical
	}

	fun getEntryPath(id: Int): HPath {
		return findEntryPath(id) ?: throw EntryNotFound(id)
	}

	fun findEntryPath(id: Int): HPath? =
		listEntryPaths().firstOrNull { getEntryIdFromFilename(it.name) == id }?.toHPath()

	private fun listEntryPaths(): Sequence<Path> {
		val dir = getEncyclopediaDirectory().toOkioPath()
		return fileSystem.listRecursively(dir).filterEntryPathsOkio(dir)
	}

	/** One entry per id: the first path in [listEntryPaths] order wins. */
	suspend fun loadEntriesImperative(): List<EntryDef> {
		val byId = LinkedHashMap<Int, Path>()
		for (path in listEntryPaths()) {
			val id = getEntryIdFromFilename(path.name)
			val existing = byId[id]
			if (existing == null) {
				byId[id] = path
			} else {
				Napier.e("Duplicate entry id $id on disk: keeping ${existing.name}, refusing ${path.name}")
			}
		}
		return byId.values.map { getEntryDef(it.toHPath()) }
	}

	fun loadEntry(entryDef: EntryDef): EntryContainer {
		val path = getEntryPath(entryDef)
		return loadEntry(path)
	}

	fun loadEntry(entryPath: HPath): EntryContainer {
		try {
			val path = entryPath.toOkioPath()
			val contentToml: String = fileSystem.read(path) {
				readUtf8()
			}

			val entry: EntryContainer = toml.decodeFromString(contentToml)
			return entry
		} catch (e: IOException) {
			throw EntryLoadError(entryPath, e)
		} catch (e: SerializationException) {
			throw EntryLoadError(entryPath, e)
		} catch (e: IllegalArgumentException) {
			// tomlkt coercion failures (e.g. NumberFormatException on a non-integer id) are
			// IllegalArgumentException, not SerializationException.
			throw EntryLoadError(entryPath, e)
		} catch (e: IllegalStateException) {
			// tomlkt parser errors surface as IllegalStateException.
			throw EntryLoadError(entryPath, e)
		}
	}

	suspend fun reIdEntry(oldId: Int, newId: Int) {
		val oldDef = getEntryDef(oldId)
		val newDef = oldDef.copy(id = newId)

		val oldPath = getEntryPath(oldDef).toOkioPath()
		val newPath = getEntryPath(newDef).toOkioPath()
		val content = try {
			loadEntry(oldPath.toHPath()).entry
		} catch (e: EntryLoadError) {
			Napier.w("Re-id of entry $oldId moves it without updating its unreadable content", e)
			null
		}
		// The id inside the file is what the entry's sync entity is looked up by.
		if (content != null) {
			fileSystem.writeAtomically(newPath, movingFrom = oldPath) {
				writeUtf8(toml.encodeToString(EntryContainer(content.copy(id = newId))))
			}
		} else {
			fileSystem.atomicMove(oldPath, newPath)
		}
	}

	/** The file moves before its content is replaced, so an interrupted [reIdEntry] can leave the old id inside. */
	fun finishReIdEntry(newId: Int) {
		val path = getEntryPath(newId)
		val content = try {
			loadEntry(path).entry
		} catch (e: EntryLoadError) {
			Napier.w("Re-id to entry $newId leaves its unreadable content", e)
			return
		}
		if (content.id == newId) return
		fileSystem.writeAtomically(path.toOkioPath()) {
			writeUtf8(toml.encodeToString(EntryContainer(content.copy(id = newId))))
		}
	}

	fun getEntryDef(entryPath: HPath): EntryDef {
		return getEntryDefFromFilename(entryPath.name, projectDef)
	}

	fun getEntryDef(id: Int): EntryDef {
		val path = getEntryPath(id)
		return getEntryDefFromFilename(path.name, projectDef)
	}

	fun findEntryDef(id: Int): EntryDef? {
		val path = findEntryPath(id)
		return if (path != null) {
			getEntryDefFromFilename(path.name, projectDef)
		} else {
			null
		}
	}

	suspend fun createEntry(container: EntryContainer): EntryDef {
		val entryToml = toml.encodeToString(container)

		val path = getEntryPath(container.entry).toOkioPath()

		fileSystem.write(path) {
			writeUtf8(entryToml)
		}

		return container.entry.toDef(projectDef)
	}

	suspend fun deleteEntry(entryDef: EntryDef): Boolean {
		val path = findEntryPath(entryDef.id)?.toOkioPath() ?: getEntryPath(entryDef).toOkioPath()
		fileSystem.delete(path)
		return true
	}

	suspend fun updateEntry(
		oldEntryDef: EntryDef,
		name: String,
		text: String,
		tags: Set<String>,
		aliases: List<String>,
		excludeFromDictionary: Boolean,
		images: List<Int>,
	): EntryContainer {
		val entry = EntryContent(
			id = oldEntryDef.id,
			name = name.trim(),
			type = oldEntryDef.type,
			text = text.trim(),
			tags = tags,
			aliases = aliases,
			excludeFromDictionary = excludeFromDictionary,
			images = images,
		)
		return writeEntry(oldEntryDef, entry)
	}

	/**
	 * Saves [entry] over [oldEntryDef], which may have had another name or type, at its path in its
	 * type's directory, via [writeAtomically]. No validation.
	 */
	fun writeEntry(oldEntryDef: EntryDef, entry: EntryContent): EntryContainer {
		val oldPath = getEntryPath(oldEntryDef.id).toOkioPath()
		val container = EntryContainer(entry)
		val entryToml = toml.encodeToString(container)

		// Not resolveEntryPath: that finds a misplaced file, which a save should move.
		val path = canonicalEntryPath(entry.id, entry.type, entry.name)
		fileSystem.writeAtomically(path, movingFrom = oldPath) {
			writeUtf8(entryToml)
		}

		return container
	}

	companion object {
		// Entry format: type~id~name.toml
		// The name group accepts any char except path separators and the delimiter; encoded
		// lookalikes pass through naturally.
		val ENTRY_FILENAME_PATTERN = Regex("""([a-zA-Z]+)~(\d+)~([^~/\\]+)\.toml""")

		const val ENCYCLOPEDIA_DIRECTORY = "encyclopedia"

		fun getEntryFilename(entryDef: EntryDef): String =
			getEntryFilename(
				id = entryDef.id,
				type = entryDef.type,
				name = entryDef.name
			)

		fun getEntryFilename(entry: EntryContent): String =
			getEntryFilename(
				id = entry.id,
				type = entry.type,
				name = entry.name
			)

		private fun getEntryFilename(id: Int, type: EntryType, name: String): String {
			return "${type.text}~$id~${ProjectsRepository.encodeForFilename(name)}.toml"
		}

		// The shortest file name limit among ext4, APFS and NTFS, in UTF-8 bytes.
		private const val MAX_FILENAME_BYTES = 255

		/**
		 * Why no file can hold entry [id] named [name], or [EntryError.NONE]. Only the file name
		 * matters here: it must read back as this entry and be one file systems accept.
		 */
		fun entryNameWriteProblem(id: Int, type: EntryType, name: String): EntryError {
			val trimmed = name.trim()
			val filename = getEntryFilename(id, type, trimmed)
			return when {
				ProjectsRepository.encodeForFilename(trimmed).isEmpty() -> EntryError.NAME_TOO_SHORT
				trimmed.any { it.isISOControl() } || !ENTRY_FILENAME_PATTERN.matches(filename) ->
					EntryError.NAME_INVALID_CHARACTERS
				filename.encodeToByteArray().size > MAX_FILENAME_BYTES -> EntryError.NAME_TOO_LONG
				else -> EntryError.NONE
			}
		}

		fun isEntryFilename(fileName: String): Boolean = ENTRY_FILENAME_PATTERN.matches(fileName)

		fun getEntryIdFromFilename(fileName: String): Int {
			val captures = ENTRY_FILENAME_PATTERN.matchEntire(fileName)
				?: throw IllegalStateException("Entry filename was bad: $fileName")
			try {
				val entryId = captures.groupValues[2].toInt()
				return entryId
			} catch (e: NumberFormatException) {
				throw InvalidSceneFilename("Number format exception", fileName, e)
			} catch (e: IllegalStateException) {
				throw InvalidSceneFilename("Invalid filename", fileName, e)
			}
		}

		fun getEntryDefFromFilename(fileName: String, projectDef: ProjectDef): EntryDef {
			val captures = ENTRY_FILENAME_PATTERN.matchEntire(fileName)
				?: throw IllegalStateException("Entry filename was bad: $fileName")
			try {
				val typeString = captures.groupValues[1]
				val entryId = captures.groupValues[2].toInt()
				val entryName = ProjectsRepository.decodeFromFilename(captures.groupValues[3])

				val type = EntryType.fromString(typeString)

				val def = EntryDef(
					projectDef = projectDef,
					id = entryId,
					type = type,
					name = entryName
				)
				return def
			} catch (e: NumberFormatException) {
				throw InvalidEntryFilename("Number format exception", fileName, e)
			} catch (e: IllegalStateException) {
				throw InvalidEntryFilename("Invalid filename", fileName, e)
			} catch (e: IllegalArgumentException) {
				throw InvalidEntryFilename(e.message ?: "Invalid filename argument", fileName, cause = e)
			}
		}

		fun getTypeDirectory(
			projectDef: ProjectDef,
			type: EntryType,
			fileSystem: FileSystem
		): HPath {
			val parentDir: Path = getEncyclopediaDirectory(projectDef, fileSystem).toOkioPath()
			val typePath = parentDir / type.text
			if (!fileSystem.exists(typePath)) {
				fileSystem.createDirectories(typePath)
			}

			return typePath.toHPath()
		}

		fun getEncyclopediaDirectory(projectDef: ProjectDef, fileSystem: FileSystem): HPath {
			val projOkPath = projectDef.path.toOkioPath()
			val sceneDirPath = projOkPath / ENCYCLOPEDIA_DIRECTORY
			if (!fileSystem.exists(sceneDirPath)) {
				fileSystem.createDirectories(sceneDirPath)
			}
			return sceneDirPath.toHPath()
		}
	}
}

class EntryNotFound(val id: Int) : IllegalArgumentException("Failed to find Entry for ID: $id")

/** Entry files among these paths, all of which are under [encyclopediaDir]. */
fun Sequence<Path>.filterEntryPathsOkio(encyclopediaDir: Path) =
	filter { !it.isHiddenWithin(encyclopediaDir) }
		.map { it.toHPath() }
		.filterEntryPaths()
		.map { it.toOkioPath() }

// Sorted without the extension so an original sorts before copies that append to its name
// (`Bob.toml` before `Bob.sync-conflict-....toml`); the first path per id is the one used.
fun Sequence<HPath>.filterEntryPaths() = filter {
	!it.name.startsWith(".") && EncyclopediaDatasource.isEntryFilename(it.name)
}.sortedBy { it.name.substringBeforeLast('.') }

open class InvalidEntryFilename(message: String, fileName: String, cause: Throwable? = null) :
	IllegalStateException("$fileName failed to parse because: $message", cause)