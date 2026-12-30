package com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations

import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.EntityType
import com.darkrockstudios.apps.hammer.base.http.ProjectSynchronizationBegan
import com.darkrockstudios.apps.hammer.base.http.synchronizer.PropertyBagHasher
import com.darkrockstudios.apps.hammer.common.data.CResult
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.isFailure
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ClientProjectSynchronizer.Companion.ENTITY_END
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ClientProjectSynchronizer.Companion.ENTITY_START
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ClientProjectSynchronizer.Companion.ENTITY_TOTAL
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.EntityConflictHandler
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.EntityDeleteOperationState
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.EntityOriginalState
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.EntitySynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.EntitySynchronizers
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.EntityTransferState
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.OnSyncLog
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectSynchronizationData
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncStatisticsRefresher
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogMessage
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncOperationState
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.isSyncSessionInvalid
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.syncLogE
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.syncLogI
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.syncLogW
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.throwIfSyncSessionInvalid
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.toEntityType
import com.darkrockstudios.apps.hammer.common.server.EntityNotFoundException
import com.darkrockstudios.apps.hammer.common.server.EntityNotModifiedException
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import com.darkrockstudios.apps.hammer.common.util.StrRes
import com.darkrockstudios.apps.hammer.sync_log_entities_transferred
import com.darkrockstudios.apps.hammer.sync_log_entity_conflict
import com.darkrockstudios.apps.hammer.sync_log_entity_delete_failed
import com.darkrockstudios.apps.hammer.sync_log_entity_delete_success
import com.darkrockstudios.apps.hammer.sync_log_entity_download_failed_general
import com.darkrockstudios.apps.hammer.sync_log_entity_download_failed_not_found
import com.darkrockstudios.apps.hammer.sync_log_entity_download_not_modified
import com.darkrockstudios.apps.hammer.sync_log_entity_download_rejected_mismatch
import com.darkrockstudios.apps.hammer.sync_log_entity_download_skipped_unsaved
import com.darkrockstudios.apps.hammer.sync_log_entity_download_success
import com.darkrockstudios.apps.hammer.sync_log_entity_upload_entity_not_owned
import io.github.aakira.napier.Napier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.yield

