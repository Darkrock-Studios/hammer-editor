package com.darkrockstudios.apps.hammer.common.data.sync.accountsync

import com.darkrockstudios.apps.hammer.base.http.readJson
import com.darkrockstudios.apps.hammer.common.data.ProjectsDirectory
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectsSynchronizationData
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.writeSyncJournal
import com.darkrockstudios.apps.hammer.common.dependencyinjection.injectIoDispatcher
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import io.github.aakira.napier.Napier
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okio.FileSystem
import org.koin.core.component.KoinComponent

/** Reads and writes the account sync file, `sync.json` in the projects directory. */
class AccountSyncDatasource(
	private val fileSystem: FileSystem,
	private val json: Json,
	private val projectsDirectory: ProjectsDirectory,
) : KoinComponent {
	private val ioDispatcher by injectIoDispatcher()

	// The project list writes here outside the account sync lock.
	private val updateLock = Mutex()

	// Windows cannot replace or delete a file while another handle has it open.
	private val fileLock = Mutex()

	fun getSyncDataPath(): HPath = (projectsDirectory.current().toOkioPath() / SYNC_FILE_NAME).toHPath()

	/** A missing or corrupt file reads as empty and is left for the next save to replace. */
	suspend fun load(): ProjectsSynchronizationData = withContext(ioDispatcher) {
		val path = getSyncDataPath().toOkioPath()
		val loaded = fileLock.withLock {
			if (fileSystem.exists(path)) {
				try {
					fileSystem.readJson<ProjectsSynchronizationData>(path, json)
				} catch (e: IllegalArgumentException) {
					Napier.w("Corrupt account sync.json; starting fresh (${e.message})")
					null
				}
			} else {
				null
			}
		}
		loaded ?: ProjectsSynchronizationData()
	}

	suspend fun save(data: ProjectsSynchronizationData): Unit = withContext(ioDispatcher) {
		fileLock.withLock { writeFile(data) }
	}

	suspend fun update(
		action: (ProjectsSynchronizationData) -> ProjectsSynchronizationData,
	): ProjectsSynchronizationData = updateLock.withLock {
		val updated = action(load())
		save(updated)
		updated
	}

	suspend fun delete(): Unit = withContext(ioDispatcher) {
		fileLock.withLock { fileSystem.delete(getSyncDataPath().toOkioPath(), mustExist = false) }
	}

	private fun writeFile(data: ProjectsSynchronizationData) {
		val path = getSyncDataPath().toOkioPath()
		path.parent?.let(fileSystem::createDirectories)
		writeSyncJournal(path, fileSystem, json.encodeToString(data))
	}

	companion object {
		const val SYNC_FILE_NAME = "sync.json"
	}
}
