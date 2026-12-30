package com.darkrockstudios.apps.hammer.project.synchronizers

import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ClientEntityState
import com.darkrockstudios.apps.hammer.base.props.mergeBags
import com.darkrockstudios.apps.hammer.project.OwnerId
import com.darkrockstudios.apps.hammer.project.ProjectDefinition
import com.darkrockstudios.apps.hammer.project.ProjectEntityDatasource

class ServerNoteSynchronizer(
	datasource: ProjectEntityDatasource,
) : ServerEntitySynchronizer<ApiProjectEntity.NoteEntity>(datasource) {
	override val entityType = ApiProjectEntity.Type.NOTE
	public override val entityClazz = ApiProjectEntity.NoteEntity::class
	public override val pathStub = ApiProjectEntity.Type.NOTE.name.lowercase()

	override val mergesStored = true

	override fun mergeStored(
		stored: ApiProjectEntity.NoteEntity?,
		incoming: ApiProjectEntity.NoteEntity,
	): ApiProjectEntity.NoteEntity {
		// Another device can upload its own new note over one with the same id. Only the same note
		// has the same creation second, which is all the note hash covers.
		val storedBag = stored?.takeIf { it.created.epochSeconds == incoming.created.epochSeconds }?.props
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
