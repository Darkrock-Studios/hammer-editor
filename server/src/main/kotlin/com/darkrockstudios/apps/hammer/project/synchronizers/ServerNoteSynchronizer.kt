package com.darkrockstudios.apps.hammer.project.synchronizers

import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ClientEntityState
import com.darkrockstudios.apps.hammer.base.props.CHANGE_TIMES
import com.darkrockstudios.apps.hammer.base.props.isSameNote
import com.darkrockstudios.apps.hammer.base.props.isTomlSafeName
import com.darkrockstudios.apps.hammer.base.props.mergeBags
import com.darkrockstudios.apps.hammer.project.EntityValidationException
import com.darkrockstudios.apps.hammer.project.OwnerId
import com.darkrockstudios.apps.hammer.project.ProjectDefinition
import com.darkrockstudios.apps.hammer.project.ProjectEntityDatasource

class ServerNoteSynchronizer(
	datasource: ProjectEntityDatasource,
) : ServerEntitySynchronizer<ApiProjectEntity.NoteEntity>(datasource) {
	override val entityType = ApiProjectEntity.Type.NOTE
	public override val entityClazz = ApiProjectEntity.NoteEntity::class
	public override val pathStub = ApiProjectEntity.Type.NOTE.name.lowercase()

	/** Values may hold any character, since an honest user can paste one and the refusal would never end. */
	override fun validate(entity: ApiProjectEntity.NoteEntity): Exception? {
		val bag = entity.props.orEmpty()
		val names = bag.keys + bag.values.flatMap { it.keys }
		val problem = when {
			!names.all { it.isTomlSafeName() } -> "invalid character in a property's owner or key"
			bag.values.any { entries -> entries.values.any { it.at !in CHANGE_TIMES } } -> "property time out of range"
			else -> return null
		}
		return EntityValidationException(entity.id, problem)
	}

	override suspend fun mergeStored(
		owner: OwnerId,
		projectDef: ProjectDefinition,
		incoming: ApiProjectEntity.NoteEntity,
	): ApiProjectEntity.NoteEntity {
		val stored = loadStored(owner, projectDef, incoming.id)
		// Another device can upload its own new note over one with the same id.
		val storedBag = stored?.takeIf { isSameNote(it.created, incoming.created) }?.props
		return if (storedBag.isNullOrEmpty()) {
			incoming
		} else {
			incoming.copy(props = mergeBags(storedBag, incoming.props.orEmpty()))
		}
	}

	/** Always sends a bag, since a missing one would tell the client this server doesn't know about them. */
	override fun outgoing(entity: ApiProjectEntity.NoteEntity) = entity.copy(props = entity.props.orEmpty())

	override suspend fun getUpdateSequence(
		owner: OwnerId,
		projectDef: ProjectDefinition,
		clientState: ClientEntityState?,
	): List<Int> {
		val changedNotes = super.getUpdateSequence(owner, projectDef, clientState)

		val clientBagHashes = clientState?.entities.orEmpty()
			.mapNotNull { entity -> entity.bagHash?.let { entity.id to it } }
			.toMap()
		if (clientBagHashes.isEmpty()) return changedNotes

		val changedBags = datasource.getEntityHashes(owner, projectDef, entityType)
			.filter { it.id in clientBagHashes && clientBagHashes[it.id] != it.bagHash }
			.map { it.id }
		return (changedNotes + changedBags).distinct().sorted()
	}
}
