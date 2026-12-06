package com.darkrockstudios.apps.hammer.project.synchronizers

import com.darkrockstudios.apps.hammer.project.OwnerId
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ClientEntityState
import com.darkrockstudios.apps.hammer.project.ProjectDefinition
import com.darkrockstudios.apps.hammer.project.ProjectEntityDatasource
import com.darkrockstudios.apps.hammer.utilities.isSuccess
import kotlin.system.measureTimeMillis

class ServerSceneSynchronizer(
	datasource: ProjectEntityDatasource,
	private val log: io.ktor.util.logging.Logger
) : ServerEntitySynchronizer<ApiProjectEntity.SceneEntity>(datasource) {

	override val entityType = ApiProjectEntity.Type.SCENE
	override val entityClazz = ApiProjectEntity.SceneEntity::class
	override val pathStub = ApiProjectEntity.Type.SCENE.name.lowercase()

	override suspend fun getUpdateSequence(
		owner: OwnerId,
		projectDef: ProjectDefinition,
		clientState: ClientEntityState?
	): List<Int> {
		val entities = datasource.getEntityDefsByType(owner, projectDef, entityType)

		// Sort by SceneType, we want directories first
		val entityIds: List<Int>
		val clientIds = clientState?.entities?.mapTo(HashSet()) { it.id }.orEmpty()
		val unloadable = mutableListOf<Int>()
		val ms = measureTimeMillis {
			entityIds = entities
				.filter { entifyDef ->
					val clientEntityState = clientState?.entities?.find { it.id == entifyDef.id }
					if (clientEntityState != null) {
						val hashResult = datasource.loadEntityHash(owner, projectDef, entifyDef.id)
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
				.mapNotNull { entity ->
					val result = loadEntity(owner, projectDef, entity.id)
					if (isSuccess(result)) {
						result.data
					} else {
						// A client reads its own scene left out of the sequence as matching the server's.
						if (entity.id in clientIds) unloadable += entity.id
						null
					}
				}
				.sortedBy { it.id }
				.sortedByDescending { it.sceneType.ordinal }
				.map { it.id } + unloadable.sorted()
		}
		//println("------- getUpdateSequence: $ms ms")

		return entityIds
	}
}