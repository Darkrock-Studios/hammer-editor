package com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations

import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.common.data.CResult
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.*
import com.darkrockstudios.apps.hammer.common.server.EntityNotFoundException
import com.darkrockstudios.apps.hammer.common.server.EntityNotModifiedException
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import com.darkrockstudios.apps.hammer.common.util.StrRes
import com.darkrockstudios.apps.hammer.sync_log_entity_delete_failed
import com.darkrockstudios.apps.hammer.sync_log_entity_delete_success
import io.github.aakira.napier.Napier

class EntityDeleteOperation(
	projectDef: ProjectDef,
	private val serverProjectApi: ServerProjectApi,
	private val strRes: StrRes,
	private val syncJournal: SyncJournal,
) : SyncOperation(projectDef) {
	override suspend fun execute(
		state: SyncOperationState,
		onProgress: suspend (Float, SyncLogMessage?) -> Unit,
		onLog: OnSyncLog,
		onConflict: EntityConflictHandler<ApiProjectEntity>,
		onComplete: suspend (success: Boolean) -> Unit
	): CResult<SyncOperationState> {
		state as IdConflictResolutionState

		val successfullyDeletedIds = mutableSetOf<Int>()
		val othersIds = mutableSetOf<Int>()
		// Handle IDs newly deleted on client
		for (id in state.collatedIds.newlyDeletedIds) {
			val uploadedHash = state.clientSyncData.syncedHashes[id]
			val serverCopy = uploadedHash?.let { serverCopyOf(id, it, state.serverSyncData.syncId) }
			when (serverCopy) {
				ServerCopy.OTHERS -> {
					syncJournal.forgetDeletion(id)
					othersIds.add(id)
				}

				ServerCopy.NONE -> successfullyDeletedIds.add(id)
				ServerCopy.OURS, null -> if (deleteEntityRemote(id, state.serverSyncData.syncId, onLog)) {
					successfullyDeletedIds.add(id)
				}
			}
		}
		if (othersIds.isNotEmpty()) {
			state.collatedIds = state.collatedIds.copy(
				combinedDeletions = state.collatedIds.combinedDeletions - othersIds,
				newlyDeletedIds = state.collatedIds.newlyDeletedIds - othersIds,
			)
			state.clientSyncData = state.clientSyncData.copy(
				deletedIds = state.clientSyncData.deletedIds - othersIds,
				syncedHashes = state.clientSyncData.syncedHashes - othersIds,
			)
		}
		val failedDeletes = state.collatedIds.newlyDeletedIds
			.filter { successfullyDeletedIds.contains(it).not() }
			.toSet()
		if (failedDeletes.isNotEmpty()) {
			Napier.d("Failed to Delete IDs: ${failedDeletes.joinToString(",")}")
		}

		// Remove any dirty that were deleted
		state.collatedIds.combinedDeletions.forEach { deletedId ->
			state.collatedIds.dirtyEntities.find { it.id == deletedId }?.let { deleted ->
				state.collatedIds.dirtyEntities.remove(deleted)
			}
		}

		val newState = EntityDeleteOperationState.fromIdConflictResolution(
			oldState = state,
		)

		return CResult.success(newState)
	}

	private enum class ServerCopy { OURS, OTHERS, NONE }

	/**
	 * Whether the server's copy of [id] is still the one this device uploaded as [uploadedHash] before
	 * deleting it locally. Another device can upload its own entity with the same id over it. Throws if
	 * the server can't be asked: the next sync would no longer have the hash to check with.
	 */
	private suspend fun serverCopyOf(id: Int, uploadedHash: String, syncId: String): ServerCopy {
		// Without the bag hash: a note whose bag alone changed elsewhere is still ours.
		val result = serverProjectApi.downloadEntity(projectDef.id, id, uploadedHash, syncId = syncId)
		return when (val error = result.exceptionOrNull()) {
			null -> if (result.getOrThrow().entity.hash() == uploadedHash) ServerCopy.OURS else ServerCopy.OTHERS
			is EntityNotModifiedException -> ServerCopy.OURS
			is EntityNotFoundException -> ServerCopy.NONE
			else -> throw error
		}
	}

	private suspend fun deleteEntityRemote(id: Int, syncId: String, onLog: OnSyncLog): Boolean {
		val result = serverProjectApi.deleteId(projectDef.id, id, syncId)
		return if (result.isSuccess) {
			onLog(syncLogI(strRes.get(Res.string.sync_log_entity_delete_success, id), projectDef))
			true
		} else {
			val exception = result.exceptionOrNull()
			if (exception.isSyncSessionInvalid()) throw exception!!
			val message = exception?.message

			onLog(
				syncLogE(
					strRes.get(
						Res.string.sync_log_entity_delete_failed,
						id,
						message ?: "---"
					), projectDef
				)
			)
			false
		}
	}
}