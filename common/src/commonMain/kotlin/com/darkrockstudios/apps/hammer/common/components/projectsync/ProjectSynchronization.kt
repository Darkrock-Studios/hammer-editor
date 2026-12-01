package com.darkrockstudios.apps.hammer.common.components.projectsync

import com.arkivanov.decompose.value.Value
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData
import com.darkrockstudios.apps.hammer.base.timeline.TimelineDateProblem
import com.darkrockstudios.apps.hammer.base.timeline.TimelineDef
import com.darkrockstudios.apps.hammer.base.timeline.TimelineRuleProblem
import com.darkrockstudios.apps.hammer.common.data.Msg
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryDef
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.image.ImageFile
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogMessage
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import org.jetbrains.compose.resources.StringResource

interface ProjectSynchronization {
	val state: Value<State>

	fun syncProject(onComplete: (Boolean) -> Unit)
	fun resolveConflict(resolvedEntity: ApiProjectEntity): EntityMergeError?
	fun resolveProjectDataConflict(resolved: ProjectData)
	fun endSync()
	fun cancelSync()
	fun showLog(show: Boolean)
	fun onUnauthorized()

	/**
	 * Resolves an encyclopedia entry id to its local [EntryDef], or null if this
	 * client doesn't have the entry yet (sync ordering can deliver scene metadata
	 * referencing an entry before the entry itself arrives, or after it was
	 * deleted locally). The conflict UI uses this to render reference chips
	 * with names when possible and an "Unknown #id" fallback otherwise.
	 */
	fun resolveEntryRef(id: Int): EntryDef?

	data class State(
		val syncProgress: Float = 0f,
		val entityConflict: EntityConflict<*>? = null,
		val projectDataConflict: ProjectDataConflictState? = null,
		val conflictTitle: StringResource? = null,
		val showLog: Boolean = false,
		val failed: Boolean = false,
		val syncLog: List<SyncLogMessage> = emptyList(),
		val isSyncing: Boolean = false,
		/** Waiting for another device or co-author to finish syncing the project before trying again. */
		val waitingElsewhere: Boolean = false,
	)

	data class ProjectDataConflictState(
		val local: ProjectData,
		val server: ProjectData,
		val serverHash: String,
		/** Either side's cover image, when this device has it. */
		val localImages: Map<Int, ImageFile> = emptyMap(),
	)

	sealed class EntityConflict<T : ApiProjectEntity>(
		val serverEntity: T,
		val clientEntity: T
	) {
		class SceneConflict(
			serverScene: ApiProjectEntity.SceneEntity,
			clientScene: ApiProjectEntity.SceneEntity
		) : EntityConflict<ApiProjectEntity.SceneEntity>(serverScene, clientScene)

		class NoteConflict(
			serverNote: ApiProjectEntity.NoteEntity,
			clientNote: ApiProjectEntity.NoteEntity
		) : EntityConflict<ApiProjectEntity.NoteEntity>(serverNote, clientNote)

		class TimelineEventConflict(
			serverEvent: ApiProjectEntity.TimelineEventEntity,
			clientEvent: ApiProjectEntity.TimelineEventEntity,
			/** This device's live timelines, main first, for naming each side's timeline. */
			val liveTimelines: List<TimelineDef> = listOf(TimelineDef.DEFAULT),
			/** For a placement, the timelines (main spelled out) where another local event places its subject. */
			val subjectPlacedOn: Set<String> = emptySet(),
		) : EntityConflict<ApiProjectEntity.TimelineEventEntity>(serverEvent, clientEvent)

		class EncyclopediaEntryConflict(
			serverEntry: ApiProjectEntity.EncyclopediaEntryEntity,
			clientEntry: ApiProjectEntity.EncyclopediaEntryEntity,
			/**
			 * The images either side lists that are on this device, by id. A server-side id may be
			 * missing when that image has not been downloaded.
			 */
			val localImages: Map<Int, ImageFile> = emptyMap(),
		) : EntityConflict<ApiProjectEntity.EncyclopediaEntryEntity>(serverEntry, clientEntry)

		class SceneDraftConflict(
			serverEntry: ApiProjectEntity.SceneDraftEntity,
			clientEntry: ApiProjectEntity.SceneDraftEntity
		) : EntityConflict<ApiProjectEntity.SceneDraftEntity>(serverEntry, clientEntry)

		class ImageConflict(
			serverImage: ApiProjectEntity.ImageEntity,
			clientImage: ApiProjectEntity.ImageEntity,
			/** The local image file, for display without decoding the base64 copy. */
			val clientImagePath: HPath,
		) : EntityConflict<ApiProjectEntity.ImageEntity>(serverImage, clientImage)
	}

	sealed class EntityMergeError {
		class SceneMergeError(
			val nameError: Msg? = null,
		) : EntityMergeError()

		class NoteMergeError(
			val noteError: Msg? = null,
		) : EntityMergeError()

		class TimelineEventMergeError(
			val tagError: Msg? = null,
			val ruleProblem: TimelineRuleProblem? = null,
			/** Only checked when the event's timeline is live and DATED, against its calendar. */
			val dateProblem: TimelineDateProblem? = null,
			/** The resolved timeline already holds another placement of the same subject. */
			val placementTaken: Boolean = false,
		) : EntityMergeError()

		class EncyclopediaEntryMergeError(
			val nameError: Msg? = null,
			val contentError: Msg? = null,
		) : EntityMergeError()

		class SceneDraftMergeError(
			val nameError: Msg? = null,
		) : EntityMergeError()

		class ImageMergeError(
			val nameError: Msg? = null,
		) : EntityMergeError()
	}
}
