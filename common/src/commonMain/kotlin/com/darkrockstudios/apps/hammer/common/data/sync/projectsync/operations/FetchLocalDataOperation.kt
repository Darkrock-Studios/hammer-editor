package com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations

import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ClientEntityState
import com.darkrockstudios.apps.hammer.common.data.CResult
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.*
import com.darkrockstudios.apps.hammer.common.util.StrRes
import com.darkrockstudios.apps.hammer.sync_log_client_data_computed
import io.github.aakira.napier.Napier

class FetchLocalDataOperation(
	projectDef: ProjectDef,
	private val entitySynchronizers: EntitySynchronizers,
	private val syncJournal: SyncJournal,
	private val strRes: StrRes,
) : SyncOperation(projectDef) {

	// Must-not-crash operation boundary; failure wrapped into the returned CResult.
	@Suppress("TooGenericExceptionCaught")
	override suspend fun execute(
		state: SyncOperationState,
		onProgress: suspend (Float, SyncLogMessage?) -> Unit,
		onLog: OnSyncLog,
		onConflict: EntityConflictHandler<ApiProjectEntity>,
		onComplete: suspend (success: Boolean) -> Unit
	): CResult<SyncOperationState> {
		return try {
			state as InitialSyncOperationState

			syncJournal.recordUntrackedIds()
			val loadedSyncData = syncJournal.loadSyncData()
			val entityState = if (state.onlyNew) {
				null
			} else {
				getEntityState(loadedSyncData)
			}
			entityState?.let { warnOfDeletedIds(loadedSyncData, it) }

			// Give every entity a conflict baseline before an upload reads one: a missing baseline
			// uploads as null, which the server lets overwrite a concurrent edit unchecked. An
			// empty syncedHashes map (an upgraded client) leaves entities exposed until backfilled.
			val clientSyncData = if (entityState != null) {
				val verified = if (loadedSyncData.verifyAllEntities) {
					markAllForVerification(loadedSyncData, entityState)
				} else {
					loadedSyncData
				}
				val backfilled = backfillSyncedHashes(verified, entityState)
				val journaled = if (backfilled !== loadedSyncData) {
					// Only what was added: the journal may have changed since it was loaded.
					val addedDirty = backfilled.dirty - loadedSyncData.dirty.toSet()
					val addedHashes = backfilled.syncedHashes - loadedSyncData.syncedHashes.keys
					syncJournal.update { current ->
						val dirtyIds = current.dirty.mapTo(HashSet()) { it.id }
						current.copy(
							dirty = current.dirty + addedDirty.filter { it.id !in dirtyIds },
							syncedHashes = addedHashes + current.syncedHashes,
						)
					}
				} else {
					syncJournal.loadSyncData()
				}
				// An edit saved while the entities were hashed is uploaded by this sync, not downloaded over.
				backfilled.copy(dirty = journaled.dirty)
			} else {
				loadedSyncData
			}

			val fetchLocalDataState = FetchLocalDataState.fromSyncOperationState(
				state,
				clientSyncData,
				entityState,
			)

			onProgress(
				0.05f,
				syncLogI(strRes.get(Res.string.sync_log_client_data_computed), projectDef)
			)

			CResult.success(fetchLocalDataState)
		} catch (e: Exception) {
			CResult.failure(SyncOperationException(cause = e))
		}
	}

	/** Such an entity isn't synced. A file sync tool putting a deleted file back is one way to get one. */
	private fun warnOfDeletedIds(syncData: ProjectSynchronizationData, entityState: ClientEntityState) {
		val ids = entityState.entities.map { it.id }.filter { it in syncData.deletedIds }
		if (ids.isNotEmpty()) Napier.w("Not syncing local entities recorded as deleted: $ids")
	}

	private suspend fun getEntityState(clientSyncData: ProjectSynchronizationData): ClientEntityState {

		val entities = entitySynchronizers.synchronizers.values.flatMap { syncher ->
			syncher.hashEntities(clientSyncData.newIds)
		}.toSet()

		return ClientEntityState(entities)
	}

	/**
	 * Every local entity becomes dirty, so the transfer uploads it instead of taking the server's
	 * copy, and gets a baseline, so the server conflict-checks that upload. The baseline is the
	 * server-confirmed hash when the journal has one, else the dirty entry's frozen one, else the
	 * local hash, which conflicts whenever the server holds anything other than the restored copy. An
	 * entity whose hash already matches the server's is left out of the transfer and its dirty
	 * entry is dropped at finalize. New ids are not in [entityState]; they upload as new anyway.
	 *
	 * The flag stays set until [FinalizeSyncOperation] completes the sync, so an id adopted during
	 * the sync keeps these baselines (see [clearProjectSyncBaseline]).
	 */
	private fun markAllForVerification(
		syncData: ProjectSynchronizationData,
		entityState: ClientEntityState,
	): ProjectSynchronizationData {
		val dirtyById = syncData.dirty.associateBy { it.id }
		val addedDirty = mutableListOf<EntityOriginalState>()
		val addedBaselines = HashMap<Int, String>()
		for (entity in entityState.entities) {
			val baseline = syncData.syncedHashes[entity.id]
				?: dirtyById[entity.id]?.originalHash
				?: entity.hash
			if (!syncData.syncedHashes.containsKey(entity.id)) addedBaselines[entity.id] = baseline
			if (entity.id !in dirtyById) addedDirty += EntityOriginalState(entity.id, baseline)
		}
		return syncData.copy(
			dirty = syncData.dirty + addedDirty,
			syncedHashes = syncData.syncedHashes + addedBaselines,
		)
	}

	private fun backfillSyncedHashes(
		syncData: ProjectSynchronizationData,
		entityState: ClientEntityState,
	): ProjectSynchronizationData {
		val dirtyById = syncData.dirty.associateBy { it.id }
		val additions = HashMap<Int, String>()
		for (entity in entityState.entities) {
			if (syncData.syncedHashes.containsKey(entity.id)) continue
			val baseline = if (entity.id in dirtyById) {
				// A dirty entity's local hash is the edited content; its baseline is the frozen
				// pre-edit hash from the dirty entry (null when unrecoverable).
				dirtyById.getValue(entity.id).originalHash
			} else {
				// An in-sync entity's local hash equals the server's, so it is a valid baseline.
				entity.hash
			}
			if (baseline != null) additions[entity.id] = baseline
		}
		return if (additions.isEmpty()) {
			syncData
		} else {
			syncData.copy(syncedHashes = syncData.syncedHashes + additions)
		}
	}
}

open class SyncOperationException(message: String? = null, cause: Throwable? = null) : Exception(message, cause)