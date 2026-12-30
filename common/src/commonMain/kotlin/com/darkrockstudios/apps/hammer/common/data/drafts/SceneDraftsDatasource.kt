package com.darkrockstudios.apps.hammer.common.data.drafts

import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.validate.ProjectNameValidationResult
import com.darkrockstudios.apps.hammer.base.validate.ProjectNameValidator
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.SceneContent
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneDatasource
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.isWithin
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.writeAtomically
import io.github.aakira.napier.Napier
import okio.FileSystem
import okio.IOException
import okio.Path
import kotlin.time.Instant

class SceneDraftsDatasource(
	private val projectDef: ProjectDef,
	private val fileSystem: FileSystem,
) {
	fun getDraftPath(draftDef: DraftDef): HPath =
		(getSceneDraftsDirectory(draftDef.sceneId).toOkioPath() / getFilename(draftDef)).toHPath()

	fun getSceneIdsThatHaveDrafts(): List<Int> {
		val dir = getDraftsDirectory().toOkioPath()
		val sceneIds = fileSystem.list(dir).mapNotNull { path: Path ->
			val possibleSceneId = path.name.toIntOrNull()
			if (possibleSceneId != null && possibleSceneId > 0) {
				possibleSceneId
			} else {
				Napier.w("Found non-numeric directory in Drafts directory: $path")
				null
			}
		}
		return sceneIds
	}

	fun getDraftDef(draftId: Int): DraftDef? {
		val drafts = getSceneIdsThatHaveDrafts().flatMap { sceneId: Int ->
			findDrafts(sceneId)
		}
		return drafts.firstOrNull { draftDef: DraftDef ->
			draftDef.id == draftId
		}
	}

	fun findDrafts(sceneId: Int): List<DraftDef> {
		val draftsDir = getSceneDraftsDirectory(sceneId).toOkioPath()

		val drafts = if (fileSystem.exists(draftsDir)) {
			fileSystem.list(draftsDir).filter { path: Path ->
				validDraftFileName(path.name)
			}.mapNotNull { path: Path ->
				parseDraftFileName(path.name)
			}.filter { draftDef: DraftDef ->
				draftDef.sceneId == sceneId
			}.sortedBy { draftDef: DraftDef ->
				draftDef.draftTimestamp
			}
		} else {
			emptyList()
		}

		return drafts
	}

	suspend fun getAllDrafts(): Set<DraftDef> {
		val parentDir = getDraftsDirectory().toOkioPath()
		val drafts = fileSystem.list(parentDir)
			.mapNotNull { dir -> dir.name.toIntOrNull() }
			.flatMap { id -> findDrafts(id) }
			.toSet()

		return drafts
	}

	fun deleteDraft(id: Int): Boolean {
		val draftDef = getDraftDef(id)
		return if (draftDef != null) {
			val path = getDraftPath(draftDef).toOkioPath()
			fileSystem.delete(path, false)
			true
		} else {
			false
		}
	}

	/**
	 * Writes a draft downloaded by sync, removing any copy under another scene: the scene's id may have
	 * changed. Returns null, writing nothing, when no file can hold its name.
	 */
	fun insertSyncDraft(draftEntity: ApiProjectEntity.SceneDraftEntity): DraftDef? {
		val draftDef = draftEntity.toDraftDef()
		if (!canWriteDraftName(draftDef)) return null
		val path = getDraftPath(draftDef).toOkioPath()

		val draftsRoot = getSceneDraftsDirectory(draftDef.sceneId).toOkioPath()
		if (!path.isWithin(draftsRoot)) {
			error("Refusing to write draft outside its drafts directory: $path")
		}

		val parentPath = path.parent ?: error("Draft path didn't have parent: $path")
		fileSystem.createDirectories(parentPath)

		fileSystem.writeAtomically(path) {
			writeUtf8(draftEntity.content)
		}
		getSceneIdsThatHaveDrafts()
			.flatMap { findDrafts(it) }
			.filter { it.id == draftDef.id && it.sceneId != draftDef.sceneId }
			.forEach { fileSystem.delete(getDraftPath(it).toOkioPath()) }

		Napier.i { "Draft Saved: $path" }

		return draftDef
	}

	fun loadDraft(sceneItem: SceneItem, draftDef: DraftDef): SceneContent? {
		val path = getDraftPath(draftDef).toOkioPath()

		if (!fileSystem.exists(path)) {
			Napier.e("loadDraft failed: Draft file already exists: $path")
			return null
		}

		val sceneContent: SceneContent? = try {
			fileSystem.read(path) {
				val content = readUtf8()
				SceneContent(
					scene = sceneItem,
					markdown = content
				)
			}
		} catch (e: IOException) {
			Napier.e("Failed to load Draft ${draftDef.id} for scene Scene (${sceneItem.id})")
			null
		}

		return sceneContent
	}

	fun loadDraftContent(draftDef: DraftDef): String? {
		val path = getDraftPath(draftDef).toOkioPath()

		if (!fileSystem.exists(path)) {
			Napier.e("loadDraft failed: Draft file already exists: $path")
			return null
		}

		val sceneContent: String? = try {
			fileSystem.read(path) {
				readUtf8()
			}
		} catch (e: IOException) {
			Napier.e("Failed to load draft (${draftDef.id})")
			null
		}

		return sceneContent
	}

	fun storeDraft(draftDef: DraftDef, content: String): DraftDef? {
		val path = getDraftPath(draftDef).toOkioPath()
		val parentPath = path.parent ?: error("Draft path didn't have parent: $path")
		fileSystem.createDirectories(parentPath)

		if (fileSystem.exists(path)) {
			Napier.e("saveDraft failed: Draft file already exists: $path")
			return null
		}

		fileSystem.writeAtomically(path, commit = { replace ->
			if (fileSystem.exists(path)) throw IOException("Draft file already exists: $path")
			replace()
		}) {
			writeUtf8(content)
		}

		Napier.i { "Draft Saved: $path" }
		return draftDef
	}

	/** Overwrites an existing draft's text. Returns false when the draft has no file, or loses it mid-write. */
	fun updateDraftContent(draftDef: DraftDef, content: String): Boolean {
		val path = getDraftPath(draftDef).toOkioPath()
		val draftsRoot = getSceneDraftsDirectory(draftDef.sceneId).toOkioPath()
		if (!path.isWithin(draftsRoot)) {
			error("Refusing to write draft outside its drafts directory: $path")
		}
		if (!fileSystem.exists(path)) return false

		var stored = false
		fileSystem.writeAtomically(path, commit = { replace ->
			if (fileSystem.exists(path)) {
				replace()
				stored = true
			}
		}) {
			writeUtf8(content)
		}
		return stored
	}

	suspend fun reIdDraft(oldId: Int, newId: Int) {
		val draftDef = getDraftDef(oldId) ?: error("Draft not found: $oldId")
		val oldPath = getDraftPath(draftDef).toOkioPath()
		val newPath = getDraftPath(draftDef.copy(id = newId)).toOkioPath()

		fileSystem.atomicMove(oldPath, newPath)
	}

	/**
	 * Moves each draft straight to its new directory and name: one that stops partway leaves every draft
	 * where it can be found, and running it again moves the rest.
	 */
	suspend fun reIdScene(oldId: Int, newId: Int) {
		val draftsDir = getSceneDraftsDirectory(oldId).toOkioPath()
		// Scenes with no drafts have no directory to move
		if (!fileSystem.exists(draftsDir)) return
		val newDraftsDir = getSceneDraftsDirectory(newId).toOkioPath()

		fileSystem.createDirectories(newDraftsDir)
		fileSystem.list(draftsDir).forEach { path: Path ->
			val newName = parseDraftFileName(path.name)?.let { getFilename(it.copy(sceneId = newId)) } ?: path.name
			fileSystem.atomicMove(path, newDraftsDir / newName)
		}
		fileSystem.delete(draftsDir)
	}

	fun getDraftsDirectory(): HPath = getDraftsDirectory(projectDef, fileSystem)

	private fun getSceneDraftsDirectory(sceneId: Int): HPath {
		val draftsDir = getDraftsDirectory().toOkioPath()
		val sceneDrafts = draftsDir / sceneId.toString()
		return sceneDrafts.toHPath()
	}

	companion object {
		const val DRAFTS_DIR = ".drafts"

		fun getDraftsDirectory(projectDef: ProjectDef, fileSystem: FileSystem): HPath {
			val sceneDir = SceneDatasource.getSceneDirectory(projectDef, fileSystem).toOkioPath()

			val path: Path = sceneDir / DRAFTS_DIR
			fileSystem.createDirectories(path)
			return path.toHPath()
		}

		fun getFilename(draftDef: DraftDef): String {
			val name = ProjectsRepository.encodeForFilename(draftDef.draftName)
			return "${draftDef.sceneId}~${draftDef.id}~$name~${draftDef.draftTimestamp.epochSeconds}.md"
		}

		// Draft format: sceneId~draftId~name~timestamp.md. The name group accepts any char except
		// path separators and the delimiter; encoded lookalikes pass through naturally.
		val DRAFT_FILENAME_PATTERN = Regex("""(\d+)~(\d+)~([^~/\\]+)~(\d+)\.md""")

		/**
		 * Draft names are stored wrapped as `sceneId~draftId~name~timestamp`, so they never land
		 * on disk as a bare basename; only the character rules apply. Validates the trimmed name
		 * because that is what [DraftDef] stores.
		 */
		fun validDraftName(name: String): Boolean =
			ProjectNameValidator.validate(name.trim(), usedAsRawFilename = false, limitEncodedBytes = true) ==
				ProjectNameValidationResult.VALID

		// The shortest file name limit among ext4, APFS and NTFS, in UTF-8 bytes.
		private const val MAX_FILENAME_BYTES = 255

		/**
		 * Whether a file can hold [draftDef]'s name, input limits aside: its file name must read back
		 * as this draft and be one file systems accept.
		 */
		fun canWriteDraftName(draftDef: DraftDef): Boolean {
			val filename = getFilename(draftDef)
			return draftDef.draftName.none { it.isISOControl() } &&
				DRAFT_FILENAME_PATTERN.matches(filename) &&
				filename.encodeToByteArray().size <= MAX_FILENAME_BYTES
		}

		fun validDraftFileName(filename: String): Boolean = DRAFT_FILENAME_PATTERN.matches(filename)

		fun parseDraftFileName(filename: String): DraftDef? {
			val matches = DRAFT_FILENAME_PATTERN.matchEntire(filename)
			return if (matches != null) {
				val sceneId = matches.groups[1]?.value?.toInt()
				val draftId = matches.groups[2]?.value?.toInt()
				val draftName = matches.groups[3]?.value
					?.let { ProjectsRepository.decodeFromFilename(it) }
				val draftTimestamp = matches.groups[4]?.value?.toLong()

				if (draftId == null) error("Failed to parsed draft ID from draft file name")
				if (sceneId == null) error("Failed to parsed Scene ID from draft file name")
				if (draftTimestamp == null) error("Failed to parsed draft sequence from draft file name")
				if (draftName == null) error("Failed to parsed draft name from draft file name")

				val draftCreatedAt = Instant.fromEpochSeconds(draftTimestamp, 0)

				DraftDef(
					id = draftId,
					sceneId = sceneId,
					draftTimestamp = draftCreatedAt,
					draftName = draftName
				)
			} else {
				null
			}
		}
	}
}