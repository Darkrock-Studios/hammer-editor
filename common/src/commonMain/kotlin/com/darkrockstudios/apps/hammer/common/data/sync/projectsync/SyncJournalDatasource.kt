package com.darkrockstudios.apps.hammer.common.data.sync.projectsync

import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.IOException
import okio.Path
import kotlin.random.Random
import kotlin.time.Instant

// Windows cannot replace or delete a file another handle has open. Shared by every journal, since
// instances and the scope-less helpers can reach the same path; held only around blocking file IO.
private val journalFileLock = reentrantLock()

/**
 * Reads and writes a project's `sync.json`, the file behind [SyncJournal]. It never creates the
 * file on its own: a missing or corrupt journal reads as null and [SyncJournal] rebuilds it.
 */
class SyncJournalDatasource(
	private val projectDef: ProjectDef,
	private val fileSystem: FileSystem,
	private val json: Json,
) {
	// Corrupt sync data recovers by being rebuilt; not an error to surface.
	@Suppress("SwallowedException")
	suspend fun loadSyncDataOrNull(): ProjectSynchronizationData? {
		val path = getSyncDataPath()
		return journalFileLock.withLock {
			if (!fileSystem.exists(path)) return null
			fileSystem.read(path) {
				try {
					json.decodeFromString(readUtf8())
				} catch (e: SerializationException) {
					null
				}
			}
		}
	}

	private fun getSyncDataPath(): Path = projectDef.path.toOkioPath() / SYNC_FILE_NAME

	fun saveSyncData(data: ProjectSynchronizationData) {
		val text = json.encodeToString(data)
		journalFileLock.withLock { writeSyncJournal(getSyncDataPath(), fileSystem, text) }
	}

	/**
	 * Clears the cached project-wide hash so the next pre-sync probe can't skip a project whose
	 * content just changed. No-op when sync data doesn't exist yet or the hash is already cleared,
	 * so it never creates a journal for a not-yet-synchronized project.
	 */
	suspend fun invalidateProjectHash() {
		val current = loadSyncDataOrNull() ?: return
		if (current.cachedProjectHash == null) return
		saveSyncData(current.copy(cachedProjectHash = null))
	}

	/** See [clearProjectSyncBaseline]. */
	fun clearSyncBaseline() = clearProjectSyncBaseline(projectDef, fileSystem, json)

	fun syncDataExists(): Boolean {
		val path = getSyncDataPath()
		return fileSystem.exists(path)
	}

	companion object {
		const val SYNC_FILE_NAME = "sync.json"
	}
}

/**
 * A project's `sync.json` read without a project scope, for callers that run before one exists (data
 * migrations) or must not open one (the account sync's probe). Null when the journal is missing or
 * cannot be decoded.
 */
// Corrupt sync data recovers by being rebuilt; not an error to surface.
@Suppress("SwallowedException")
fun readProjectSyncData(projectDef: ProjectDef, fileSystem: FileSystem, json: Json): ProjectSynchronizationData? {
	val path = projectDef.path.toOkioPath() / SyncJournalDatasource.SYNC_FILE_NAME
	return journalFileLock.withLock {
		if (!fileSystem.exists(path)) return null
		try {
			fileSystem.read(path) { json.decodeFromString<ProjectSynchronizationData>(readUtf8()) }
		} catch (e: SerializationException) {
			null
		}
	}
}

/** Writes [data] as a project's `sync.json` without a project scope. See [readProjectSyncData]. */
fun writeProjectSyncData(
	projectDef: ProjectDef,
	fileSystem: FileSystem,
	json: Json,
	data: ProjectSynchronizationData,
) {
	val path = projectDef.path.toOkioPath() / SyncJournalDatasource.SYNC_FILE_NAME
	val text = json.encodeToString(data)
	journalFileLock.withLock { writeSyncJournal(path, fileSystem, text) }
}

/**
 * Writes a journal through a sibling temp file moved over it, so a write cut short leaves the
 * previous journal intact: a corrupt one would be rebuilt as a guess.
 */
internal fun writeSyncJournal(path: Path, fileSystem: FileSystem, text: String) {
	// Unique, so overlapping writers never move each other's half-written file into place.
	val staging = path.parent!! / ".${path.name}.${Random.nextLong().toULong().toString(16)}.tmp"
	try {
		fileSystem.write(staging) { writeUtf8(text) }
		fileSystem.atomicMove(staging, path)
	} catch (e: IOException) {
		try {
			fileSystem.delete(staging, mustExist = false)
		} catch (cleanup: IOException) {
			e.addSuppressed(cleanup)
		}
		throw e
	}
}

