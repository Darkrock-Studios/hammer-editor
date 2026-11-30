package com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations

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

		// Resolve ID conflicts
		val changes = mutableListOf<EntityIdChange>()
		val resolvedClientSyncData = try {
			handleIdConflicts(
				state.clientSyncData,
				state.serverSyncData,
				state.collatedIds.rewrittenIds,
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

		// Handle IDs newly deleted on server
		for (id in state.collatedIds.serverDeletedIds) {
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

	private fun calculateLastClientIdWithoutNewIds(clientSyncData: ProjectSynchronizationData): Int {
		return if (clientSyncData.newIds.isNotEmpty()) {
			clientSyncData.newIds.min() - 1
		} else {
			clientSyncData.lastId
		}
	}

	/** Adds each re-ID to [changes] as it is made, and the ids of entities they rewrote to [rewrittenIds]. */
	private suspend fun handleIdConflicts(
		clientSyncData: ProjectSynchronizationData,
		serverSyncData: ProjectSynchronizationBegan,
		rewrittenIds: MutableSet<Int>,
		changes: MutableList<EntityIdChange>,
		onLog: OnSyncLog
	): ProjectSynchronizationData {

		val lastClientIdWithoutNew = calculateLastClientIdWithoutNewIds(clientSyncData)
		return if (serverSyncData.lastId > lastClientIdWithoutNew) {
			if (clientSyncData.newIds.isNotEmpty()) {
				// Checked before any re-ID, so a failed check leaves every entity where it was.
				val clashingIds = clientSyncData.newIds.filter { id ->
					id <= serverSyncData.lastId && !serverHasOurCopy(id, clientSyncData, serverSyncData)
				}.toSet()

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

				var serverLastId = max(serverSyncData.lastId, clientMaxId)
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
					}
				}

				// A referrer may itself be re-IDed later in the loop, so resolve through the final mapping.
				val referrers = changes.flatMap { it.rewrittenReferrers }.map { reassigned[it] ?: it }.toSet()
				for (referrer in referrers) {
					if (updatedDirty.none { it.id == referrer }) {
						updatedDirty += EntityOriginalState(referrer, clientSyncData.syncedHashes[referrer])
					}
				}
				rewrittenIds += referrers

				// Tell ID Repository to re-find the max ID
				idAllocator.findNextId()

				clientSyncData.copy(
					newIds = updatedNewIds.distinct(),
					lastId = updatedNewIds.max(),
					dirty = updatedDirty,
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
		val change = entitySynchronizers.reIdEntry(oldId, newId)
		change?.rewrittenReferrers?.forEach { syncJournal.markEntityAsDirty(it) }
		syncJournal.recordReId(oldId, newId)
		change
	}

	/**
	 * Whether the server's copy of new entity [id] is this device's, uploaded by a sync that then
	 * failed. A copy that has changed since could be another device's entity, so it doesn't count.
	 * Throws if the server can't be asked. Only for ids up to the server's last id: another device
	 * could still upload its own entity over a later one.
	 */
	private suspend fun serverHasOurCopy(
		id: Int,
		clientSyncData: ProjectSynchronizationData,
		serverSyncData: ProjectSynchronizationBegan,
	): Boolean {
		if (id in serverSyncData.deletedIds) return false
		// Without a recorded hash, the upload's response may have been lost.
		val hash = clientSyncData.syncedHashes[id] ?: entitySynchronizers.getLocalEntityHash(id) ?: return false
		val error = serverProjectApi.downloadEntity(projectDef.id, id, hash, serverSyncData.syncId).exceptionOrNull()
		return when (error) {
			is EntityNotModifiedException -> true
			null, is EntityNotFoundException -> false
			else -> throw error
		}
	}

	private suspend fun deleteEntityLocal(id: Int, onLog: OnSyncLog) {
		entitySynchronizers.findById(id)?.deleteEntityLocal(id, onLog)
	}
}