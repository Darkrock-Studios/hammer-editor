package com.darkrockstudios.apps.hammer.common.data.projectdata

import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData
import com.darkrockstudios.apps.hammer.base.http.synchronizer.ProjectDataHasher
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.ProjectScoped
import com.darkrockstudios.apps.hammer.common.data.projectInject
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournalDatasource
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ProjectDataRepository(
	private val datasource: ProjectDataDatasource,
	val projectDef: ProjectDef,
) : ProjectScoped {

	override val projectScope = ProjectDefScope(projectDef)

	// Lazy to avoid eager construction of the sync journal for projects that never sync.
	private val syncJournalDatasource: SyncJournalDatasource by projectInject()

	private val mutex = Mutex()
	private val _state = MutableStateFlow<StoredProjectData?>(null)
	val state: StateFlow<StoredProjectData?> = _state.asStateFlow()

	suspend fun load(): StoredProjectData = mutex.withLock {
		val cached = _state.value
		if (cached != null) return@withLock cached
		val loaded = datasource.load()
		_state.value = loaded
		loaded
	}

	/** Persist a user edit. Does not touch the hashes of what was last synced. */
	suspend fun updateData(transform: (ProjectData) -> ProjectData) = mutex.withLock {
		val current = _state.value ?: datasource.load()
		val nextData = transform(current.data)
		if (nextData == current.data) return@withLock
		val next = current.copy(data = nextData)
		datasource.save(next)
		_state.value = next
		// Project data is part of the project-wide hash; invalidate so the probe re-syncs it.
		syncJournalDatasource.invalidateProjectHash()
	}

	/**
	 * Sync-only: drop the hashes of what was last synced, keeping [ProjectData] intact, for when the
	 * project starts pointing at a different server project. Goes through the same lock as every
	 * other write so a concurrent [updateData] can't persist the stale baseline back out of the
	 * cache. Never creates the file: no baseline recorded means nothing to clear.
	 */
	suspend fun clearSyncBaseline() = mutex.withLock {
		val current = _state.value ?: datasource.load()
		if (current.lastSyncedHash == null) return@withLock
		val next = current.copy(lastSyncedHash = null, lastSyncedSettingsHash = null)
		datasource.save(next)
		_state.value = next
	}

	/**
	 * Sync-only: install [data] as the state agreed with the server under [lastSyncedHash], e.g.
	 * after a successful upload or a fast-forward. Edits made since the sync read [snapshot]
	 * are re-applied on top, so they stay pending for the next sync instead of being lost.
	 */
	suspend fun updateFromSync(
		data: ProjectData,
		lastSyncedHash: String,
		snapshot: ProjectData,
	) = mutex.withLock {
		val current = _state.value ?: datasource.load()
		val merged = if (current.data == snapshot) data else reapplyLocalEdits(snapshot, current.data, data)
		val next = StoredProjectData(
			data = merged,
			lastSyncedHash = lastSyncedHash,
			lastSyncedSettingsHash = ProjectDataHasher.hashSettings(data),
		)
		if (current == next) return@withLock
		datasource.save(next)
		_state.value = next
	}
}
