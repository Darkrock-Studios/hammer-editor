package com.darkrockstudios.apps.hammer.common.data.drafts

import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.common.data.*
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import io.github.aakira.napier.Napier
import kotlin.time.Clock

class SceneDraftRepository(
	projectDef: ProjectDef,
	private val datasource: SceneDraftsDatasource,
	private val clock: Clock,
) : ProjectScoped {
	override val projectScope = ProjectDefScope(projectDef)

	private val idAllocator: IdAllocator by projectInject()
	private val syncJournal: SyncJournal by projectInject()

	suspend fun getAllDrafts(): Set<DraftDef> = datasource.getAllDrafts()
	fun getSceneIdsThatHaveDrafts(): List<Int> = datasource.getSceneIdsThatHaveDrafts()
	fun getDraftDef(draftId: Int): DraftDef? = datasource.getDraftDef(draftId)
	fun findDrafts(sceneId: Int): List<DraftDef> = datasource.findDrafts(sceneId)
	fun loadDraft(sceneItem: SceneItem, draftDef: DraftDef): SceneContent? =
		datasource.loadDraft(sceneItem, draftDef)

	fun loadDraftContent(draftDef: DraftDef): String? = datasource.loadDraftContent(draftDef)
	suspend fun reIdDraft(oldId: Int, newId: Int) = datasource.reIdDraft(oldId, newId)
	suspend fun reIdScene(oldId: Int, newId: Int) = datasource.reIdScene(oldId, newId)
	/** Stores a draft as the server holds it; null when no file can hold its name. Not marked for sync. */
	fun insertSyncDraft(draftEntity: ApiProjectEntity.SceneDraftEntity): DraftDef? =
		datasource.insertSyncDraft(draftEntity)

	/** Replaces a draft's text and marks it for sync. Returns false when the draft has no file. */
	suspend fun updateDraftContent(draftDef: DraftDef, content: String): Boolean {
		if (!datasource.updateDraftContent(draftDef, content)) return false
		if (syncJournal.isServerSynchronized() && !syncJournal.isEntityDirty(draftDef.id)) {
			syncJournal.markEntityAsDirty(draftDef.id)
		}
		return true
	}

	/** Deletes a draft without telling sync, for sync's own deletions. */
	fun deleteDraft(id: Int): Boolean = datasource.deleteDraft(id)

	/** Deletes a draft the writer removed, recording the deletion for sync. */
	suspend fun removeDraft(id: Int): Boolean {
		val deleted = datasource.deleteDraft(id)
		if (deleted) syncJournal.recordIdDeletion(id)
		return deleted
	}

	suspend fun saveDraft(sceneItem: SceneItem, draftName: String, content: String): DraftDef? {
		if (!SceneDraftsDatasource.validDraftName(draftName)) {
			Napier.w { "saveDraft failed, draftName failed validation" }
			return null
		}

		val newId = idAllocator.claimNextId()
		val newDraftTimestamp = clock.now()
		val newDef = DraftDef(
			id = newId,
			sceneId = sceneItem.id,
			draftTimestamp = newDraftTimestamp,
			draftName = draftName.trim()
		)

		return datasource.storeDraft(newDef, content)
	}
}
