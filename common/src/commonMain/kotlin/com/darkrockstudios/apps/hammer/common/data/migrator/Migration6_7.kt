package com.darkrockstudios.apps.hammer.common.data.migrator

import com.darkrockstudios.apps.hammer.base.http.EntityType
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.id.datasources.EncyclopediaIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.IdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.ImageIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.NotesIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.SceneDraftIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.SceneIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.TimeLineEventIdDatasource
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneDatasource
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.listScenePathsRecursively
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.PendingReId
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.readProjectSyncData
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.updateProjectSyncData
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import io.github.aakira.napier.Napier
import kotlinx.serialization.json.Json
import net.peanuuutz.tomlkt.Toml
import okio.FileSystem
import okio.IOException

/**
 * Asks for a new id for each entity whose id the sync journal lists as deleted, which sync skips.
 * Versions that ignored the journal while signed out could give a deleted id to a new entity.
 *
 * It only journals the re-IDs. The project's next open or sync does them, since rewriting references
 * needs its stores. The recorded deletions stay, as the server may not have them yet.
 */
class Migration6_7(
	private val fileSystem: FileSystem,
	private val toml: Toml,
	private val json: Json,
) : Migration {
	override val toVersion: Int = 7

	// A project that fails to migrate can't be opened, so only what a retry may fix is thrown.
	@Suppress("TooGenericExceptionCaught")
	override fun migrate(projectDef: ProjectDef) {
		Napier.i("Begin Migration6_7 for '${projectDef.name}'...")
		try {
			journalReIds(projectDef)
		} catch (e: IOException) {
			throw e
		} catch (e: Exception) {
			Napier.e("Migration6_7 failed to check the ids of '${projectDef.name}', leaving them as they are", e)
		}
		Napier.i("Migration6_7 for '${projectDef.name}' complete.")
	}

	private fun journalReIds(projectDef: ProjectDef) {
		val deletedIds = readProjectSyncData(projectDef, fileSystem, json)?.deletedIds.orEmpty()
		if (deletedIds.isEmpty()) return

		val localIds = EntityType.entries.associateWith { idDatasource(it).findIds(projectDef).orEmpty() }
		val leftoverGroups = findGroupsWithoutScenes(projectDef)
		val reused = localIds.flatMap { (type, ids) ->
			val reusedIds = ids intersect deletedIds
			(if (type == EntityType.Scene) reusedIds - leftoverGroups else reusedIds).sorted().map { type to it }
		}
		if (reused.isEmpty()) return

		updateProjectSyncData(projectDef, fileSystem, json) { current ->
			if (current == null) return@updateProjectSyncData null
			val pending = current.pendingReIds.map { it.type to it.oldId }.toSet()
			val lastUsedId = buildSet {
				localIds.values.forEach(::addAll)
				addAll(current.deletedIds)
				addAll(current.newIds)
				addAll(current.syncedHashes.keys)
				add(current.lastId)
			}.max()
			val reIds = (reused - pending).mapIndexed { index, (type, oldId) ->
				PendingReId(type, oldId, newId = lastUsedId + 1 + index)
			}
			if (reIds.isEmpty()) return@updateProjectSyncData null
			Napier.i("Moving entities off deleted ids: $reIds")
			current.copy(
				newIds = current.newIds + reIds.map { it.newId },
				pendingReIds = current.pendingReIds + reIds,
				cachedProjectHash = null,
			)
		}
	}

	private fun idDatasource(type: EntityType): IdDatasource = when (type) {
		EntityType.Scene -> SceneIdDatasource(fileSystem)
		EntityType.Note -> NotesIdDatasource(fileSystem)
		EntityType.TimelineEvent -> TimeLineEventIdDatasource(fileSystem, toml)
		EntityType.EncyclopediaEntry -> EncyclopediaIdDatasource(fileSystem)
		EntityType.SceneDraft -> SceneDraftIdDatasource(fileSystem)
		EntityType.Image -> ImageIdDatasource(fileSystem)
	}

	/**
	 * Groups holding no scene at any depth. One that is listed as deleted is taken for a leftover: older
	 * versions recorded a group as deleted before the scenes moved out of it had left, so it stayed.
	 */
	private fun findGroupsWithoutScenes(projectDef: ProjectDef): Set<Int> {
		val sceneDir = SceneDatasource.getSceneDirectory(projectDef, fileSystem).toOkioPath()
		val (groups, scenes) = fileSystem.listScenePathsRecursively(sceneDir)
			.partition { fileSystem.metadataOrNull(it)?.isDirectory == true }
		val holdingScenes = scenes.flatMap { scene -> generateSequence(scene.parent) { it.parent } }.toSet()
		return (groups - holdingScenes).map { SceneDatasource.getSceneIdFromFilename(it.name) }.toSet()
	}
}
