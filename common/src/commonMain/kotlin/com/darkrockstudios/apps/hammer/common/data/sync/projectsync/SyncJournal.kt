package com.darkrockstudios.apps.hammer.common.data.sync.projectsync

import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.projectbackup.RestoredBoards
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.dependencyinjection.injectIoDispatcher
import com.darkrockstudios.apps.hammer.common.util.NetworkConnectivity
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import kotlin.math.max
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/**
 * A project's record of what has changed locally since the server last agreed with it: dirty
 * entities, newly claimed IDs, deleted IDs, and the hashes the server last confirmed. It holds no
 * state in memory; every call reads and rewrites `sync.json` through [SyncJournalDatasource],
 * rebuilding the file from the entities on disk when it is missing or corrupt.
 */
class SyncJournal(
	private val projectDef: ProjectDef,
	private val globalSettingsStore: GlobalSettingsStore,
	private val networkConnectivity: NetworkConnectivity,
	private val datasource: SyncJournalDatasource,
) : KoinComponent {
	private val ioDispatcher by injectIoDispatcher()

	private val idDatasources = IdAllocator.getIdSources(ProjectDefScope(projectDef))

	suspend fun needsSync(): Boolean {
		loadSyncData().apply {
			return dirty.isNotEmpty() || newIds.isNotEmpty() || verifyAllEntities ||
				bagChangedAt != null || restoredBoards != null
		}
	}

	suspend fun deletedIds(): Set<Int> {
		return datasource.loadSyncDataOrNull()?.deletedIds ?: emptySet()
	}

	suspend fun restoredBoards(): RestoredBoards? = datasource.loadSyncDataOrNull()?.restoredBoards

	suspend fun shouldAutoSync(): Boolean = globalSettingsStore.hasServer &&
		globalSettingsStore.globalSettings.automaticSyncing &&
		networkConnectivity.hasActiveConnection() &&
		needsSync()

	suspend fun isEntityDirty(id: Int): Boolean {
		val syncData = loadSyncData()
		return syncData.dirty.any { it.id == id }
	}

	/**
	 * Flags an entity as changed since the last sync. The conflict baseline is the hash the server
	 * last confirmed ([ProjectSynchronizationData.syncedHashes]), not a hash re-derived from the
	 * current (already-edited) local state — re-deriving it would let `lastEdited` taint the baseline.
	 */
	suspend fun markEntityAsDirty(id: Int) {
		if (recordsChanges().not()) return

		updateInvalidatingProjectHash { syncData ->
			if (syncData.dirty.any { it.id == id }) return@updateInvalidatingProjectHash null

			val baseline = syncData.syncedHashes[id]
			syncData.copy(dirty = syncData.dirty + EntityOriginalState(id, baseline))
		}
	}

	/** Records that some property bag changed. Each change gets a later time than the last, whatever the clock says. */
	suspend fun recordBagChange() {
		if (recordsChanges().not()) return

		val now = Clock.System.now()
		updateInvalidatingProjectHash { syncData ->
			val changedAt = syncData.bagChangedAt?.let { maxOf(now, it + 1.milliseconds) } ?: now
			syncData.copy(bagChangedAt = changedAt)
		}
	}

	/**
	 * Records the hash the server now holds for an entity, captured at the moment of a successful
	 * transfer (the exact bytes uploaded or downloaded). This is the only place the conflict
	 * baseline is ever set.
	 */
	suspend fun recordSyncedHash(id: Int, hash: String) {
		if (recordsChanges().not()) return

		update { syncData -> syncData.copy(syncedHashes = syncData.syncedHashes + (id to hash)) }
	}

	/** Drops the baselines of entities about to be re-IDed, which no longer describe what has their ids. */
	suspend fun forgetSyncedHashes(ids: Set<Int>) {
		if (recordsChanges().not()) return

		update { syncData -> syncData.copy(syncedHashes = syncData.syncedHashes - ids) }
	}

	suspend fun recordNewId(claimedId: Int) {
		if (recordsChanges().not()) return

		updateInvalidatingProjectHash(atLeastLastId = claimedId - 1) { syncData ->
			// An id can be claimed again if the app stopped before its entity was saved.
			if (claimedId in syncData.newIds) return@updateInvalidatingProjectHash null
			syncData.copy(newIds = syncData.newIds + claimedId)
		}
	}

	suspend fun pendingReIds(): List<PendingReId> = datasource.loadSyncDataOrNull()?.pendingReIds.orEmpty()

	/** Records [reId] before anything moves, so that it can be finished if it is interrupted. */
	suspend fun beginReId(reId: PendingReId) {
		if (recordsChanges().not()) return

		updateInvalidatingProjectHash { syncData -> syncData.copy(pendingReIds = syncData.pendingReIds + reId) }
	}

	/** Drops the pending [reId] without moving any record. */
	suspend fun abandonReId(reId: PendingReId) {
		if (recordsChanges().not()) return

		update { syncData -> syncData.copy(pendingReIds = syncData.pendingReIds - reId) }
	}

	/**
	 * Moves the record of new entity [oldId] to [newId], which [recordNewId] has already claimed, and
	 * ends its pending re-ID.
	 */
	suspend fun recordReId(oldId: Int, newId: Int) {
		if (recordsChanges().not()) return

		updateInvalidatingProjectHash { syncData ->
			syncData.copy(
				newIds = syncData.newIds - oldId,
				// An entity edited after an interrupted re-ID moved it is already marked under its new id.
				dirty = syncData.dirty.map { if (it.id == oldId) it.copy(id = newId) else it }.distinctBy { it.id },
				pendingReIds = syncData.pendingReIds.filterNot { it.oldId == oldId && it.newId == newId },
			)
		}
	}

	suspend fun recordIdDeletion(deletedId: Int) {
		if (recordsChanges().not()) return

		updateInvalidatingProjectHash(atLeastLastId = deletedId) { syncData ->
			if (syncData.newIds.contains(deletedId)) {
				// Drop the claim so it can't become a phantom newId. A synced hash means a sync that didn't
				// finish uploaded it: the hash stays so the delete can check the server's copy is still it.
				val withoutClaim = syncData.copy(newIds = syncData.newIds - deletedId)
				if (deletedId in syncData.syncedHashes) {
					withoutClaim.copy(deletedIds = withoutClaim.deletedIds + deletedId)
				} else {
					withoutClaim
				}
			} else {
				syncData.copy(
					syncedHashes = syncData.syncedHashes - deletedId,
					deletedIds = syncData.deletedIds + deletedId,
				)
			}
		}
	}

	/** Drops the recorded deletion of [id], and its synced hash: the server's copy is another device's entity. */
	suspend fun forgetDeletion(id: Int) {
		if (recordsChanges().not()) return

		update { syncData ->
			syncData.copy(deletedIds = syncData.deletedIds - id, syncedHashes = syncData.syncedHashes - id)
		}
	}

	/**
	 * Single chokepoint for content mutations: applies [change] with the cached project-wide hashes
	 * cleared in the same write. This keeps the invariant "cached hash present ⟹ no pending local
	 * work" airtight (see SYNCING-PROTOCOL.md) so a new mutation path can't silently leave the probe
	 * able to skip a project that actually changed. Sync-internal writes that must preserve the cache
	 * (e.g. [recordSyncedHash], FinalizeSync) use [update] or [datasource] instead. A null from
	 * [change] leaves the journal, cached hash included, as it is.
	 */
	private suspend fun updateInvalidatingProjectHash(
		atLeastLastId: Int = 0,
		change: (ProjectSynchronizationData) -> ProjectSynchronizationData?,
	) {
		update(atLeastLastId) { syncData -> change(syncData)?.withoutCachedHashes() ?: syncData }
	}

	/**
	 * Applies [change] to the journal under the journal's lock, so no other change can land between
	 * its read and its write, and returns the journal as stored. [change] must not wait on anything.
	 * A missing or corrupt journal is rebuilt first.
	 */
	suspend fun update(change: (ProjectSynchronizationData) -> ProjectSynchronizationData): ProjectSynchronizationData =
		update(atLeastLastId = 0, change)

	/**
	 * [atLeastLastId] is an ID the caller knows has been claimed. The entities on disk can't
	 * show it when the newest entity has already been deleted.
	 */
	private suspend fun update(
		atLeastLastId: Int,
		change: (ProjectSynchronizationData) -> ProjectSynchronizationData,
	): ProjectSynchronizationData =
		datasource.update { current -> current?.let(change) }
			?: storeIfMissing(buildSyncData(atLeastLastId), change)

	/**
	 * Whether local changes are journaled. A project that has synced keeps recording while signed out:
	 * a sync after signing back in would otherwise take its new entities for ones the server knows.
	 */
	fun recordsChanges(): Boolean = globalSettingsStore.hasServer || datasource.syncDataExists()

	/**
	 * Records as new the entities above the journal's last id that it has no record of. Versions that
	 * journaled nothing while signed out left these behind.
	 */
	suspend fun recordUntrackedIds() {
		if (datasource.syncDataExists().not()) return
		val entityIds = withContext(ioDispatcher) { IdAllocator.findEntityIds(projectDef, idDatasources) }

		datasource.update { current ->
			// The empty journal of a restore that had none knows no last id.
			if (current == null || (current.verifyAllEntities && current.lastId == 0)) return@update null
			val known = current.newIds + current.syncedHashes.keys
			val untracked = entityIds.ids.filter { it > current.lastId } - known.toSet()
			if (untracked.isEmpty()) return@update null
			current.copy(newIds = current.newIds + untracked.sorted()).withoutCachedHashes()
		}
	}

	suspend fun createSyncData(): Boolean {
		if (datasource.syncDataExists()) return false

		val rebuilt = buildSyncData(atLeastLastId = 0)
		var created = false
		datasource.update { current ->
			current ?: rebuilt.also { created = true }
		}
		return created
	}

	suspend fun loadSyncData(): ProjectSynchronizationData =
		datasource.loadSyncDataOrNull() ?: storeIfMissing(buildSyncData(atLeastLastId = 0)) { it }

	/**
	 * Stores [rebuilt] with [change] applied, unless another caller stored a journal while it was
	 * being built: [change] then applies to that one. Rebuilding scans every entity's storage, so it
	 * can't run under the journal's lock.
	 */
	private fun storeIfMissing(
		rebuilt: ProjectSynchronizationData,
		change: (ProjectSynchronizationData) -> ProjectSynchronizationData,
	): ProjectSynchronizationData =
		checkNotNull(datasource.update { current -> change(current ?: rebuilt) })

	/**
	 * A rebuilt journal infers no deletions from id gaps: on a partial copy every gap would be
	 * deleted on the server. A gap the server still holds downloads again instead.
	 */
	private suspend fun buildSyncData(atLeastLastId: Int): ProjectSynchronizationData {
		// Scans every entity's storage, and callers include the UI's close check
		val entityIds = withContext(ioDispatcher) { IdAllocator.findEntityIds(projectDef, idDatasources) }
		val lastId = max(entityIds.ids.maxOrNull() ?: 0, atLeastLastId)

		return ProjectSynchronizationData(
			lastId = lastId,
			newIds = emptyList(),
			lastSync = Instant.DISTANT_PAST,
			dirty = emptyList(),
			deletedIds = emptySet(),
			// A rebuilt journal is a guess: it marks nothing dirty, so the next sync checks everything.
			// With nothing on disk there is no guess, and what the first sync downloads is confirmed.
			verifyAllEntities = lastId > 0 || !entityIds.complete,
		)
	}

	fun saveSyncData(syncData: ProjectSynchronizationData) = datasource.saveSyncData(syncData)

	/** Drops what one specific server confirmed, keeping local work it hasn't seen. */
	fun clearSyncBaseline() = datasource.clearSyncBaseline()
}