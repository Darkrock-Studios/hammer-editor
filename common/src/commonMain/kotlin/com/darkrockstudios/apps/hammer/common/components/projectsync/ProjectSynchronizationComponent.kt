package com.darkrockstudios.apps.hammer.common.components.projectsync

import com.arkivanov.decompose.ComponentContext
import com.arkivanov.decompose.value.MutableValue
import com.arkivanov.decompose.value.Value
import com.arkivanov.decompose.value.getAndUpdate
import com.darkrockstudios.apps.hammer.*
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ApiSceneType
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData
import com.darkrockstudios.apps.hammer.base.image.ImageFormat
import com.darkrockstudios.apps.hammer.base.timeline.StoryCalendar
import com.darkrockstudios.apps.hammer.base.timeline.TimelineDateProblem
import com.darkrockstudios.apps.hammer.base.timeline.TimelineDef
import com.darkrockstudios.apps.hammer.base.timeline.TimelineEntityRules
import com.darkrockstudios.apps.hammer.base.timeline.TimelineMode
import com.darkrockstudios.apps.hammer.common.components.ProjectComponentBase
import com.darkrockstudios.apps.hammer.common.data.ClientMessage
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.drafts.SceneDraftRepository
import com.darkrockstudios.apps.hammer.common.data.drafts.SceneDraftsDatasource
import com.darkrockstudios.apps.hammer.common.data.drafts.toDraftDef
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaDatasource
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaRepository
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaService
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EntryError
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.ImagesRepository
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NoteError
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.projectInject
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataConflictBroker
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataRepository
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ValidationFailedException
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneEditorService
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.*
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers.ClientSceneSynchronizer
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineEventError
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineRepository
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.liveTimelines
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.timelineDef
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.timelineId
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.toApiEntity
import com.darkrockstudios.apps.hammer.common.data.toMsg
import com.darkrockstudios.apps.hammer.common.dependencyinjection.injectMainDispatcher
import io.github.aakira.napier.Napier
import korlibs.crypto.encoding.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.component.inject

