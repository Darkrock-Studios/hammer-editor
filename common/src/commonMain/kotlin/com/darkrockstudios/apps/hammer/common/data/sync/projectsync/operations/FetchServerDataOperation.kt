package com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations

import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.base.http.ApiErrorCode
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ProjectSynchronizationBegan
import com.darkrockstudios.apps.hammer.common.data.CResult
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataRepository
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.*
import com.darkrockstudios.apps.hammer.common.server.HttpFailureException
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import com.darkrockstudios.apps.hammer.common.util.StrRes
import com.darkrockstudios.apps.hammer.sync_log_account_project_adopt_conflict
import com.darkrockstudios.apps.hammer.sync_log_account_project_create_server_failure
import com.darkrockstudios.apps.hammer.sync_log_account_project_create_server_success
import com.darkrockstudios.apps.hammer.sync_log_account_project_deleted_elsewhere
import com.darkrockstudios.apps.hammer.sync_log_account_project_needs_account_sync
import com.darkrockstudios.apps.hammer.sync_log_server_data_loaded
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.time.Duration

class FetchServerDataOperation(
	projectDef: ProjectDef,
	private val globalSettingsStore: GlobalSettingsStore,
	private val serverProjectApi: ServerProjectApi,
	private val projectCreateResolver: ProjectCreateResolver,
	private val projectDataRepository: ProjectDataRepository,
	private val syncJournal: SyncJournal,
	private val strRes: StrRes,
) : SyncOperation(projectDef) {

	override suspend fun execute(
		state: SyncOperationState,
		onProgress: suspend (Float, SyncLogMessage?) -> Unit,
		onLog: OnSyncLog,
		onConflict: EntityConflictHandler<ApiProjectEntity>,
		onComplete: suspend (success: Boolean) -> Unit
	): CResult<SyncOperationState> {

		state as FetchLocalDataState

		var result = beginSync(state)

		// 410: the server has no record of this id (it lost the project, or never had it). Create it
		// under the local id and try once more.
		val firstFailure = result.exceptionOrNull()
		if (firstFailure is HttpFailureException && firstFailure.statusCode == HttpStatusCode.Gone) {
			val outcome = projectCreateResolver.createInOwnSession(projectDef)
			logCreateOutcome(outcome, projectDef, strRes, onLog)?.let { return CResult.failure(it) }

			// Whatever the journal says the server confirmed, this server project does not hold it.
			syncJournal.clearSyncBaseline()
			projectDataRepository.clearSyncBaseline()
			// The server compares the bags hashed before this, so a bag changed since stays unsent.
			state.clientSyncData = syncJournal.loadSyncData().copy(bagChangedAt = state.clientSyncData.bagChangedAt)
			result = beginSync(state)
		}

		return if (result.isSuccess) {
			onProgress(
				0.1f,
				syncLogI(strRes.get(Res.string.sync_log_server_data_loaded), projectDef)
			)

			val fetchServerDataStateState = FetchServerDataState.fromFetchLocalDataState(
				state,
				result.getOrThrow()
			)

			CResult.success(fetchServerDataStateState)
		} else {
			val failure = result.exceptionOrNull()
			if (failure is HttpFailureException && failure.error.errorCode == ApiErrorCode.PROJECT_SYNC_IN_PROGRESS) {
				// Another device or co-author holds the project. Not waited on here: the synchronizer
				// lets go of the project, waits, and starts the sync again with fresh local data.
				return CResult.failure(ProjectSyncBusyException(projectDef.name, failure.retryAfter))
			}
			CResult.failure(result.exceptionOrNull() ?: IllegalStateException("No exception"))
		}
	}

	// Ending the session is cleanup; whatever stopped the journal is rethrown.
	@Suppress("TooGenericExceptionCaught")
	private suspend fun beginSync(state: FetchLocalDataState): Result<ProjectSynchronizationBegan> {
		val userId = userId()
		return serverProjectApi.beginProjectSync(userId, projectDef.id, state.entityState, state.onlyNew).onSuccess { began ->
			// Journaled before anything can stop the sync, so its failure handling can end this session.
			state.clientSyncData = state.clientSyncData.copy(currentSyncId = began.syncId)
			try {
				syncJournal.update { it.copy(currentSyncId = began.syncId) }
			} catch (e: Exception) {
				// The failure handling ends the session the journal names, which is not this one.
				try {
					withContext(NonCancellable) {
						serverProjectApi.endProjectSync(userId, projectDef.id, began.syncId, null, null)
					}
				} catch (cleanup: Exception) {
					e.addSuppressed(cleanup)
				}
				throw e
			}
		}
	}

	private suspend fun userId(): Long {
		return globalSettingsStore.serverSettingsUpdates.first()?.userId
			?: throw IllegalStateException("Server settings missing")
	}
}

/**
 * Logs a [ProjectCreateResolver] outcome for project sync. Returns the error to fail the sync
 * with, or null when the project is on the server.
 */
internal suspend fun logCreateOutcome(
	outcome: ServerCreateOutcome,
	projectDef: ProjectDef,
	strRes: StrRes,
	onLog: OnSyncLog,
): Throwable? = when (outcome) {
	is ServerCreateOutcome.Created -> {
		if (!outcome.alreadyExisted) {
			onLog(
				syncLogI(
					strRes.get(Res.string.sync_log_account_project_create_server_success, projectDef.name),
					projectDef
				)
			)
		}
		null
	}

	ServerCreateOutcome.DeletedElsewhere -> {
		val message = strRes.get(Res.string.sync_log_account_project_deleted_elsewhere, projectDef.name)
		onLog(syncLogW(message, projectDef))
		ProjectDeletedElsewhereException(projectDef.name)
	}

	is ServerCreateOutcome.AdoptConflict -> {
		val message = strRes.get(
			Res.string.sync_log_account_project_adopt_conflict,
			projectDef.name,
			outcome.heldBy.name,
		)
		onLog(syncLogW(message, projectDef))
		ProjectAdoptConflictException(projectDef.name, outcome.heldBy.name)
	}

	ServerCreateOutcome.NeedsAccountSync -> {
		val message = strRes.get(Res.string.sync_log_account_project_needs_account_sync, projectDef.name)
		onLog(syncLogW(message, projectDef))
		ProjectNeedsAccountSyncException(projectDef.name)
	}

	ServerCreateOutcome.SharedProject -> ProjectNoLongerSharedException(projectDef.name)

	is ServerCreateOutcome.Failed -> {
		onLog(
			syncLogE(
				strRes.get(Res.string.sync_log_account_project_create_server_failure, projectDef.name),
				projectDef
			)
		)
		outcome.error
	}
}

/**
 * The server is syncing the project for another device or co-author. [retryAfter] is the least the
 * server asked us to wait, when it said. The local changes stay unsynced and go up on a later sync.
 */
class ProjectSyncBusyException(projectName: String, val retryAfter: Duration? = null) :
	SyncOperationException("Project is being synced by another device or co-author: $projectName")

class ProjectDeletedElsewhereException(projectName: String) :
	SyncOperationException("Project was deleted on another device: $projectName")

class ProjectAdoptConflictException(projectName: String, heldBy: String) :
	SyncOperationException("Server project matching $projectName by name is held by $heldBy")

/** The server no longer has a shared project for this account, which must not create it as its own. */
class ProjectNoLongerSharedException(projectName: String) :
	SyncOperationException("Project is no longer shared with this account: $projectName")

class ProjectNeedsAccountSyncException(projectName: String) :
	SyncOperationException("Project must be synced from the project list to settle its id: $projectName")
