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
import kotlin.coroutines.cancellation.CancellationException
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
		var endSyncFailure: Throwable? = null

		finalizeSync()
		deleteEmptiedGroups(state, onLog)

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
				endSyncFailure = endSyncResult.exceptionOrNull()
				Napier.e(strRes.get(Res.string.sync_log_failed), endSyncFailure)
				allSuccess = false
			} else {
				// The server has closed the session and recorded this sync: the journal must follow, even if cancelled.
				withContext(NonCancellable) {
					val snapshot = state.clientSyncData
					val leftDirtyIds = state.collatedIds.dirtyEntities.mapTo(HashSet()) { it.id }
					val uploaded = snapshot.dirty.map { it.id }.filter { it !in leftDirtyIds }
					// What a full sync clears without visiting: the server held what it was hashed as at the start.
					val startHashes = state.entityState?.entities?.associate { it.id to it.hash }.orEmpty()
					val skipped = if (state.onlyNew) emptyMap() else startHashes.filterKeys { it in leftDirtyIds }

					// After a full sync, any dirty entities left were not processed because the server felt
					// they didn't need to be. A lite sync never offered them, so they wait for the next sync.
					if (!state.onlyNew) state.collatedIds.dirtyEntities.clear()

					// Cache the project-wide hashes of the now-reconciled local state so the next
					// app open can probe-skip this project if nothing changed. Computed from the
					// final state, not the pre-sync snapshot, since entity transfer may have changed it.
					// None while edits are pending: the probe treats a cached hash as a clean project.
					// The bags are hashed as they are here, even if the server lacks some of their entries or holds
					// more: the probe then finds a difference, and the next sync settles it.
					val projectHashes = if (state.collatedIds.dirtyEntities.isEmpty()) computeProjectHashes() else null
					val settledVerifyAll = state.onlyNew && snapshot.verifyAllEntities
					var markedSince = emptyList<Int>()
					var checkPending = false
					syncJournalDatasource.update { current ->
						// Entities created or deleted locally while the sync ran wait for the next sync. The
						// sync's own records are in the snapshot or this sync's deletions.
						val createdSince = current?.newIds.orEmpty() - snapshot.newIds.toSet()
						// Marks made while the sync ran are checked once this write has cleared them: storing
						// a download can mark the entity it stores.
						val snapshotDirtyIds = snapshot.dirty.mapTo(HashSet()) { it.id }
						val keptDirtyIds = state.collatedIds.dirtyEntities.mapTo(HashSet()) { it.id }
						markedSince = current?.dirty.orEmpty().map { it.id }
							.filter { it !in snapshotDirtyIds && it !in keptDirtyIds }
						val deletedSince = current?.deletedIds.orEmpty() - state.collatedIds.combinedDeletions
						val bagChangedAt = (current ?: snapshot).bagChangedAt
						// A lite sync compares no bags, and a change made while the sync ran may have missed it.
						val pendingBagChange = bagChangedAt.takeIf { state.onlyNew || it != snapshot.bagChangedAt }
						val hashesToCache = projectHashes.takeIf {
							createdSince.isEmpty() && deletedSince.isEmpty() && pendingBagChange == null
						}
						checkPending = uploaded.isNotEmpty() || skipped.isNotEmpty() || markedSince.isNotEmpty()
						snapshot.copy(
							currentSyncId = null,
							lastId = newLastId,
							lastSync = syncFinishedAt,
							dirty = state.collatedIds.dirtyEntities,
							newIds = createdSince,
							deletedIds = state.collatedIds.combinedDeletions + deletedSince,
							// syncedHashes are written per entity during transfer, so the journal's are current.
							// Deleted ids are pruned (incl. server-driven deletions that bypass recordIdDeletion)
							// so stale baselines can't mis-fire if an id is reused.
							syncedHashes = current?.syncedHashes.orEmpty() - state.collatedIds.combinedDeletions,
							cachedProjectHash = hashesToCache?.content,
							cachedBagHash = hashesToCache?.bags,
							hashAlgoVersion = ProjectContentHasher.ALGO_VERSION,
							// A full sync has just verified every entity; a lite sync leaves that to the next. Until
							// the check below commits, the next full sync verifies everything in place of the cleared
							// marks, and the probe ignores the cached hash.
							verifyAllEntities = settledVerifyAll || checkPending,
							bagChangedAt = pendingBagChange,
							// A lite sync merges nothing from the server.
							restoredBoards = snapshot.restoredBoards.takeIf { state.onlyNew },
						)
					}

					// After the write that cleared their marks: an edit from here on marks the entity itself.
					if (checkPending) markEditedSinceSync(uploaded, skipped, markedSince, settledVerifyAll)
				}

				onLog(syncLogI(strRes.get(Res.string.sync_log_data_saved), projectDef))
			}
		}

		if (!allSuccess) {
			return CResult.failure(SyncFailedException(strRes.get(Res.string.sync_log_data_save_failed), endSyncFailure))
		}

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

	/**
	 * Deletes the groups the server deleted, now that the scenes it moved out of them have left. One
	 * that still holds something is not recorded as deleted, so the next sync tries again.
	 */
	private suspend fun deleteEmptiedGroups(state: EntityTransferState, onLog: OnSyncLog) {
		val sceneSynchronizer = entitySynchronizers.sceneSynchronizer
		val groupIds = sceneSynchronizer.groupsInnermostFirst(state.serverSyncData.deletedIds)
		if (groupIds.isEmpty()) return

		syncStatisticsRefresher.contentChanged()
		groupIds.forEach { sceneSynchronizer.deleteEntityLocal(it, onLog) }
		val keptIds = sceneSynchronizer.groupsInnermostFirst(groupIds.toSet()).toSet()
		state.collatedIds = state.collatedIds.copy(combinedDeletions = state.collatedIds.combinedDeletions - keptIds)
	}

	/**
	 * Marks the entities this sync cleared that differ from what the server holds: [uploaded], against
	 * what they uploaded, [skipped], against the hash the server held for them, which becomes their
	 * baseline, and [markedSince], marked while the sync ran, against their baseline. An edit to one
	 * already marked recorded no mark of its own. One that can't be hashed has nothing local to upload.
	 * Committing the check sets the verification flag to [verifyAllEntities].
	 */
	private suspend fun markEditedSinceSync(
		uploaded: List<Int>,
		skipped: Map<Int, String>,
		markedSince: List<Int>,
		verifyAllEntities: Boolean,
	) {
		val syncedHashes = syncJournalDatasource.loadSyncDataOrNull()?.syncedHashes ?: return
		val serverHashes: Map<Int, String?> = markedSince.associateWith { syncedHashes[it] } +
			uploaded.mapNotNull { id -> syncedHashes[id]?.let { id to it } } + skipped
		val unreadable = HashSet<Int>()
		val localHashes = serverHashes.keys.mapNotNull { id ->
			localEntityHash(id, onFailure = { unreadable += id })?.let { id to it }
		}.toMap()
		// One that fails to hash keeps its mark: its edit can't be ruled out.
		val edited = localHashes.filter { (id, hash) -> hash != serverHashes[id] }.keys + unreadable
		val confirmed = skipped.filterKeys { it in localHashes || it in unreadable }

		syncJournalDatasource.update { current ->
			current?.let {
				// An entity deleted since it was hashed is a tombstone now, not an edit.
				val baselines = it.syncedHashes + confirmed.filterKeys { id -> id !in it.deletedIds }
				val dirtyIds = it.dirty.mapTo(HashSet()) { entry -> entry.id }
				val marks = edited.filter { id -> id !in dirtyIds && id !in it.deletedIds }
					.map { id -> EntityOriginalState(id, baselines[id]) }
				val checked = it.copy(
					dirty = it.dirty + marks,
					syncedHashes = baselines,
					verifyAllEntities = verifyAllEntities,
				)
				if (edited.isEmpty()) checked else checked.withoutCachedHashes()
			}
		}
	}

	/** Null when there is no local entity, or when hashing it fails, after calling [onFailure]. */
	@Suppress("TooGenericExceptionCaught")
	private suspend fun localEntityHash(id: Int, onFailure: () -> Unit): String? = try {
		entitySynchronizers.getLocalEntityHash(id)
	} catch (e: CancellationException) {
		throw e
	} catch (e: Exception) {
		Napier.w("Failed to hash entity $id after the sync", e)
		onFailure()
		null
	}

	private class ProjectHashes(val content: String, val bags: String)

	/** Null when they can't be computed: the cache is optional, and the sync is already over on the server. */
	@Suppress("TooGenericExceptionCaught")
	private suspend fun computeProjectHashes(): ProjectHashes? = try {
		val storedProjectData = projectDataDatasource.load()
		val projectDataHash = ProjectDataHasher.hash(storedProjectData.data)
		// A lite sync skips project data, and an edit during a full sync's upload is not on the server.
		val projectDataBaseline = storedProjectData.lastSyncedHash ?: ProjectDataHasher.hash(ProjectData())
		if (projectDataHash != projectDataBaseline) {
			null
		} else {
			val entityHashes = entitySynchronizers.synchronizers.values
				.flatMap { it.hashEntities(emptyList()) }
				.toSet()
			ProjectHashes(
				content = ProjectContentHasher.hash(entityHashes, projectDataHash),
				bags = ProjectContentHasher.hashBags(entityHashes),
			)
		}
	} catch (e: CancellationException) {
		throw e
	} catch (e: Exception) {
		Napier.e("Failed to hash the project for the sync cache", e)
		null
	}

	private suspend fun userId(): Long {
		return globalSettingsStore.serverSettingsUpdates.first()?.userId
			?: throw IllegalStateException("Server settings missing")
	}
}

class SyncFailedException(message: String, cause: Throwable? = null) : Exception(message, cause)