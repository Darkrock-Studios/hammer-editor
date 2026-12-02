package com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations

import com.darkrockstudios.apps.hammer.*
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData
import com.darkrockstudios.apps.hammer.base.http.synchronizer.ProjectContentHasher
import com.darkrockstudios.apps.hammer.base.http.synchronizer.ProjectDataHasher
import com.darkrockstudios.apps.hammer.common.data.CResult
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.*
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import com.darkrockstudios.apps.hammer.common.util.StrRes
import io.github.aakira.napier.Napier
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlin.time.Clock

class FinalizeSyncOperation(
	projectDef: ProjectDef,
	private val entitySynchronizers: EntitySynchronizers,
	private val strRes: StrRes,
	private val clock: Clock,
	private val serverProjectApi: ServerProjectApi,
	private val globalSettingsStore: GlobalSettingsStore,
	private val syncJournalDatasource: SyncJournalDatasource,
	private val projectDataDatasource: ProjectDataDatasource,
	private val idAllocator: IdAllocator,
	private val syncStatisticsRefresher: SyncStatisticsRefresher,
) : SyncOperation(projectDef) {

	override suspend fun execute(
		state: SyncOperationState,
		onProgress: suspend (Float, SyncLogMessage?) -> Unit,
		onLog: OnSyncLog,
		onConflict: EntityConflictHandler<ApiProjectEntity>,
		onComplete: suspend (success: Boolean) -> Unit
	): CResult<SyncOperationState> {

		state as EntityTransferState

		var allSuccess = state.allSuccess

		finalizeSync()

		// Entity transfer may have pulled down ids above the allocator's snapshot (taken at sync
		// start). Re-derive it now so a create before the next sync can't reuse a downloaded id.
		idAllocator.findNextId()

		yield()

		onProgress(0.9f, syncLogI(strRes.get(Res.string.sync_log_finalized), projectDef))

		// A failed sync's session is ended, and the failure reported, by the synchronizer's failure handling.
		if (allSuccess) {
			Napier.d("All success! new maxId: ${state.maxId}")
			val newLastId = state.maxId
			val syncFinishedAt = clock.now()

			// The server closes the session before it answers, so the answer must reach the journal.
			val endSyncResult = withContext(NonCancellable) {
				serverProjectApi.endProjectSync(
					userId(),
					projectDef.id,
					state.serverSyncData.syncId,
					newLastId,
					syncFinishedAt,
				)
			}

			if (endSyncResult.isFailure) {
				Napier.e(strRes.get(Res.string.sync_log_failed), endSyncResult.exceptionOrNull())
				allSuccess = false
			} else {
				// The server has closed the session and recorded this sync: the journal must follow, even if cancelled.
				withContext(NonCancellable) {
					// After a full sync, any dirty entities left were not processed because the server felt
					// they didn't need to be. A lite sync never offered them, so they wait for the next sync.
					if (!state.onlyNew) state.collatedIds.dirtyEntities.clear()

					// Cache the project-wide hash of the now-reconciled local state so the next
					// app open can probe-skip this project if nothing changed. Computed from the
					// final state, not the pre-sync snapshot, since entity transfer may have changed it.
					// None while edits are pending: the probe treats a cached hash as a clean project.
					val projectHash = if (state.collatedIds.dirtyEntities.isEmpty()) computeProjectHash(state.onlyNew) else null
					val snapshot = state.clientSyncData
					syncJournalDatasource.update { current ->
						// Entities created or deleted locally while the sync ran wait for the next sync. The
						// sync's own records are in the snapshot's new ids or this sync's deletions.
						val createdSince = current?.newIds.orEmpty() - snapshot.newIds.toSet()
						val deletedSince = current?.deletedIds.orEmpty() - state.collatedIds.combinedDeletions
						snapshot.copy(
							currentSyncId = null,
							lastId = newLastId,
							lastSync = syncFinishedAt,
							// dirty comes from the in-memory state, which holds the id-conflict remapping.
							dirty = state.collatedIds.dirtyEntities,
							newIds = createdSince,
							deletedIds = state.collatedIds.combinedDeletions + deletedSince,
							// syncedHashes are written per entity during transfer, so the journal's are current.
							// Deleted ids are pruned (incl. server-driven deletions that bypass recordIdDeletion)
							// so stale baselines can't mis-fire if an id is reused.
							syncedHashes = current?.syncedHashes.orEmpty() - state.collatedIds.combinedDeletions,
							cachedProjectHash = projectHash.takeIf { createdSince.isEmpty() && deletedSince.isEmpty() },
							hashAlgoVersion = ProjectContentHasher.ALGO_VERSION,
							// A full sync has just verified every entity; a lite sync leaves that to the next.
							verifyAllEntities = state.onlyNew && snapshot.verifyAllEntities,
						)
					}
				}

				onLog(syncLogI(strRes.get(Res.string.sync_log_data_saved), projectDef))
			}
		}

		if (!allSuccess) return CResult.failure(SyncFailedException(strRes.get(Res.string.sync_log_data_save_failed)))

		// Recount once if the sync changed anything the statistics count, so the project list is current.
		syncStatisticsRefresher.refreshIfStale()

		onProgress(1f, null)

		yield()

		onComplete(true)
		return CResult.success(state)
	}

	private suspend fun finalizeSync() {
		entitySynchronizers.synchronizers.values.forEach { it.finalizeSync() }
	}

	private suspend fun computeProjectHash(onlyNew: Boolean): String? {
		val storedProjectData = projectDataDatasource.load()
		val projectDataHash = ProjectDataHasher.hash(storedProjectData.data)
		// A lite sync skips project data, so a local edit to it can still be pending.
		val projectDataBaseline = storedProjectData.lastSyncedHash ?: ProjectDataHasher.hash(ProjectData())
		if (onlyNew && projectDataHash != projectDataBaseline) return null
		val entityHashes = entitySynchronizers.synchronizers.values
			.flatMap { it.hashEntities(emptyList()) }
			.toSet()
		return ProjectContentHasher.hash(entityHashes, projectDataHash)
	}

	private suspend fun userId(): Long {
		return globalSettingsStore.serverSettingsUpdates.first()?.userId
			?: throw IllegalStateException("Server settings missing")
	}
}

class SyncFailedException(message: String) : Exception(message)