class ProjectSynchronizationComponent(
	componentContext: ComponentContext,
	projectDef: ProjectDef,
	private val dismissSync: () -> Unit,
	private val reauthorize: () -> Unit,
) : ProjectComponentBase(projectDef, componentContext), ProjectSynchronization {

	private val mainDispatcher by injectMainDispatcher()

	private val globalSettingsStore: GlobalSettingsStore by inject()
	private val sceneEditorRepository: SceneEditorService by projectInject()
	private val encyclopediaService: EncyclopediaService by projectInject()
	private val notesRepository: NotesRepository by projectInject()
	private val timeLineRepository: TimeLineRepository by projectInject()
	private val sceneDraftRepository: SceneDraftRepository by projectInject()
	private val imagesRepository: ImagesRepository by projectInject()
	private val projectSynchronizer: ClientProjectSynchronizer by projectInject()
	private val sceneSynchronizer: ClientSceneSynchronizer by projectInject()
	private val projectDataConflictBroker: ProjectDataConflictBroker by projectInject()
	private val projectDataRepository: ProjectDataRepository by projectInject()

	private var syncJob: Job? = null
	private var conflictListenerJob: Job? = null

	private val _state = MutableValue(
		ProjectSynchronization.State()
	)
	override val state: Value<ProjectSynchronization.State> = _state

	init {
		conflictListenerJob = scope.launch {
			for (conflict in projectDataConflictBroker.conflicts) {
				val coverIds = listOfNotNull(conflict.local.coverImageId, conflict.server.coverImageId)
				val localImages = if (coverIds.isEmpty()) {
					emptyMap()
				} else {
					imagesRepository.findImageFiles(coverIds).associateBy { it.def.id }
				}
				withContext(mainDispatcher) {
					_state.getAndUpdate {
						it.copy(
							projectDataConflict = ProjectSynchronization.ProjectDataConflictState(
								local = conflict.local,
								server = conflict.server,
								serverHash = conflict.serverHash,
								localImages = localImages,
							),
							conflictTitle = Res.string.sync_conflict_project_data_title,
						)
					}
				}
			}
		}
	}

	private suspend fun updateSyncLog(log: SyncLogMessage?) {
		if (log != null) {
			Napier.log(log.level.toNapierLevel(), "ProjectSync", null, "${log.projectName} - ${log.message}")
			withContext(mainDispatcher) {
				_state.getAndUpdate {
					val existingLog = it.syncLog
					it.copy(
						syncLog = existingLog + log
					)
				}
			}
		}
	}

	private suspend fun onWaitingElsewhere(waiting: Boolean) {
		withContext(mainDispatcher) {
			_state.getAndUpdate { it.copy(waitingElsewhere = waiting) }
		}
	}

	private suspend fun updateSync(isSyncing: Boolean, progress: Float, log: SyncLogMessage? = null) {
		updateSyncLog(log)

		withContext(mainDispatcher) {
			_state.getAndUpdate {
				it.copy(
					isSyncing = isSyncing,
					syncProgress = progress
				)
			}
		}
	}

	override fun syncProject(onComplete: (Boolean) -> Unit) {
		syncJob?.cancel(CancellationException("Starting another sync"))
		syncJob = scope.launch {
			updateSync(true, 0f, syncLogI("Project Sync Started", projectDef))
			val success = projectSynchronizer.sync(
				onProgress = ::onSyncProgress,
				onLog = ::updateSyncLog,
				onConflict = ::onConflict,
				onComplete = ::onSyncComplete,
				onWaiting = ::onWaitingElsewhere,
				onUnauthorized = ::onUnauthorized
			)

			_state.getAndUpdate {
				it.copy(
					failed = !success
				)
			}

			// Auto-close dialog on success
			if (success && globalSettingsStore.globalSettings.autoCloseSyncDialog) {
				endSync()
			} else {
				if (!success) {
					showLog(true)
				}
			}

			onComplete(success)
		}
	}

	override fun resolveConflict(resolvedEntity: ApiProjectEntity): ProjectSynchronization.EntityMergeError? {
		val error = when (resolvedEntity) {
			is ApiProjectEntity.EncyclopediaEntryEntity -> {
				validateEncyclopediaEntry(resolvedEntity)
			}

			is ApiProjectEntity.NoteEntity -> {
				validateNoteEntity(resolvedEntity)
			}

			is ApiProjectEntity.SceneDraftEntity -> {
				validateSceneDraft(resolvedEntity)
			}

			is ApiProjectEntity.SceneEntity -> {
				validateScene(resolvedEntity)
			}

			is ApiProjectEntity.TimelineEventEntity -> {
				validateTimelineEventEntity(resolvedEntity)
			}

			is ApiProjectEntity.ImageEntity -> {
				validateImage(resolvedEntity)
			}
		}

		if (error == null) {
			projectSynchronizer.resolveConflict(resolvedEntity)

			_state.getAndUpdate {
				it.copy(
					entityConflict = null,
					conflictTitle = null,
				)
			}
		}

		return error
	}

	override fun resolveProjectDataConflict(resolved: ProjectData) {
		projectDataConflictBroker.resolve(resolved)
		_state.getAndUpdate {
			it.copy(
				projectDataConflict = null,
				conflictTitle = null,
			)
		}
	}

	override fun endSync() {
		scope.launch {
			syncJob = null
			withContext(mainDispatcher) {
				_state.getAndUpdate {
					it.copy(
						entityConflict = null,
						projectDataConflict = null,
						conflictTitle = null,
						isSyncing = false,
						syncProgress = 0f,
						syncLog = emptyList()
					)
				}

				dismissSync()
			}
		}
	}

	override fun cancelSync() {
		scope.launch {
			syncJob?.cancel(CancellationException("User canceled sync"))
			syncJob = null

			updateSyncLog(syncLogW("User canceled project sync", projectDef))

			withContext(mainDispatcher) {
				_state.getAndUpdate {
					it.copy(
						entityConflict = null,
						projectDataConflict = null,
						conflictTitle = null,
						isSyncing = false,
					)
				}
			}
		}
	}

	override fun showLog(show: Boolean) {
		_state.getAndUpdate {
			it.copy(
				showLog = show
			)
		}
	}

	override fun onUnauthorized() {
		_state.getAndUpdate {
			it.copy(
				isSyncing = false,
				failed = true,
				showLog = true
			)
		}

		scope.launch {
			updateSyncLog(syncLogW("Unauthorized: Please log in again", projectDef))
			withContext(mainDispatcher) {
				reauthorize()
			}
		}
	}

	override fun resolveEntryRef(id: Int) = encyclopediaService.findEntryDef(id)

	private suspend fun onSyncProgress(progress: Float, log: SyncLogMessage? = null) {
		Napier.d("Sync progress: $progress")
		updateSync(true, progress, log)
	}

	private suspend fun onConflict(serverEntity: ApiProjectEntity) {
		Napier.d("Sync conflict")

		when (serverEntity) {
			is ApiProjectEntity.SceneEntity -> onSceneConflict(serverEntity)
			is ApiProjectEntity.NoteEntity -> onNoteConflict(serverEntity)
			is ApiProjectEntity.TimelineEventEntity -> onTimelineEventConflict(serverEntity)
			is ApiProjectEntity.EncyclopediaEntryEntity -> onEncyclopediaEntryConflict(serverEntity)
			is ApiProjectEntity.SceneDraftEntity -> onSceneDraftConflict(serverEntity)
			is ApiProjectEntity.ImageEntity -> onImageConflict(serverEntity)
		}
	}

	private suspend fun onNoteConflict(serverEntity: ApiProjectEntity.NoteEntity) {
		val local = notesRepository.getNoteById(serverEntity.id)?.note
			?: error("Failed to get local note")

		val localEntity = ApiProjectEntity.NoteEntity(
			id = local.id,
			created = local.created,
			content = local.content,
			tags = local.tags,
			props = local.props,
		)

		withContext(mainDispatcher) {
			_state.getAndUpdate {
				it.copy(
					entityConflict = ProjectSynchronization.EntityConflict.NoteConflict(
						serverNote = serverEntity,
						clientNote = localEntity
					),
					conflictTitle = Res.string.sync_conflict_note_title
				)
			}
		}
	}

	private suspend fun onTimelineEventConflict(serverEntity: ApiProjectEntity.TimelineEventEntity) {
		val local = timeLineRepository.getTimelineEvent(serverEntity.id)
			?: error("Failed to get local timeline event")

		val localEntity = local.toApiEntity()
		// Loaded before the conflict is shown, so the non-suspend resolveConflict can read the calendars
		// and where the subject is placed.
		val projectData = projectDataRepository.load().data
		val subject = local.subject
		val subjectPlacedOn = if (local.kind.isPlacement && subject != null) {
			timeLineRepository.placementsOf(local.kind, subject)
				.filter { it.id != local.id }
				.mapTo(mutableSetOf()) { it.timelineId }
		} else {
			emptySet()
		}

		withContext(mainDispatcher) {
			_state.getAndUpdate {
				it.copy(
					entityConflict = ProjectSynchronization.EntityConflict.TimelineEventConflict(
						serverEvent = serverEntity,
						clientEvent = localEntity,
						liveTimelines = projectData.liveTimelines(),
						subjectPlacedOn = subjectPlacedOn,
					),
					conflictTitle = Res.string.sync_conflict_timeline_title
				)
			}
		}
	}

	private suspend fun onEncyclopediaEntryConflict(serverEntity: ApiProjectEntity.EncyclopediaEntryEntity) {
		val local = encyclopediaService.loadEntry(serverEntity.id).entry

		val localEntity = local.toApiEntity()
		val localImages = imagesRepository.findImageFiles(local.images + serverEntity.images)
			.associateBy { it.def.id }

		withContext(mainDispatcher) {
			_state.getAndUpdate {
				it.copy(
					entityConflict = ProjectSynchronization.EntityConflict.EncyclopediaEntryConflict(
						serverEntry = serverEntity,
						clientEntry = localEntity,
						localImages = localImages,
					),
					conflictTitle = Res.string.sync_conflict_encyclopedia_title
				)
			}
		}
	}

	private suspend fun onSceneDraftConflict(serverEntity: ApiProjectEntity.SceneDraftEntity) {
		val local = sceneDraftRepository.getDraftDef(serverEntity.id)
			?: error("Failed to get local note")
		val localContent = sceneDraftRepository.loadDraftContent(local)
			?: error("Failed to load local draft content")

		val localEntity = ApiProjectEntity.SceneDraftEntity(
			id = local.id,
			name = local.draftName,
			sceneId = local.sceneId,
			created = local.draftTimestamp,
			content = localContent
		)

		withContext(mainDispatcher) {
			_state.getAndUpdate {
				it.copy(
					entityConflict = ProjectSynchronization.EntityConflict.SceneDraftConflict(
						serverEntry = serverEntity,
						clientEntry = localEntity
					),
					conflictTitle = Res.string.sync_conflict_scene_draft_title
				)
			}
		}
	}

	private suspend fun onImageConflict(serverEntity: ApiProjectEntity.ImageEntity) {
		val local = imagesRepository.findImage(serverEntity.id)
			?: error("Failed to get local image")
		val localBytes = imagesRepository.loadImageBytes(local)
			?: error("Failed to read local image")

		val localEntity = ApiProjectEntity.ImageEntity(
			id = local.id,
			name = local.name,
			fileExtension = local.fileExtension,
			base64 = Base64.encode(localBytes, url = true),
		)

		withContext(mainDispatcher) {
			_state.getAndUpdate {
				it.copy(
					entityConflict = ProjectSynchronization.EntityConflict.ImageConflict(
						serverImage = serverEntity,
						clientImage = localEntity,
						clientImagePath = imagesRepository.getImagePath(local),
					),
					conflictTitle = Res.string.sync_conflict_image_title
				)
			}
		}
	}

	private suspend fun onSyncComplete(success: Boolean) {
		if (success) {
			updateSyncLog(syncLogI("Sync complete!", projectDef))
		}
		updateSync(false, 1f)
	}

	private suspend fun onSceneConflict(serverEntity: ApiProjectEntity.SceneEntity) {
		val localEntity = sceneSynchronizer.createEntityForId(serverEntity.id)

		withContext(mainDispatcher) {
			_state.getAndUpdate {
				it.copy(
					entityConflict = ProjectSynchronization.EntityConflict.SceneConflict(
						serverScene = serverEntity,
						clientScene = localEntity
					),
					conflictTitle = Res.string.sync_conflict_scene_title
				)
			}
		}
	}

	private fun validateNoteEntity(resolvedEntity: ApiProjectEntity.NoteEntity): ProjectSynchronization.EntityMergeError.NoteMergeError? {
		val error = notesRepository.validateNote(resolvedEntity.content, resolvedEntity.tags)
		return when (error) {
			NoteError.NONE -> null
			NoteError.EMPTY -> ProjectSynchronization.EntityMergeError.NoteMergeError(
				noteError = Res.string.notes_create_toast_empty.toMsg()
			)

			NoteError.TOO_LONG -> ProjectSynchronization.EntityMergeError.NoteMergeError(
				noteError = Res.string.notes_create_toast_too_long.toMsg()
			)

			NoteError.TAG_TOO_LONG -> ProjectSynchronization.EntityMergeError.NoteMergeError(
				noteError = Res.string.notes_create_toast_tag_too_long.toMsg()
			)
		}
	}

	private fun validateTimelineEventEntity(
		resolvedEntity: ApiProjectEntity.TimelineEventEntity,
	): ProjectSynchronization.EntityMergeError.TimelineEventMergeError? {
		val ruleProblem = TimelineEntityRules.problem(resolvedEntity)
		val tagError = if (timeLineRepository.validateTags(resolvedEntity.tags) == TimeLineEventError.NONE) {
			null
		} else {
			Res.string.timeline_create_toast_tag_too_long.toMsg()
		}
		val dateProblem = timelineDateProblem(resolvedEntity)
		val placedOn = (state.value.entityConflict as? ProjectSynchronization.EntityConflict.TimelineEventConflict)
			?.subjectPlacedOn.orEmpty()
		val placementTaken = (resolvedEntity.timeline ?: TimelineDef.MAIN_ID) in placedOn
		return if (ruleProblem != null || tagError != null || dateProblem != null || placementTaken) {
			ProjectSynchronization.EntityMergeError.TimelineEventMergeError(
				tagError = tagError,
				ruleProblem = ruleProblem,
				dateProblem = dateProblem,
				placementTaken = placementTaken,
			)
		} else {
			null
		}
	}

	/** A straggler, whose timeline is not live here, gets no date checks. */
	private fun timelineDateProblem(entity: ApiProjectEntity.TimelineEventEntity): TimelineDateProblem? {
		val data = projectDataRepository.state.value?.data ?: return null
		val def = data.timelineDef(entity.timeline ?: TimelineDef.MAIN_ID) ?: return null
		if (def.mode != TimelineMode.DATED) return null
		val calendar = def.calendar ?: return null
		return StoryCalendar.rangeProblem(calendar, entity.start, entity.end)
	}

	/**
	 * Whether [resolved] keeps the name one side of the shown conflict already has. Such a name is not
	 * held to the input limits, since sync stores names past them; it only has to fit in a file.
	 */
	private inline fun <reified T : ApiProjectEntity> keepsConflictName(resolved: T, nameOf: (T) -> String): Boolean {
		val conflict = state.value.entityConflict ?: return false
		val server = conflict.serverEntity as? T ?: return false
		val client = conflict.clientEntity as? T ?: return false
		if (server.id != resolved.id) return false
		val name = nameOf(resolved)
		return name == nameOf(server) || name == nameOf(client)
	}

	private fun validateEncyclopediaEntry(
		resolvedEntity: ApiProjectEntity.EncyclopediaEntryEntity,
	): ProjectSynchronization.EntityMergeError.EncyclopediaEntryMergeError? {
		val inputError = if (keepsConflictName(resolvedEntity) { it.name }) {
			EntryError.NONE
		} else {
			EncyclopediaRepository.validateEntryName(resolvedEntity.name)
		}
		val error = inputError.takeIf { it != EntryError.NONE }
			?: EncyclopediaDatasource.entryNameWriteProblem(
				resolvedEntity.id,
				EntryType.fromString(resolvedEntity.entryType),
				resolvedEntity.name,
			)
		val nameError = when (error) {
			EntryError.NONE -> return null
			EntryError.NAME_TOO_SHORT -> Res.string.encyclopedia_create_entry_toast_name_too_short.toMsg()
			EntryError.NAME_TOO_LONG -> ClientMessage.Resource(
				Res.string.encyclopedia_create_entry_toast_too_long,
				EncyclopediaRepository.MAX_NAME_SIZE,
			)
			else -> Res.string.encyclopedia_create_entry_toast_invalid_name.toMsg()
		}
		return ProjectSynchronization.EntityMergeError.EncyclopediaEntryMergeError(nameError = nameError)
	}

	private fun validateScene(resolvedEntity: ApiProjectEntity.SceneEntity): ProjectSynchronization.EntityMergeError.SceneMergeError? {
		if (!keepsConflictName(resolvedEntity) { it.name }) {
			val result = sceneEditorRepository.validateSceneName(resolvedEntity.name)
			if (!isSuccess(result)) {
				return ProjectSynchronization.EntityMergeError.SceneMergeError(
					nameError = result.displayMessage
						?: (result.exception as? ValidationFailedException)?.errorMessage?.toMsg()
				)
			}
		}
		val canWriteName = sceneEditorRepository.canWriteSyncedSceneName(
			name = resolvedEntity.name,
			id = resolvedEntity.id,
			order = resolvedEntity.order,
			parentId = resolvedEntity.path.lastOrNull(),
			isGroup = resolvedEntity.sceneType == ApiSceneType.Group,
			archived = resolvedEntity.archived,
		)
		return if (canWriteName) {
			null
		} else {
			ProjectSynchronization.EntityMergeError.SceneMergeError(
				nameError = Res.string.sync_conflict_scene_name_unwritable.toMsg()
			)
		}
	}

	private fun validateImage(resolvedEntity: ApiProjectEntity.ImageEntity): ProjectSynchronization.EntityMergeError.ImageMergeError? {
		val limitEncodedBytes = !keepsConflictName(resolvedEntity) { it.name }
		return if (ImageFormat.isValidName(resolvedEntity.name, limitEncodedBytes)) {
			null
		} else {
			ProjectSynchronization.EntityMergeError.ImageMergeError(
				nameError = Res.string.sync_conflict_image_name_invalid.toMsg()
			)
		}
	}

	private fun validateSceneDraft(resolvedEntity: ApiProjectEntity.SceneDraftEntity): ProjectSynchronization.EntityMergeError.SceneDraftMergeError? {
		val withinInputRules = keepsConflictName(resolvedEntity) { it.name } ||
			SceneDraftsDatasource.validDraftName(resolvedEntity.name)
		return if (withinInputRules && SceneDraftsDatasource.canWriteDraftName(resolvedEntity.toDraftDef())) {
			null
		} else {
			ProjectSynchronization.EntityMergeError.SceneDraftMergeError(
				nameError = Res.string.scene_draft_invalid_name.toMsg()
			)
		}
	}
}
