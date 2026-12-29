package com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers

import com.darkrockstudios.apps.hammer.*
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ApiSceneType
import com.darkrockstudios.apps.hammer.base.http.EntityHash
import com.darkrockstudios.apps.hammer.base.http.EntityType
import com.darkrockstudios.apps.hammer.base.http.synchronizer.EntityHasher
import com.darkrockstudios.apps.hammer.base.timeline.TimelineKind
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.SceneContent
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.UpdateSource
import com.darkrockstudios.apps.hammer.common.data.drafts.SceneDraftRepository
import com.darkrockstudios.apps.hammer.common.data.references.TimelineReferenceRemapper
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneEditorService
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.findById
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.scenemetadata.SceneMetadata
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.*
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import com.darkrockstudios.apps.hammer.common.util.StrRes
import io.github.aakira.napier.Napier

class ClientSceneSynchronizer(
	projectDef: ProjectDef,
	private val sceneEditorRepository: SceneRepository,
	private val sceneEditorService: SceneEditorService,
	private val draftRepository: SceneDraftRepository,
	serverProjectApi: ServerProjectApi,
	private val timelineReferenceRemapper: TimelineReferenceRemapper,
	private val strRes: StrRes,
) : EntitySynchronizer<ApiProjectEntity.SceneEntity>(
	projectDef, serverProjectApi
) {
	override suspend fun createEntityForId(id: Int): ApiProjectEntity.SceneEntity {
		val scene = sceneEditorRepository.getSceneItemFromId(id)
			?: sceneEditorRepository.getArchivedSceneFromId(id)
			?: error("Scene missing for ID $id")

		// Archived scenes have empty path (no hierarchy)
		val path = if (scene.archived) {
			emptyList()
		} else {
			sceneEditorRepository.getPathSegments(scene)
		}

		val contents = if (scene.type == SceneItem.Type.Scene) {
			// For archived scenes, we need to resolve the path from filesystem
			// since they're not in the tree
			val scenePath = sceneEditorRepository.resolveScenePathFromFilesystemIncludingArchived(id)
				?: error("Scene file not found for ID $id")
			sceneEditorRepository.loadSceneMarkdownRaw(scene, scenePath)
		} else {
			""
		}

		val metadata = sceneEditorService.loadSceneMetadata(id)

		return ApiProjectEntity.SceneEntity(
			id = id,
			name = scene.name,
			order = scene.order,
			sceneType = scene.type.toApiType(),
			content = contents,
			path = path,
			outline = metadata.outline,
			notes = metadata.notes,
			archived = scene.archived,
			confirmedReferences = metadata.confirmedReferences,
			dismissedReferences = metadata.dismissedReferences,
			tags = metadata.tags,
			created = metadata.created,
			lastEdited = metadata.lastEdited,
		)
	}

	/** Unsaved buffers are left alone: whether they join the project is the user's call, not sync's. */
	override suspend fun prepareForSync() = Unit

	override suspend fun reloadFromDisk() = sceneEditorRepository.reloadTreeFromDisk()

	// A temporary scope leaves earlier sessions' temp buffers unrestored; they are unsaved edits too.
	override suspend fun hasUnsavedEdits(id: Int): Boolean {
		if (sceneEditorService.hasDirtyBuffer(id)) return true
		val sceneItem = sceneEditorRepository.getSceneItemFromIdIncludingArchived(id) ?: return false
		return sceneEditorService.hasUnrestoredEdits(sceneItem)
	}

	override suspend fun ownsEntity(id: Int): Boolean {
		return sceneEditorRepository.getSceneItemFromId(id) != null
			|| sceneEditorRepository.getArchivedSceneFromId(id) != null
	}

	override suspend fun getEntityHash(id: Int): String? {
		// Check active tree first, then archived scenes
		val sceneItem = sceneEditorRepository.getSceneItemFromId(id)
			?: sceneEditorRepository.getArchivedSceneFromId(id)

		return if (sceneItem != null) {
			val scenePath = sceneEditorRepository.resolveScenePathFromFilesystemIncludingArchived(sceneItem.id)
				?: error("Scene $id not found on filesystem")

			// Archived scenes have empty path
			val pathSegments = if (sceneItem.archived) {
				emptyList()
			} else {
				sceneEditorRepository.getScenePathSegments(scenePath).pathSegments
			}

			val sceneContent = sceneEditorRepository.loadSceneMarkdownRaw(sceneItem, scenePath)
			val metadata = sceneEditorService.loadSceneMetadata(sceneItem.id)

			EntityHasher.hashScene(
				id = sceneItem.id,
				name = sceneItem.name,
				order = sceneItem.order,
				path = pathSegments,
				type = sceneItem.type.toApiType(),
				content = sceneContent,
				outline = metadata.outline,
				notes = metadata.notes,
				archived = sceneItem.archived,
				confirmedReferences = metadata.confirmedReferences,
				dismissedReferences = metadata.dismissedReferences,
				tags = metadata.tags,
				created = metadata.created,
				lastEdited = metadata.lastEdited,
			)
		} else {
			null
		}
	}

	override suspend fun storeEntity(
		serverEntity: ApiProjectEntity.SceneEntity,
		syncId: String,
		onLog: OnSyncLog
	): Boolean {
		Napier.d("Storing Entity ${serverEntity.id}")
		val id = serverEntity.id
		val tree = sceneEditorRepository.rawTree

		val canWriteName = sceneEditorRepository.canWriteSyncedSceneName(
			name = serverEntity.name,
			id = id,
			order = serverEntity.order,
			parentId = serverEntity.path.lastOrNull(),
			isGroup = serverEntity.sceneType == ApiSceneType.Group,
			archived = serverEntity.archived,
		)
		if (!canWriteName) {
			return rejectSceneName(id, onLog)
		}

		// Handle archived scenes from server
		if (serverEntity.archived) {
			return handleArchivedSceneFromServer(serverEntity, onLog)
		}

		// Check if this scene is currently archived locally but server says it's not
		val existingArchived = sceneEditorRepository.getArchivedSceneFromId(id)
		if (existingArchived != null) {
			// Restored under the server's name: the local one may fit only in the archive.
			sceneEditorService.unarchiveScene(existingArchived.copy(name = serverEntity.name))
				?: return rejectSceneName(id, onLog)
			onLog(syncLogI(strRes.get(Res.string.sync_scene_downloading, id), projectDef))
		}

		val parentId = serverEntity.path.lastOrNull()
		val parent = if (parentId != null) {
			sceneEditorRepository.getSceneItemFromId(parentId)
		} else {
			null
		}

		return if (serverEntity.sceneType == ApiSceneType.Scene) {
			Napier.d("Entity $id is a Scene")

			val existingScene = sceneEditorRepository.getSceneItemFromId(id)
			val sceneItem = if (existingScene != null) {
				existingScene
			} else {
				onLog(syncLogI(strRes.get(Res.string.sync_scene_creating, id), projectDef))
				sceneEditorService.createSyncedSceneItem(
					parent = parent,
					name = serverEntity.name,
					isGroup = false,
					id = serverEntity.id,
					order = serverEntity.order
				) ?: return rejectSceneName(id, onLog)
			}

			val treeNode = tree.find { it.id == id }
			treeNode.value = sceneItem.copy(
				name = serverEntity.name,
				order = serverEntity.order
			)

			val scenePath = sceneEditorRepository.resolveScenePathFromFilesystem(sceneItem.id)
				?: error("Scene $id has no path")

			val content = SceneContent(sceneItem, serverEntity.content)
			if (sceneEditorRepository.storeSceneMarkdownRaw(content, scenePath)) {
				val updatedMetadata = mergeServerMetadata(serverEntity)
				sceneEditorService.storeMetadata(updatedMetadata, serverEntity.id, UpdateSource.Sync)

				// Finally, log our success, and update the running apps data
				onLog(syncLogI(strRes.get(Res.string.sync_scene_downloading, id), projectDef))
				sceneEditorService.onContentChanged(content, UpdateSource.Sync)

				if (existingScene != null) {
					val existingTreeNode = tree.findById(id)
					// Must move parents
					if (existingTreeNode.parent?.value?.id != serverEntity.path.lastOrNull()) {

						existingTreeNode.parent?.removeChild(existingTreeNode)

						val newParent = tree.find { it.id == serverEntity.path.lastOrNull() }
						newParent.addChild(existingTreeNode)
						onLog(
							syncLogI(
								strRes.get(
									Res.string.sync_scene_moved_parent,
									id,
									serverEntity.path.lastOrNull() ?: -1
								), projectDef
							)
						)
					}
				}

				true
			} else {
				onLog(
					syncLogE(
						strRes.get(Res.string.sync_scene_store_content_failed, id),
						projectDef
					)
				)
				false
			}
		} else {
			Napier.d("Entity $id is a Scene Group")

			val existingGroup = sceneEditorRepository.getSceneItemFromId(id)
			val sceneItem = if (existingGroup != null) {
				existingGroup
			} else {
				onLog(syncLogI(strRes.get(Res.string.sync_scene_group_creating, id), projectDef))
				sceneEditorService.createSyncedSceneItem(
					parent = parent,
					name = serverEntity.name,
					isGroup = true,
					id = serverEntity.id,
					order = serverEntity.order
				) ?: return rejectSceneName(id, onLog)
			}

			val treeNode = tree.findById(id)
			treeNode.value = sceneItem.copy(
				name = serverEntity.name,
				order = serverEntity.order
			)

			if (existingGroup != null) {
				val existingTreeNode = tree.findById(id)
				// Must move parents
				if (existingTreeNode.parent?.value?.id != serverEntity.path.lastOrNull()) {
					existingTreeNode.parent?.removeChild(existingTreeNode)

					val newParent = tree.find { it.id == serverEntity.path.lastOrNull() }
					newParent.addChild(existingTreeNode)
					onLog(
						syncLogI(
							strRes.get(
								Res.string.sync_scene_group_moved_parent,
								id,
								serverEntity.path.lastOrNull() ?: -1
							), projectDef
						)
					)
				}
			}

			onLog(syncLogI(strRes.get(Res.string.sync_scene_group_downloading, id), projectDef))
			true
		}
	}

	private suspend fun rejectSceneName(id: Int, onLog: OnSyncLog): Boolean {
		Napier.w("Rejected synced scene $id: no file can hold its name")
		onLog(syncLogW(strRes.get(Res.string.sync_scene_rejected_invalid_name, id), projectDef))
		return false
	}

	private suspend fun handleArchivedSceneFromServer(
		serverEntity: ApiProjectEntity.SceneEntity,
		onLog: OnSyncLog
	): Boolean {
		val id = serverEntity.id
		Napier.d("Server says scene $id is archived")

		// Check if scene exists in active tree
		val existingActive = sceneEditorRepository.getSceneItemFromId(id)
		if (existingActive != null) {
			// Archive it to match server state
			if (!sceneEditorService.archiveScene(existingActive)) {
				onLog(syncLogE(strRes.get(Res.string.sync_scene_store_content_failed, id), projectDef))
				return false
			}
			onLog(syncLogI(strRes.get(Res.string.sync_scene_downloading, id), projectDef))
		}

		// Check if scene exists in archive
		val scenePath = sceneEditorRepository.resolveScenePathFromFilesystemIncludingArchived(id)
		if (scenePath != null) {
			// Scene exists in archive, update its content
			val archivedScene = sceneEditorRepository.getArchivedSceneFromId(id)
			if (archivedScene != null) {
				val archivedPath = if (archivedScene.name != serverEntity.name) {
					sceneEditorRepository.renameSyncedArchivedScene(archivedScene, serverEntity.name)
				} else {
					scenePath
				}
				val content = SceneContent(archivedScene.copy(name = serverEntity.name), serverEntity.content)
				if (!sceneEditorRepository.storeSceneMarkdownRaw(content, archivedPath)) {
					onLog(syncLogE(strRes.get(Res.string.sync_scene_store_content_failed, id), projectDef))
					return false
				}

				val updatedMetadata = mergeServerMetadata(serverEntity)
				sceneEditorService.storeMetadata(updatedMetadata, serverEntity.id, UpdateSource.Sync)
			}
		} else {
			// Scene doesn't exist locally at all - create it directly in archive
			onLog(syncLogI(strRes.get(Res.string.sync_scene_creating, id), projectDef))

			val metadata = SceneMetadata(
				notes = serverEntity.notes,
				outline = serverEntity.outline,
				confirmedReferences = serverEntity.confirmedReferences,
				dismissedReferences = serverEntity.dismissedReferences,
				tags = serverEntity.tags,
				created = serverEntity.created,
				lastEdited = serverEntity.lastEdited,
			)

			sceneEditorRepository.createArchivedScene(
				id = serverEntity.id,
				name = serverEntity.name,
				order = serverEntity.order,
				type = serverEntity.sceneType.toSceneType(),
				content = serverEntity.content,
				metadata = metadata
			)
		}

		return true
	}

	// A null `created`/`lastEdited` (uploaded before scenes tracked them) stays null: both are hashed,
	// and a backfill from this device's own project date would differ per device and seed conflicts.
	// The draft name is never synced, so the local one is carried over.
	private suspend fun mergeServerMetadata(serverEntity: ApiProjectEntity.SceneEntity): SceneMetadata {
		val local = sceneEditorService.loadSceneMetadata(serverEntity.id)
		return SceneMetadata(
			currentDraftName = local.currentDraftName,
			notes = serverEntity.notes,
			outline = serverEntity.outline,
			confirmedReferences = serverEntity.confirmedReferences,
			dismissedReferences = serverEntity.dismissedReferences,
			tags = serverEntity.tags,
			created = serverEntity.created,
			lastEdited = serverEntity.lastEdited,
		)
	}

	override suspend fun reIdEntity(oldId: Int, newId: Int): Set<Int> {
		Napier.d("Re-Id Scene $oldId to $newId")

		val dependentIds = idsHoldingIdOf(oldId)
		// Before the scene: outside a sync nothing records the re-ID, and a scene that has moved isn't retried.
		draftRepository.reIdScene(
			oldId = oldId,
			newId = newId,
		)
		sceneEditorService.reIdScene(oldId, newId)
		return timelineReferenceRemapper.remap(oldId, newId, TimelineKind.SCENE) + dependentIds
	}

	override suspend fun finishReId(oldId: Int, newId: Int): Set<Int> {
		finishMovingFiles(oldId, newId)
		return timelineReferenceRemapper.remap(oldId, newId, TimelineKind.SCENE) + idsHoldingIdOf(newId)
	}

	override suspend fun finishMovingFiles(oldId: Int, newId: Int) {
		draftRepository.reIdScene(oldId = oldId, newId = newId)
		sceneEditorService.finishReIdScene(oldId, newId)
	}

	/** What holds the id of scene or group [id]: its drafts, and everything inside it at any depth. */
	fun idsHoldingIdOf(id: Int): Set<Int> = groupNodes()
		.filter { it.value.id == id }
		.flatMap { group -> group.filter { it !== group }.map { it.value.id } }
		.toSet() + draftRepository.findDrafts(id).map { it.id }

	override suspend fun finalizeSync() {
		sceneEditorRepository.rationalizeTree()
		sceneEditorRepository.cleanupSceneOrder()
		sceneEditorRepository.forceSceneListReload()
	}

	override fun getEntityType() = EntityType.Scene

	/** The groups in [ids], each after the groups inside it. */
	fun groupsInnermostFirst(ids: Set<Int>): List<Int> = groupNodes()
		.filter { it.value.id in ids }
		.sortedByDescending { sceneEditorRepository.rawTree.getBranch(it).size }
		.map { it.value.id }

	/** The groups in [groupIds] that hold one of [ids], at any depth. */
	fun groupsHolding(ids: Set<Int>, groupIds: Set<Int>): Set<Int> = groupNodes()
		.filter { group -> group.value.id in groupIds && group.any { it !== group && it.value.id in ids } }
		.map { it.value.id }
		.toSet()

	private fun groupNodes() = sceneEditorRepository.rawTree.root().filter { it.value.type == SceneItem.Type.Group }

	override suspend fun deleteEntityLocal(id: Int, onLog: OnSyncLog) {
		val sceneItem = sceneEditorRepository.getSceneItemFromId(id)
		if (sceneItem != null) {
			val deleted = if (sceneItem.type == SceneItem.Type.Group) {
				sceneEditorService.deleteGroup(sceneItem)
			} else {
				sceneEditorService.deleteScene(sceneItem, detachTimeline = false)
			}
			if (deleted) {
				onLog(syncLogI(strRes.get(Res.string.sync_scene_deleted, id), projectDef))
			} else {
				onLog(syncLogE(strRes.get(Res.string.sync_scene_delete_failed, id), projectDef))
			}
			return
		}

		val archivedScene = sceneEditorRepository.getArchivedSceneFromId(id)
		if (archivedScene != null) {
			if (sceneEditorService.deleteScene(archivedScene, detachTimeline = false)) {
				onLog(syncLogI(strRes.get(Res.string.sync_scene_deleted, id), projectDef))
			} else {
				onLog(syncLogE(strRes.get(Res.string.sync_scene_delete_failed, id), projectDef))
			}
			return
		}

		onLog(
			syncLogE(
				strRes.get(Res.string.sync_scene_delete_failed_not_found, id),
				projectDef
			)
		)
	}

	override suspend fun hashEntities(newIds: List<Int>): Set<EntityHash> {
		val activeHashes = sceneEditorRepository.rawTree.root()
			.filter { newIds.contains(it.value.id).not() }
			.mapNotNull { node ->
				if (!node.value.isRootScene) {
					getEntityHash(node.value.id)?.let { hash ->
						EntityHash(node.value.id, hash)
					}
				} else {
					null
				}
			}

		val archivedHashes = sceneEditorRepository.getArchivedScenes()
			.filter { newIds.contains(it.id).not() }
			.mapNotNull { scene ->
				getEntityHash(scene.id)?.let { hash ->
					EntityHash(scene.id, hash)
				}
			}

		return (activeHashes + archivedHashes).toSet()
	}
}