class EntityTransferOperation(
	projectDef: ProjectDef,
	private val strRes: StrRes,
	private val entitySynchronizers: EntitySynchronizers,
	private val serverProjectApi: ServerProjectApi,
	private val syncJournal: SyncJournal,
	private val syncStatisticsRefresher: SyncStatisticsRefresher,
) : SyncOperation(projectDef) {
	override suspend fun execute(
		state: SyncOperationState,
		onProgress: suspend (Float, SyncLogMessage?) -> Unit,
		onLog: OnSyncLog,
		onConflict: EntityConflictHandler<ApiProjectEntity>,
		onComplete: suspend (success: Boolean) -> Unit
	): CResult<SyncOperationState> {
		state as EntityDeleteOperationState

		onProgress(ENTITY_START, null)

		val transferState = TransferState(
			maxId = state.maxId,
			combinedDeletions = state.collatedIds.combinedDeletions,
			resolvedClientSyncData = state.clientSyncData,
			serverSyncData = state.serverSyncData,
			newClientIds = state.newClientIds,
			dirtyEntities = state.collatedIds.dirtyEntities,
			rewrittenIds = state.collatedIds.rewrittenIds,
		)

		// Transfer Entities
		val allSuccess = if (state.onlyNew) {
			uploadNewEntities(
				state.newClientIds,
				state.serverSyncData,
				state.collatedIds.dirtyEntities,
				onProgress,
				onLog
			)
		} else {
			fullEntityTransfer(
				transferState,
				onProgress,
				onLog,
				onConflict
			)
		}

		onProgress(
			ENTITY_END,
			syncLogI(strRes.get(Res.string.sync_log_entities_transferred), projectDef)
		)

		val newState = EntityTransferState.fromEntityDeleteOperationState(state, allSuccess)

		return CResult.success(newState)
	}

	private suspend fun uploadNewEntities(
		newClientIds: List<Int>,
		serverSyncData: ProjectSynchronizationBegan,
		dirtyEntities: MutableList<EntityOriginalState>,
		onProgress: suspend (Float, SyncLogMessage?) -> Unit,
		onLog: OnSyncLog
	): Boolean {
		var allSuccess = true

		suspend fun onConflict(entity: ApiProjectEntity) {
			val message = strRes.get(Res.string.sync_log_entity_conflict, entity.id, entity.type)
			onLog(syncLogE(message, projectDef))
			throw IllegalStateException(message)
		}

		val total = newClientIds.size - 1

		newClientIds.forEachIndexed { index, thisId ->
			val success = uploadEntity(thisId, serverSyncData.syncId, null, ::onConflict, onLog)
			if (success) {
				dirtyEntities.find { it.id == thisId }?.let { dirty ->
					dirtyEntities.remove(dirty)
				}
			}
			allSuccess = allSuccess && success
			onProgress(ENTITY_START + (ENTITY_TOTAL * (index / total.toFloat())), null)

			yield()
		}

		return allSuccess
	}

	private suspend fun fullEntityTransfer(
		state: TransferState,
		onProgress: suspend (Float, SyncLogMessage?) -> Unit,
		onLog: OnSyncLog,
		onConflict: EntityConflictHandler<ApiProjectEntity>
	): Boolean {
		var allSuccess = true

		// Add local IDs on top of the server sequence, then any entity id resolution rewrote that
		// neither covers, so its rewrite is still uploaded.
		val combinedSequence = if (state.maxId > state.serverSyncData.lastId) {
			val localIds = (state.serverSyncData.lastId + 1..state.maxId).toList()
			state.serverSyncData.idSequence + localIds
		} else {
			state.serverSyncData.idSequence
		}.toSet() + state.rewrittenIds

		val restoredWithBoards = state.resolvedClientSyncData.restoredBoards?.boardIds.orEmpty().isNotEmpty()

		val totalIds = combinedSequence.size
		var currentIndex = 0

		for (thisId in combinedSequence) {
			++currentIndex
			if (thisId in state.combinedDeletions) {
				Napier.d("Skipping deleted ID $thisId")
				continue
			}
			//Napier.d("Syncing ID $thisId")

			val localIsDirty = state.resolvedClientSyncData.dirty.find { it.id == thisId }
			val isNewlyCreated = state.newClientIds.contains(thisId)
			val clientHasEntity = entitySynchronizers.clientHasEntity(thisId)

			// If our copy is dirty, or this ID hasn't been seen by the server yet
			allSuccess =
				if (clientHasEntity && (isNewlyCreated || (localIsDirty != null || thisId > state.serverSyncData.lastId))) {
					Napier.d("Upload ID $thisId (clientHasEntity: $clientHasEntity isNewlyCreated: $isNewlyCreated localIsDirty: $localIsDirty thisId: $thisId Server Last ID: ${state.serverSyncData.lastId})")
					// Source the conflict baseline from the server-confirmed hash, not the dirty
					// entry's frozen copy: a partial sync (this entity uploaded, a later one failed,
					// so finalize never ran to clear the dirty list) advances syncedHashes but leaves
					// the dirty entry stale. On retry the stale baseline would forge a phantom conflict.
					val originalHash = state.resolvedClientSyncData.syncedHashes[thisId]
					val bagMerged = !restoredWithBoards || mergeServerBag(thisId, state.serverSyncData.syncId, onLog)
					val success =
						uploadEntity(
							thisId,
							state.serverSyncData.syncId,
							originalHash,
							onConflict,
							onLog
						)

					if (success) {
						state.dirtyEntities.find { it.id == thisId }?.let { dirty ->
							state.dirtyEntities.remove(dirty)
						}
					} else {
						Napier.d("Upload failed for ID $thisId")
					}

					allSuccess && bagMerged && success
				}
				// Otherwise download the server's copy
				else {
					Napier.d("Download ID $thisId")
					val downloadSuccess = downloadEntry(
						thisId,
						state.serverSyncData.syncId,
						onLog,
					)
					val isFinalSuccess = if (isFailure(downloadSuccess)) {
						if (downloadSuccess.exception is EntityNotFoundException) {
							val entityId = downloadSuccess.exception.entityId
							val entityExistsLocally =
								(entitySynchronizers.findEntityType(entityId) != null)
							if (entityExistsLocally.not()) {
								Napier.i("Entity ID $entityId missing from both client and server, marking it as deleted")
								deleteEntityRemote(thisId, state.serverSyncData.syncId, onLog)
								state.combinedDeletions += entityId
								true
							} else {
								// The server lost an entity we still hold. Known deletions were
								// skipped earlier in the loop, so no deletion record exists on
								// either side: preserve the content by re-uploading it. No
								// baseline — the server has nothing to conflict with.
								Napier.w("Entity ID $entityId missing from server but present locally, re-uploading it to heal")
								uploadEntity(
									thisId,
									state.serverSyncData.syncId,
									null,
									onConflict,
									onLog
								)
							}
						} else {
							Napier.d("Download failed for ID $thisId")
							false
						}
					} else {
						downloadSuccess.isSuccess
					}
					allSuccess && isFinalSuccess
				}
			onProgress(ENTITY_START + (ENTITY_TOTAL * (currentIndex / totalIds.toFloat())), null)

			yield()
		}

		return allSuccess
	}

	/**
	 * Merges the server's bag into note [id] before it is uploaded, and nothing else: its text is conflict-checked
	 * by the upload. A restore marks every note dirty, so without this the upload would leave on the server what was
	 * added to the boards since the backup. False when the bag is still to be merged: the upload can go ahead, but
	 * the sync must not count as finished, as that would drop the record of the restore.
	 */
	private suspend fun mergeServerBag(id: Int, syncId: String, onLog: OnSyncLog): Boolean {
		if (entitySynchronizers.findEntityType(id) != EntityType.Note) return true

		val response = serverProjectApi.downloadEntity(projectDef.id, id, localHash = null, syncId = syncId)
		val error = response.exceptionOrNull()
		if (error is EntityNotFoundException) return true
		error.throwIfSyncSessionInvalid()

		// The server chose the id and type it answered with, so neither is trusted.
		val serverNote = (response.getOrNull()?.entity as? ApiProjectEntity.NoteEntity)?.takeIf { it.id == id }
		val merged = serverNote != null && storeDownloaded(serverNote, bagOnly = true, syncId, onLog)
		if (!merged) {
			val message = strRes.get(Res.string.sync_log_entity_download_failed_general, id)
			Napier.e(message, error)
			onLog(syncLogE(message, projectDef))
		}
		return merged
	}

	private suspend fun downloadEntry(
		id: Int,
		syncId: String,
		onLog: OnSyncLog
	): CResult<Unit> {
		val localEntityHash = entitySynchronizers.getLocalEntityHash(id)
		val entityResponse = serverProjectApi.downloadEntity(
			projectId = projectDef.id,
			entityId = id,
			syncId = syncId,
			localHash = localEntityHash,
			localBagHash = entitySynchronizers.getLocalBagHash(id),
		)

		return if (entityResponse.isSuccess) {
			val serverEntity = entityResponse.getOrThrow().entity

			// The server is asked for a specific id but the response carries its own id and
			// type. Never trust either: a hostile server could forge a different entity over
			// the requested one and cement the forgery as the conflict baseline. Reject any
			// id mismatch outright, and any type mismatch when the client already owns the id.
			val localType = entitySynchronizers.findEntityType(id)
			val serverType = serverEntity.type.toEntityType()
			if (serverEntity.id != id || (localType != null && localType != serverType)) {
				onLog(
					syncLogE(
						strRes.get(Res.string.sync_log_entity_download_rejected_mismatch, id),
						projectDef
					)
				)
				return CResult.failure(
					IllegalStateException("Server returned mismatched entity for requested id $id")
				)
			}

			if (id in syncJournal.deletedIds()) {
				Napier.d("Not storing ID $id, deleted here during the sync")
				return CResult.success()
			}

			val contentMatches = serverEntity.hash() == localEntityHash

			// The baseline stays as it was, so uploading these edits conflicts only if the server's copy
			// has changed since.
			if (!contentMatches && localType != null && entitySynchronizers[localType].hasUnsavedEdits(id)) {
				onLog(
					syncLogW(
						strRes.get(Res.string.sync_log_entity_download_skipped_unsaved, id),
						projectDef
					)
				)
				return CResult.success()
			}

			// Marked first, so the mark is saved even if the sync stops before the entity is stored.
			if (!contentMatches && serverEntity.countsInStatistics()) syncStatisticsRefresher.contentChanged()
			val success = storeDownloaded(serverEntity, bagOnly = contentMatches, syncId, onLog)

			if (success) {
				// Lock the downloaded entity's hash in as the conflict baseline: it's exactly
				// what the server holds, so a later local edit won't forge a phantom conflict.
				syncJournal.recordSyncedHash(id, serverEntity.hash())
				healServerIfEnriched(id, serverEntity, syncId, onLog)
				onLog(
					syncLogI(
						strRes.get(Res.string.sync_log_entity_download_success, id),
						projectDef
					)
				)
				CResult.success()
			} else {
				onLog(
					syncLogE(
						strRes.get(Res.string.sync_log_entity_download_failed_general, id),
						projectDef
					)
				)
				CResult.failure(IllegalStateException("Failed to store downloaded entity $id"))
			}
		} else {
			when (val exception = entityResponse.exceptionOrNull()) {
				is EntityNotModifiedException -> {
					// The server matched our hash, so it is the baseline. Without this a baseline
					// left stale by a hasher change would raise a false conflict on the next edit.
					if (localEntityHash != null) syncJournal.recordSyncedHash(id, localEntityHash)
					onLog(
						syncLogI(
							strRes.get(Res.string.sync_log_entity_download_not_modified, id),
							projectDef
						)
					)
					CResult.success()
				}

				is EntityNotFoundException -> {
					onLog(
						syncLogW(
							strRes.get(
								Res.string.sync_log_entity_download_failed_not_found,
								id
							), projectDef
						)
					)
					CResult.failure(EntityNotFoundException(id))
				}

				else -> {
					if (exception.isSyncSessionInvalid()) throw exception!!
					val message = strRes.get(Res.string.sync_log_entity_download_failed_general, id)
					Napier.e(message, exception)
					onLog(syncLogE(message, projectDef))
					CResult.failure(
						exception ?: IllegalStateException("Unknown error")
					)
				}
			}
		}
	}

	/**
	 * Stores a downloaded entity, or only what its hash doesn't cover when [bagOnly]. A store that
	 * throws counts as failed, so the other entities still sync.
	 */
	@Suppress("TooGenericExceptionCaught")
	private suspend fun storeDownloaded(
		serverEntity: ApiProjectEntity,
		bagOnly: Boolean,
		syncId: String,
		onLog: OnSyncLog,
	): Boolean =
		try {
			if (bagOnly) mergeUnhashed(serverEntity)
			else when (serverEntity) {
				is ApiProjectEntity.SceneEntity ->
					entitySynchronizers.sceneSynchronizer.storeEntity(
						serverEntity,
						syncId,
						onLog
					)

				is ApiProjectEntity.NoteEntity ->
					entitySynchronizers.noteSynchronizer.storeEntity(
						serverEntity,
						syncId,
						onLog
					)

				is ApiProjectEntity.TimelineEventEntity -> entitySynchronizers.timelineSynchronizer
					.storeEntity(
						serverEntity,
						syncId,
						onLog
					)

				is ApiProjectEntity.EncyclopediaEntryEntity ->
					entitySynchronizers.encyclopediaSynchronizer.storeEntity(
						serverEntity,
						syncId,
						onLog
					)

				is ApiProjectEntity.SceneDraftEntity ->
					entitySynchronizers.sceneDraftSynchronizer.storeEntity(
						serverEntity,
						syncId,
						onLog
					)

				is ApiProjectEntity.ImageEntity ->
					entitySynchronizers.imageSynchronizer.storeEntity(
						serverEntity,
						syncId,
						onLog
					)
			}
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			e.throwIfSyncSessionInvalid()
			Napier.e("Failed to store downloaded entity ${serverEntity.id}", e)
			false
		}

	@Suppress("UNCHECKED_CAST")
	private suspend fun mergeUnhashed(serverEntity: ApiProjectEntity): Boolean {
		val synchronizer = entitySynchronizers[serverEntity.type.toEntityType()] as EntitySynchronizer<ApiProjectEntity>
		synchronizer.mergeUnhashed(serverEntity)
		return true
	}

	/**
	 * When storing a downloaded entity leaves the local copy hashing differently from the server's
	 * (e.g. a null field the client backfilled on store), push the enriched copy back so the server
	 * converges — otherwise it re-sends the same entity on every sync. The hash just recorded as the
	 * baseline is exactly what the server holds, so a lone client heals without a conflict.
	 *
	 * A note is also pushed when its merged bag has more than the server's, unless the server sent no
	 * bag: it doesn't know about them and would drop the one pushed.
	 */
	private suspend fun healServerIfEnriched(
		id: Int,
		serverEntity: ApiProjectEntity,
		syncId: String,
		onLog: OnSyncLog,
	) {
		val localHash = entitySynchronizers.getLocalEntityHash(id) ?: return
		val serverBag = (serverEntity as? ApiProjectEntity.NoteEntity)?.props
		val bagMatches = serverBag == null ||
			PropertyBagHasher.hash(serverBag) == entitySynchronizers.getLocalBagHash(id)
		if (localHash == serverEntity.hash() && bagMatches) return

		Napier.d("Healing server entity $id: local copy is enriched beyond the server's")
		suspend fun abortOnConflict(entity: ApiProjectEntity): Unit = throw HealConflictException(entity.id)
		val pushed = try {
			uploadEntity(id, syncId, originalHash = serverEntity.hash(), ::abortOnConflict, onLog)
		} catch (e: HealConflictException) {
			Napier.w("Heal upload for entity ${e.entityId} hit a conflict; deferring to a later sync")
			false
		}
		// The sync still succeeds, and finalize would take the bag for sent.
		if (!pushed && !bagMatches) syncJournal.recordBagChange()
	}

	private suspend fun uploadEntity(
		id: Int,
		syncId: String,
		originalHash: String?,
		onConflict: EntityConflictHandler<ApiProjectEntity>,
		onLog: OnSyncLog,
	): Boolean {
		val type: EntityType? = entitySynchronizers.findEntityType(id)
		return if (type != null) {
			entitySynchronizers[type].uploadEntity(
				id, syncId, originalHash, onConflict, onLog,
				onSynced = { syncedId, hash -> syncJournal.recordSyncedHash(syncedId, hash) },
				// The chosen version may be the server's, so the caches no longer match.
				beforeStoringResolved = { resolved: ApiProjectEntity ->
					if (resolved.countsInStatistics()) syncStatisticsRefresher.contentChanged()
				},
			)
		} else {
			onLog(
				syncLogW(
					strRes.get(Res.string.sync_log_entity_upload_entity_not_owned, id),
					projectDef
				)
			)
			true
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

	private class HealConflictException(val entityId: Int) : Exception()

	private data class TransferState(
		var maxId: Int,
		var combinedDeletions: Set<Int>,
		var resolvedClientSyncData: ProjectSynchronizationData,
		var serverSyncData: ProjectSynchronizationBegan,
		var newClientIds: List<Int>,
		var dirtyEntities: MutableList<EntityOriginalState>,
		val rewrittenIds: Set<Int>,
	)
}

/** Scenes, encyclopedia entries, notes and timeline events feed the project's statistics. */
private fun ApiProjectEntity.countsInStatistics(): Boolean =
	this is ApiProjectEntity.SceneEntity ||
		this is ApiProjectEntity.EncyclopediaEntryEntity ||
		this is ApiProjectEntity.NoteEntity ||
		this is ApiProjectEntity.TimelineEventEntity
