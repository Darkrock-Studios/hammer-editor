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
	private val entityReIdService: EntityReIdService,
) : SyncOperation(projectDef) {
	override suspend fun execute(
		state: SyncOperationState,
		onProgress: suspend (Float, SyncLogMessage?) -> Unit,
		onLog: OnSyncLog,
		onConflict: EntityConflictHandler<ApiProjectEntity>,
		onComplete: suspend (success: Boolean) -> Unit
	): CResult<SyncOperationState> {

		state as CollateIdsState

		val keptIds = findKeptIds(state)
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
	 * entity, and any group that still holds a new scene. Includes ids the journal already lists as
	 * deleted: versions that failed to delete a group recorded it anyway.
	 */
	private suspend fun findKeptIds(state: CollateIdsState): Set<Int> {
		val serverDeletedIds = state.serverSyncData.deletedIds
		val newIds = state.clientSyncData.newIds.toSet()
		return if (state.clientSyncData.verifyAllEntities) {
			serverDeletedIds.filter { entitySynchronizers.clientHasEntity(it) }.toSet()
		} else if (newIds.isEmpty() || serverDeletedIds.isEmpty()) {
			emptySet()
		} else {
			entitySynchronizers.sceneSynchronizer.groupsHolding(newIds, serverDeletedIds)
		}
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
		return if (lastUsedServerId > lastClientIdWithoutNew) {
			if (clientSyncData.newIds.isNotEmpty()) {
				// Checked before any re-ID, so a failed check leaves every entity where it was.
				val checkedIds = clientSyncData.newIds.filter { it <= lastUsedServerId }
				val ourHashes = mutableMapOf<Int, String>()
				val missingIds = mutableSetOf<Int>()
				for (id in checkedIds) {
					when (val copy = findServerCopy(id, clientSyncData, serverSyncData)) {
						is ServerCopy.Ours -> ourHashes[id] = copy.hash
						ServerCopy.Missing -> missingIds += id
						ServerCopy.Other -> Unit
					}
				}
				// The server has nothing under a missing id for a referrer to be taken from, so one that already
				// uploaded keeps its id: a new one would leave its first upload behind as a duplicate.
				val clashingIds = withReferrers(checkedIds - ourHashes.keys - missingIds, ourHashes.keys) + missingIds
				// Before the first re-ID: if the sync stops partway, a retry would keep a referrer that still
				// matched its recorded hash, though it now points at a re-IDed entity.
				syncJournal.forgetSyncedHashes(clashingIds)
				val syncedHashes =
					recordKeptHashes(clientSyncData.syncedHashes - clashingIds, ourHashes - clashingIds)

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
						entityReIdService.reId(id, newId)?.let(changes::add)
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

	/** What the server holds under a new entity's id. */
	private sealed interface ServerCopy {
		/** This device's entity, uploaded by a sync that then failed. */
		data class Ours(val hash: String) : ServerCopy

		data object Missing : ServerCopy

		/** Another entity, one that can't be read, or a deletion. */
		data object Other : ServerCopy
	}

	/**
	 * A copy is ours if it matches the recorded hash, or the local hash when an upload's response may have
	 * been lost. One that has changed since could be another device's entity, so it isn't. Throws if the
	 * server can't be asked. Only for ids up to the server's last id: a server that doesn't count unfinished
	 * syncs in it may hold later ones, which another device could still upload over.
	 */
	private suspend fun findServerCopy(
		id: Int,
		clientSyncData: ProjectSynchronizationData,
		serverSyncData: ProjectSynchronizationBegan,
	): ServerCopy {
		if (id in serverSyncData.deletedIds) return ServerCopy.Other
		val hash = clientSyncData.syncedHashes[id] ?: entitySynchronizers.getLocalEntityHash(id)
			?: return ServerCopy.Other
		// Without the bag hash: a note whose bag alone differs is still ours.
		val result = serverProjectApi.downloadEntity(projectDef.id, id, hash, syncId = serverSyncData.syncId)
		return when (val error = result.exceptionOrNull()) {
			null -> {
				val serverHash = result.getOrThrow().entity.hash()
				if (entitySynchronizers.getLocalEntityHash(id) == serverHash) ServerCopy.Ours(serverHash) else ServerCopy.Other
			}

			is EntityNotModifiedException -> ServerCopy.Ours(hash)
			is EntityNotFoundException -> ServerCopy.Missing
			else -> if (error.apiErrorCode() == ApiErrorCode.ENTITY_UNREADABLE) ServerCopy.Other else throw error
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