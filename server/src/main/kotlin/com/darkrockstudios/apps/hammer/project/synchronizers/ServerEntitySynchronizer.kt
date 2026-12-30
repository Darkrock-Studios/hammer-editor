package com.darkrockstudios.apps.hammer.project.synchronizers

import com.darkrockstudios.apps.hammer.project.OwnerId
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ClientEntityState
import com.darkrockstudios.apps.hammer.base.http.synchronizer.EntityConflictException
import com.darkrockstudios.apps.hammer.project.EntityNotFound
import com.darkrockstudios.apps.hammer.project.ProjectDefinition
import com.darkrockstudios.apps.hammer.project.ProjectEntityDatasource
import com.darkrockstudios.apps.hammer.utilities.SResult
import com.darkrockstudios.apps.hammer.utilities.isSuccess
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.serializer
import org.slf4j.LoggerFactory
import kotlin.reflect.KClass

@OptIn(InternalSerializationApi::class)
abstract class ServerEntitySynchronizer<T : ApiProjectEntity>(
	protected val datasource: ProjectEntityDatasource
) {
	abstract val entityType: ApiProjectEntity.Type
	open fun hashEntity(entity: T): String = entity.hash()
	abstract val entityClazz: KClass<T>
	abstract val pathStub: String

	/** Why [entity] must not be stored, or null when it may be. Runs before the conflict check. */
	protected open fun validate(entity: T): Exception? = null

	/** Whether a save has to load the stored entity for [mergeStored]. */
	protected open val mergesStored: Boolean = false

	/**
	 * What to store when [incoming] is saved over [stored]. [stored] is null when there is no readable
	 * entity of this type, or when [mergesStored] is false.
	 */
	protected open fun mergeStored(stored: T?, incoming: T): T = incoming

	/** Shapes a stored entity for the client. */
	protected open fun outgoing(entity: T): T = entity

	private suspend fun hashEntity(
		owner: OwnerId,
		projectDef: ProjectDefinition,
		entityId: Int
	): String? {
		val existingEntityResult =
			datasource.loadEntity(
				owner,
				projectDef,
				entityId,
				entityType,
				entityClazz.serializer()
			)

		return if (isSuccess(existingEntityResult)) {
			val existingEntity = existingEntityResult.data
			hashEntity(existingEntity)
		} else {
			null
		}
	}

	private suspend fun checkForConflict(
		owner: OwnerId,
		projectDef: ProjectDefinition,
		entity: T,
		originalHash: String?,
		force: Boolean,
	): EntityConflictException? {
		if (force) return null

		val existingEntityHashResult = datasource.loadEntityHash(owner, projectDef, entity.id)
		return if (isSuccess(existingEntityHashResult)) {
			val existingHash = existingEntityHashResult.data
			if (originalHash != null && existingHash != originalHash && existingHash != hashEntity(entity)) {
				val existingEntityResult = datasource.loadEntity(
					owner,
					projectDef,
					entity.id,
					entityType,
					entityClazz.serializer()
				)
				if (isSuccess(existingEntityResult)) {
					val existingEntity = existingEntityResult.data
					// The stored hash column can be stale (written by an older hash algorithm). When the
					// stored content still hashes to the client's baseline, the client saw this exact
					// version, so it is not a conflict; storing repairs the column. Nor is content identical
					// to what is stored, whatever the baseline.
					val storedHash = hashEntity(existingEntity)
					if (storedHash == originalHash || storedHash == hashEntity(entity)) {
						null
					} else {
						EntityConflictException.fromEntity(outgoing(existingEntity))
					}
				} else {
					null
				}
			} else {
				null
			}
		} else {
			null
		}
	}

	@OptIn(InternalSerializationApi::class)
	suspend fun saveEntity(
		owner: OwnerId,
		projectDef: ProjectDefinition,
		entity: T,
		originalHash: String?,
		force: Boolean,
	): SResult<Unit> {
		validate(entity)?.let { return SResult.failure(it) }

		val conflict = checkForConflict(
			owner,
			projectDef,
			entity,
			originalHash,
			force,
		)
		return if (conflict == null) {
			val stored = if (mergesStored) loadStored(owner, projectDef, entity.id) else null
			val merged = mergeStored(stored, entity)
			datasource.storeEntity(owner, projectDef, merged, entityType, entityClazz.serializer())
		} else {
			SResult.failure(conflict)
		}
	}

	@OptIn(InternalSerializationApi::class)
	suspend fun loadEntity(
		owner: OwnerId,
		projectDef: ProjectDefinition,
		entityId: Int,
	): SResult<T> {
		val result = datasource.loadEntity(owner, projectDef, entityId, entityType, entityClazz.serializer())
		return if (isSuccess(result)) SResult.success(outgoing(result.data)) else result
	}

	private suspend fun loadStored(owner: OwnerId, projectDef: ProjectDefinition, entityId: Int): T? {
		val result = datasource.loadEntity(owner, projectDef, entityId, entityType, entityClazz.serializer())
		if (isSuccess(result)) return result.data

		if (result.exception !is EntityNotFound) {
			// Only the type: a parse failure's message can quote the writer's text.
			val cause = result.exception?.let { it::class.simpleName }
			logger.warn("Could not read stored entity $entityId, saving without merging it: $cause")
		}
		return null
	}

	suspend fun deleteEntity(
		owner: OwnerId,
		projectDef: ProjectDefinition,
		entityId: Int
	): SResult<Unit> {
		return datasource.deleteEntity(owner, entityType, projectDef, entityId)
	}

	open suspend fun getUpdateSequence(
		owner: OwnerId,
		projectDef: ProjectDefinition,
		clientState: ClientEntityState?
	): List<Int> {
		val entitiesIds = datasource.getEntityDefsByType(owner, projectDef, entityType)
			.filter { def ->
				val clientEntityState = clientState?.entities?.find { it.id == def.id }
				if (clientEntityState != null) {
					val hashResult = datasource.loadEntityHash(owner, projectDef, def.id)
					if (isSuccess(hashResult)) {
						val serverHash = hashResult.data
						clientEntityState.hash != serverHash
					} else {
						true
					}
				} else {
					true
				}
			}
			.map { it.id }

		return entitiesIds
	}

	private companion object {
		val logger = LoggerFactory.getLogger(ServerEntitySynchronizer::class.java)
	}
}