/**
 * Resets everything in the entity journal that records agreement with a *specific* server, for
 * scope-less callers moving a project to a different server project. Local pending work the new
 * server has never seen — [ProjectSynchronizationData.dirty], `newIds`, `deletedIds`, `lastId` —
 * is kept, so an unsynced edit or a tombstone can't be lost by the move. Dirty entries keep their
 * id but drop [EntityOriginalState.originalHash]: a baseline the old server confirmed would forge
 * a phantom conflict against the new one, while a null baseline uploads unconditionally.
 *
 * A journal flagged [ProjectSynchronizationData.verifyAllEntities] keeps its confirmed hashes and
 * dirty baselines. There they serve only as conflict baselines for the full verification pass, never
 * to skip an upload, so one from an unrelated project either mismatches, which conflicts, or matches,
 * which means identical content; dropping them would turn every pending local edit into a conflict.
 *
 * No-op when the journal doesn't exist. A corrupt journal is deleted so [SyncJournal] rebuilds
 * it from local state.
 */
// Corrupt sync data recovers by deleting it; not an error to surface.
@Suppress("SwallowedException")
fun clearProjectSyncBaseline(projectDef: ProjectDef, fileSystem: FileSystem, json: Json) {
	val path = projectDef.path.toOkioPath() / SyncJournalDatasource.SYNC_FILE_NAME
	val current = journalFileLock.withLock {
		if (!fileSystem.exists(path)) return
		try {
			fileSystem.read(path) { json.decodeFromString<ProjectSynchronizationData>(readUtf8()) }
		} catch (e: SerializationException) {
			fileSystem.delete(path)
			return
		}
	}

	val keepBaselines = current.verifyAllEntities
	val cleared = current.copy(
		currentSyncId = null,
		lastSync = Instant.DISTANT_PAST,
		dirty = if (keepBaselines) current.dirty else current.dirty.map { it.copy(originalHash = null) },
		syncedHashes = if (keepBaselines) current.syncedHashes else emptyMap(),
		cachedProjectHash = null,
		hashAlgoVersion = 0,
	)
	if (cleared == current) return

	val text = json.encodeToString(cleared)
	journalFileLock.withLock { writeSyncJournal(path, fileSystem, text) }
}

/**
 * Flags a project just restored from a backup for a full conflict check on its next sync (see
 * [ProjectSynchronizationData.verifyAllEntities]). The confirmed hashes and dirty baselines are
 * kept: they are what makes the server raise a conflict when it changed since the backup, whereas
 * a null baseline would let the restored copy overwrite it unchecked. The cached project hash is
 * dropped so the pre-sync probe cannot skip the project.
 *
 * A missing or corrupt journal is left for the next sync to rebuild, unless [serverKnowsProject]:
 * a rebuilt journal lists every entity as clean, so the server's copy of each would silently replace
 * the restored one. An empty flagged journal is written instead, baselining every entity on its
 * local hash.
 */
// Corrupt sync data recovers by deleting it; not an error to surface.
@Suppress("SwallowedException")
fun markProjectRestored(
	projectDef: ProjectDef,
	fileSystem: FileSystem,
	json: Json,
	serverKnowsProject: Boolean,
) {
	val path = projectDef.path.toOkioPath() / SyncJournalDatasource.SYNC_FILE_NAME

	val existing = journalFileLock.withLock {
		if (fileSystem.exists(path)) {
			try {
				fileSystem.read(path) { json.decodeFromString<ProjectSynchronizationData>(readUtf8()) }
			} catch (e: SerializationException) {
				fileSystem.delete(path)
				null
			}
		} else {
			null
		}
	}
	val current = existing
		?: if (serverKnowsProject) {
			ProjectSynchronizationData(
				lastId = 0,
				newIds = emptyList(),
				lastSync = Instant.DISTANT_PAST,
				dirty = emptyList(),
				deletedIds = emptySet(),
			)
		} else {
			return
		}

	val marked = current.copy(
		currentSyncId = null,
		cachedProjectHash = null,
		verifyAllEntities = true,
	)
	if (marked == existing) return

	val text = json.encodeToString(marked)
	journalFileLock.withLock { writeSyncJournal(path, fileSystem, text) }
}

/**
 * The entities a project has written but not yet had accepted by the server: new ones plus changed
 * ones. Read without a project scope, because callers that only need the number must not pay for
 * opening the whole project.
 *
 * A project with no journal has never synced and so has nothing outstanding. A journal that cannot
 * be read throws rather than reporting zero: callers use this to decide whether local writing is
 * safe to discard, and an unreadable journal is not evidence that it is.
 */
fun loadPendingEntityCount(projectDef: ProjectDef, fileSystem: FileSystem, json: Json): Int {
	val path = projectDef.path.toOkioPath() / SyncJournalDatasource.SYNC_FILE_NAME
	val data = journalFileLock.withLock {
		if (!fileSystem.exists(path)) return 0
		fileSystem.read(path) { json.decodeFromString<ProjectSynchronizationData>(readUtf8()) }
	}
	return (data.dirty.map { it.id }.toSet() + data.newIds).size
}
