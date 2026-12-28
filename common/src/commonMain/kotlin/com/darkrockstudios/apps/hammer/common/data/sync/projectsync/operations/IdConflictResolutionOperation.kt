package com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations

import com.darkrockstudios.apps.hammer.base.http.ApiErrorCode
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ProjectSynchronizationBegan
import com.darkrockstudios.apps.hammer.common.data.CResult
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.*
import com.darkrockstudios.apps.hammer.common.server.EntityNotFoundException
import com.darkrockstudios.apps.hammer.common.server.EntityNotModifiedException
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlin.math.max

class IdConflictResolutionOperation(
	projectDef: ProjectDef,
	private val idAllocator: IdAllocator,
	private val entitySynchronizers: EntitySynchronizers,
	private val syncStatisticsRefresher: SyncStatisticsRefresher,
	private val syncJournal: SyncJournal,
	private val serverProjectApi: ServerProjectApi,
) : SyncOperation(projectDef) {
	override suspend fun execute(
		state: SyncOperationState,
		onProgress: suspend (Float, SyncLogMessage?) -> Unit,
		onLog: OnSyncLog,
		onConflict: EntityConflictHandler<ApiProjectEntity>,
		onComplete: suspend (success: Boolean) -> Unit
	): CResult<SyncOperationState> {

		state as CollateIdsState

		val reusedIds = findReusedIds(state)
		val keptIds = reusedIds + findKeptIds(state, reusedIds)
		// Journaled first, so a retry of a sync that stops partway still treats them as new.
		keptIds.forEach { syncJournal.recordNewId(it) }
		val clientSyncData = state.clientSyncData.copy(newIds = (state.clientSyncData.newIds + keptIds).distinct())

		// Resolve ID conflicts
		val changes = mutableListOf<EntityIdChange>()
		val resolvedClientSyncData = try {
			handleIdConflicts(
				clientSyncData,
				state.serverSyncData,
				state.collatedIds.rewrittenIds,
				state.collatedIds.dirtyEntities,
				changes,
				onLog,
			)
		} finally {
			// Even if it stopped early: the journal has these new ids, so a retry won't report them.
			withContext(NonCancellable) { entitySynchronizers.notifyEntityIdsChanged(changes) }
		}
		val currentMaxId: Int = idAllocator.let {
			it.findNextId()
			it.peekLastId()
		}
		val maxId: Int = (resolvedClientSyncData.newIds +
			listOf(currentMaxId, state.serverSyncData.lastId, resolvedClientSyncData.lastId)
			).max()
		val newClientIds = resolvedClientSyncData.newIds

		// Handle IDs newly deleted on server. Groups wait for finalize: they may still hold scenes that
		// the transfer has yet to move out.
		val groupIds = entitySynchronizers.sceneSynchronizer
			.groupsInnermostFirst(state.serverSyncData.deletedIds).toSet()
		for (id in state.collatedIds.serverDeletedIds - groupIds) {
			deleteEntityLocal(id, onLog)
			yield()
		}

		val newState = IdConflictResolutionState.fromCollateIdsState(
			state.copy(
				clientSyncData = resolvedClientSyncData
			),
			maxId = maxId,
			newClientIds = newClientIds,
		)

		return CResult.success(newState)
	}

	/**
	 * Entities deleted on the server that are kept here as new ones: every one in a restored project or
	 * under a rebuilt journal, where the deletion may be what the user is undoing or was never of this
	 * entity, and any group that still holds a new scene or one of [reusedIds]. Includes ids the journal already lists as
	 * deleted: versions that failed to delete a group recorded it anyway.
	 */
	private suspend fun findKeptIds(state: CollateIdsState, reusedIds: Set<Int>): Set<Int> {
		val serverDeletedIds = state.serverSyncData.deletedIds
		val newIds = state.clientSyncData.newIds.toSet() + reusedIds
		return if (state.clientSyncData.verifyAllEntities) {
			serverDeletedIds.filter { entitySynchronizers.clientHasEntity(it) }.toSet()
		} else if (newIds.isEmpty() || serverDeletedIds.isEmpty()) {
			emptySet()
		} else {
			entitySynchronizers.sceneSynchronizer.groupsHolding(newIds, serverDeletedIds)
		}
	}

	/**
	 * Local entities whose ids the journal lists as deleted, which every later step would skip. Versions
	 * that ignored the journal while signed out gave deleted ids to new entities. A group may instead be
	 * one that failed to delete, so it only counts if something in it is staying. Empty in a lite sync,
	 * which doesn't list the local entities.
	 */
	private fun findReusedIds(state: CollateIdsState): Set<Int> {
		val clientSyncData = state.clientSyncData
		val localIds = state.entityState?.entities.orEmpty().map { it.id }.toSet()
		val reusedIds = localIds intersect clientSyncData.deletedIds
		if (reusedIds.isEmpty() || clientSyncData.verifyAllEntities) return reusedIds

		val sceneSynchronizer = entitySynchronizers.sceneSynchronizer
		val groupIds = sceneSynchronizer.groupsInnermostFirst(reusedIds).toSet()
		val entityIds = reusedIds - groupIds
		// The transfer moves or deletes these to match the server.
		val changingIds = state.serverSyncData.deletedIds +
			(state.serverSyncData.idSequence - clientSyncData.dirty.map { it.id }.toSet())
		val stayingIds = localIds - groupIds - changingIds + entityIds + clientSyncData.newIds
		return entityIds + sceneSynchronizer.groupsHolding(stayingIds, groupIds)
	}

	private fun calculateLastClientIdWithoutNewIds(clientSyncData: ProjectSynchronizationData): Int {
		return if (clientSyncData.newIds.isNotEmpty()) {
			clientSyncData.newIds.min() - 1
		} else {
			clientSyncData.lastId
		}
	}

	/**
	 * Adds each re-ID to [changes] as it is made, and the ids of entities they rewrote to [rewrittenIds].
	 * [collatedDirty], which transfer and finalize read, takes the same dirty changes as the returned data.
	 */
	private suspend fun handleIdConflicts(
		clientSyncData: ProjectSynchronizationData,
		serverSyncData: ProjectSynchronizationBegan,
		rewrittenIds: MutableSet<Int>,
		collatedDirty: MutableList<EntityOriginalState>,
		changes: MutableList<EntityIdChange>,
		onLog: OnSyncLog
	): ProjectSynchronizationData {

		val lastClientIdWithoutNew = calculateLastClientIdWithoutNewIds(clientSyncData)
		// An interrupted sync can leave deletions above the last id the server recorded.
		val lastUsedServerId = max(serverSyncData.lastId, serverSyncData.deletedIds.maxOrNull() ?: 0)
		val hasReusedIds = clientSyncData.newIds.any { it in clientSyncData.deletedIds }
		return if (lastUsedServerId > lastClientIdWithoutNew || hasReusedIds) {
			if (clientSyncData.newIds.isNotEmpty()) {
				// Checked before any re-ID, so a failed check leaves every entity where it was.
				val checkedIds = clientSyncData.newIds.filter {
					it <= lastUsedServerId || it in clientSyncData.deletedIds
				}
				val ourHashes = mutableMapOf<Int, String>()
				for (id in checkedIds) {
					findOurServerHash(id, clientSyncData, serverSyncData)?.let { ourHashes[id] = it }
				}
				val clashingIds = withReferrers(checkedIds - ourHashes.keys, ourHashes.keys)
				// Before the first re-ID: if the sync stops partway, a retry would keep a referrer that still
				// matched its recorded hash, though it now points at a re-IDed entity.
				// A deleted id's hash is of the entity it had when deleted, and the delete still checks it.
				val staleHashIds = clashingIds - clientSyncData.deletedIds
				syncJournal.forgetSyncedHashes(staleHashIds)
				val syncedHashes =
					recordKeptHashes(clientSyncData.syncedHashes - staleHashIds, ourHashes - clashingIds)

				// New IDs must be assigned above both the server's last ID and any
				// ID already present locally. If the server ever reports a lastId
				// lower than a local entity's ID (e.g. server-side data loss),
				// seeding only from serverLastId would hand out IDs that collide
				// with - and clobber - existing local entities.
				idAllocator.findNextId()
				val clientMaxId = idAllocator.peekLastId()
				if (serverSyncData.lastId < clientMaxId) {
					onLog(
						syncLogW(
							"Server lastId ${serverSyncData.lastId} is below local max ID " +
								"$clientMaxId; assigning new IDs above local max to avoid collision",
							projectDef.name
						)
					)
				}

				var serverLastId = max(lastUsedServerId, clientMaxId)
				val updatedNewIds = clientSyncData.newIds.toMutableList()
				val updatedDirty = clientSyncData.dirty.toMutableList()

				val reassigned = mutableMapOf<Int, Int>()

				for ((ii, id) in clientSyncData.newIds.withIndex()) {
					yield()
					if (id in clashingIds) {
						onLog(
							syncLogI(
								"ID $id already exists on server, re-assigning",
								projectDef.name
							)
						)
						val newId = ++serverLastId

						// The cached statistics and reference index hold ids. Marked before every re-ID, so
						// neither stopping here nor an earlier recount can leave them looking current.
						syncStatisticsRefresher.contentChanged()

						// Re-ID this currently local only Entity
						reIdAndRecord(id, newId)?.let(changes::add)
						updatedNewIds[ii] = newId
						reassigned[id] = newId

						// If we have a dirty record for this ID, update it
						val dirtyIndex = clientSyncData.dirty.indexOfFirst { it.id == id }
						if (dirtyIndex > -1) {
							updatedDirty[dirtyIndex] =
								clientSyncData.dirty[dirtyIndex].copy(id = newId)
						}
						val collatedIndex = collatedDirty.indexOfFirst { it.id == id }
						if (collatedIndex > -1) {
							collatedDirty[collatedIndex] = collatedDirty[collatedIndex].copy(id = newId)
						}
					}
				}

				// A referrer may itself be re-IDed later in the loop, so resolve through the final mapping.
				val referrers = changes.flatMap { it.rewrittenReferrers }.map { reassigned[it] ?: it }.toSet()
				for (referrer in referrers) {
					if (updatedDirty.none { it.id == referrer }) {
						updatedDirty += EntityOriginalState(referrer, syncedHashes[referrer])
					}
					if (collatedDirty.none { it.id == referrer }) {
						collatedDirty += EntityOriginalState(referrer, syncedHashes[referrer])
					}
				}
				rewrittenIds += referrers

				// Tell ID Repository to re-find the max ID
				idAllocator.findNextId()

				clientSyncData.copy(
					newIds = updatedNewIds.distinct(),
					lastId = updatedNewIds.max(),
					dirty = updatedDirty,
					syncedHashes = syncedHashes,
				)
			} else {
				clientSyncData
			}
		} else {
			clientSyncData
		}
	}

	/**
	 * Keeps the journal in step with the files, even if the sync never reaches [FinalizeSyncOperation].
	 * [newId] is recorded before the entity moves to it: otherwise another device's entity with that
	 * id could be downloaded over it. An id left recorded with no entity is harmless.
	 */
	private suspend fun reIdAndRecord(oldId: Int, newId: Int): EntityIdChange? = withContext(NonCancellable) {
		syncJournal.recordNewId(newId)
		// Marked before the move: a retry finds nothing at the old id, so it couldn't tell what to mark.
		entitySynchronizers.sceneSynchronizer.idsHoldingIdOf(oldId).forEach { syncJournal.markEntityAsDirty(it) }
		val change = entitySynchronizers.reIdEntry(oldId, newId)
		change?.rewrittenReferrers?.forEach { syncJournal.markEntityAsDirty(it) }
		syncJournal.recordReId(oldId, newId)
		change
	}

	/**
	 * The hash of the server's copy of new entity [id] if it is this device's, uploaded by a sync that
	 * then failed, else null. A copy matches by its recorded hash, or by the local hash when an upload's
	 * response may have been lost. A copy that has changed since could be another device's entity, so it
	 * doesn't count, nor does one this device deleted. Throws if the server can't be asked. Only for ids
	 * up to the server's last id: another device could still upload its own entity over a later one.
	 */
	private suspend fun findOurServerHash(
		id: Int,
		clientSyncData: ProjectSynchronizationData,
		serverSyncData: ProjectSynchronizationBegan,
	): String? {
		if (id in serverSyncData.deletedIds || id in clientSyncData.deletedIds) return null
		val hash = clientSyncData.syncedHashes[id] ?: entitySynchronizers.getLocalEntityHash(id) ?: return null
		val result = serverProjectApi.downloadEntity(projectDef.id, id, hash, serverSyncData.syncId)
		return when (val error = result.exceptionOrNull()) {
			null -> entitySynchronizers.getLocalEntityHash(id)?.takeIf { it == result.getOrThrow().entity.hash() }
			is EntityNotModifiedException -> hash
			is EntityNotFoundException -> null
			else -> if (error.apiErrorCode() == ApiErrorCode.ENTITY_UNREADABLE) null else throw error
		}
	}

	/**
	 * [clashingIds], plus each of [ourIds] that refers to one of them, directly or through others.
	 * Keeping a referrer would upload it pointing at the re-IDed entity, taking it away from the
	 * server's. It also may not be ours: the same content can refer to another device's entity.
	 */
	private suspend fun withReferrers(clashingIds: Collection<Int>, ourIds: Set<Int>): Set<Int> {
		val clashing = clashingIds.toMutableSet()
		if (clashing.isEmpty()) return clashing

		val references = ourIds.associateWith { entitySynchronizers.getReferencedIds(it) }
		do {
			val referrers = references.filterValues { ids -> ids.any { it in clashing } }.keys
		} while (clashing.addAll(referrers))
		return clashing
	}

	/** Makes [keptHashes] the conflict baselines, as a lost response can leave an older one. */
	private suspend fun recordKeptHashes(
		syncedHashes: Map<Int, String>,
		keptHashes: Map<Int, String>,
	): Map<Int, String> {
		for ((id, hash) in keptHashes) {
			if (syncedHashes[id] != hash) syncJournal.recordSyncedHash(id, hash)
		}
		return syncedHashes + keptHashes
	}

	private suspend fun deleteEntityLocal(id: Int, onLog: OnSyncLog) {
		val synchronizer = entitySynchronizers.findById(id) ?: return
		// Marked first, so the mark is saved even if the sync stops before the entity is deleted.
		syncStatisticsRefresher.contentChanged()
		synchronizer.deleteEntityLocal(id, onLog)
	}
}