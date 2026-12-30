package com.darkrockstudios.apps.hammer.common.data.sync.projectsync

import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.EntityHash
import com.darkrockstudios.apps.hammer.base.http.EntityType
import com.darkrockstudios.apps.hammer.base.http.synchronizer.EntityConflictException
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import io.github.aakira.napier.Napier
import kotlinx.coroutines.channels.Channel

typealias EntityConflictHandler<T> = suspend (T) -> Unit

abstract class EntitySynchronizer<T : ApiProjectEntity>(
	protected val projectDef: ProjectDef,
	protected val serverProjectApi: ServerProjectApi,
) {
	val conflictResolution = Channel<T>()

	abstract suspend fun prepareForSync()

	/** Reloads what an interrupted re-ID may have changed on disk behind the loaded copy. */
	open suspend fun reloadFromDisk() = prepareForSync()

	abstract suspend fun ownsEntity(id: Int): Boolean
	abstract suspend fun getEntityHash(id: Int): String?

	/** Hash of the entity's property bag. Null for a type without bags, or when there is no such entity. */
	open suspend fun getBagHash(id: Int): String? = null
	abstract suspend fun createEntityForId(id: Int): T

	/** Unsaved edits block a download: storing the server's copy would discard them. */
	open suspend fun hasUnsavedEdits(id: Int): Boolean = false

	suspend fun uploadEntity(
		id: Int,
		syncId: String,
		originalHash: String?,
		onConflict: EntityConflictHandler<T>,
		onLog: OnSyncLog,
		force: Boolean = false,
		// Invoked with the hash the server now holds when an upload is accepted, so the caller can
		// lock it in as the conflict baseline. The hash of the exact entity we sent, captured here
		// rather than re-derived later (local state may have already drifted).
		onSynced: suspend (id: Int, hash: String) -> Unit = { _, _ -> },
		// Invoked just before the version chosen for a conflict is stored locally.
		beforeStoringResolved: suspend (entity: T) -> Unit = {},
	): Boolean {
		Napier.d("Uploading Scene $id")

		val entity = createEntityForId(id)
		val result = serverProjectApi.uploadEntity(
			projectDef.id,
			entity,
			originalHash,
			syncId,
			force
		)
		return if (result.isSuccess) {
			onLog(syncLogI("Uploaded Scene $id", projectDef))
			onSynced(id, entity.hash())
			true
		} else {
			val exception = result.exceptionOrNull()
			val conflictException = exception as? EntityConflictException
			if (conflictException != null) {
				onLog(syncLogW("Conflict for scene $id detected", projectDef))
				onConflict(conflictException.entity as T)

				val resolvedEntity = conflictResolution.receive()
				val resolveResult = serverProjectApi.uploadEntity(
					projectDef.id,
					resolvedEntity,
					null,
					syncId,
					true
				)

				if (resolveResult.isSuccess) {
					onLog(syncLogI("Resolved conflict for scene $id", projectDef))
					beforeStoringResolved(resolvedEntity)
					// No baseline is recorded, so the entity stays dirty and the next sync conflicts again.
					if (storeEntity(resolvedEntity, syncId, onLog)) {
						onSynced(id, resolvedEntity.hash())
						true
					} else {
						Napier.w("Failed to store the resolved version of entity $id locally")
						false
					}
				} else {
					resolveResult.exceptionOrNull().throwIfSyncSessionInvalid()
					onLog(syncLogE("Scene conflict resolution failed for $id", projectDef))
					false
				}
			} else {
				if (exception.isSyncSessionInvalid()) throw exception!!
				onLog(syncLogE("Failed to upload scene $id", projectDef))
				false
			}
		}
	}

	abstract suspend fun storeEntity(serverEntity: T, syncId: String, onLog: OnSyncLog): Boolean

	/**
	 * Merges what [serverEntity] carries beyond its hash, for a download whose hash is the local entity's or
	 * whose text is still to be conflict-checked. Nothing the hash covers may be written: the local entity
	 * may differ, or have been edited since it was hashed.
	 */
	open suspend fun mergeUnhashed(serverEntity: T) = Unit

	/**
	 * Gives the entity [oldId] the id [newId]. Returns the ids of other entities whose stored
	 * content this changed (references rewritten to [newId]), which must be uploaded in the same sync.
	 */
	abstract suspend fun reIdEntity(oldId: Int, newId: Int): Set<Int>

	/**
	 * Does what is left of a [reIdEntity] interrupted after the entity got [newId]; returns the same.
	 * Any type that others refer to, or that is stored in more than one file, needs its own.
	 */
	open suspend fun finishReId(oldId: Int, newId: Int): Set<Int> = emptySet()

	/** The part of [finishReId] that moves the entity's own files, for a type that has more than one. */
	open suspend fun finishMovingFiles(oldId: Int, newId: Int) = Unit

	abstract suspend fun finalizeSync()
	abstract fun getEntityType(): EntityType
	abstract suspend fun deleteEntityLocal(id: Int, onLog: OnSyncLog)
	abstract suspend fun hashEntities(newIds: List<Int>): Set<EntityHash>
}