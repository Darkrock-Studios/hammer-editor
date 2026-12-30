package com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations

import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectDataDto
import com.darkrockstudios.apps.hammer.base.http.synchronizer.ProjectDataConflictException
import com.darkrockstudios.apps.hammer.base.http.synchronizer.ProjectDataHasher
import com.darkrockstudios.apps.hammer.common.data.CResult
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataConflict
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataConflictBroker
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataRepository
import com.darkrockstudios.apps.hammer.common.data.projectdata.StoredProjectData
import com.darkrockstudios.apps.hammer.common.data.projectdata.differsOutsideAutoMerged
import com.darkrockstudios.apps.hammer.common.data.projectdata.withAutoMerged
import com.darkrockstudios.apps.hammer.common.data.projectdata.withBoardsFrom
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.EntityConflictHandler
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.IdConflictResolutionState
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.OnSyncLog
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogMessage
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncOperationState
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncStatisticsRefresher
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.syncLogE
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.syncLogI
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.syncLogW
import com.darkrockstudios.apps.hammer.common.server.ProjectDataApi
import io.github.aakira.napier.Napier

/**
 * A non-conflict server error fails the whole sync — unlike writing-activity sync,
 * the data is user-authored and silent loss is unacceptable.
 *
 * A conflict confined to [ProjectData.dictionaryWords], timeline deletions and boards is merged here
 * ([withAutoMerged]) and never reaches the resolver, nor does one where only the boards changed on one
 * side since the last sync. Any other conflicting field still goes through the broker.
 */
class ProjectDataSyncOperation(
	projectDef: ProjectDef,
	private val repository: ProjectDataRepository,
	private val api: ProjectDataApi,
	private val broker: ProjectDataConflictBroker,
	private val globalSettingsStore: GlobalSettingsStore,
	private val syncStatisticsRefresher: SyncStatisticsRefresher,
) : SyncOperation(projectDef) {

	override suspend fun execute(
		state: SyncOperationState,
		onProgress: suspend (Float, SyncLogMessage?) -> Unit,
		onLog: OnSyncLog,
		onConflict: EntityConflictHandler<ApiProjectEntity>,
		onComplete: suspend (success: Boolean) -> Unit,
	): CResult<SyncOperationState> {
		state as IdConflictResolutionState

		// A lite sync has no one to answer a conflict, so project data waits for the next full sync.
		if (state.onlyNew) return CResult.success(state)

		val userId = globalSettingsStore.userIdOrThrow()
		val projectId = projectDef.id

		val getResult = api.getProjectData(userId, projectId)
		val serverDto: ProjectDataDto? = getResult.getOrElse { error ->
			onLog(syncLogE("Project data sync: failed to load remote: ${error.message}", projectDef))
			return CResult.failure(error)
		}

		val stored = repository.load()
		val localHash = ProjectDataHasher.hash(stored.data)
		val lastSyncedHash = stored.lastSyncedHash
		// A never-synced project baselines against the default-data hash, matching what the server
		// holds for it. Without this, a fresh download (default local data, null lastSyncedHash)
		// looks like a local edit and gets pushed, colliding with the server's real settings.
		val baseline = lastSyncedHash ?: ProjectDataHasher.hash(ProjectData())

		val onlyBoardsChanged =
			ProjectDataHasher.hashSettings(stored.data) == (stored.lastSyncedSettingsHash ?: baseline)

		val synced = when {
			serverDto == null -> {
				if (stored.data == ProjectData()) return CResult.success(state)
				upload(userId, projectId, stored, stored.data, originalHash = null, onLog)
			}
			serverDto.hash == localHash -> {
				if (lastSyncedHash != serverDto.hash) {
					storeFromSync(serverDto.data, serverDto.hash, snapshot = stored.data)
				}
				onLog(syncLogI("Project data already in sync", projectDef))
				true
			}
			baseline == localHash || onlyBoardsChanged ->
				takeServerSettings(userId, projectId, stored.data, serverDto, onLog)

			else -> {
				// A file an older app has rewritten lost its boards but kept the hash it synced with them, so
				// the server would accept their loss.
				val data = stored.data.withBoardsFrom(serverDto.data)
				upload(userId, projectId, stored, data, originalHash = lastSyncedHash, onLog)
			}
		}
		return if (synced) CResult.success(state) else CResult.failure(Exception("Project data sync failed"))
	}

	/**
	 * For settings unchanged here, boards aside: takes the [server]'s settings with both sides' boards,
	 * and uploads the result when the server lacks some of the boards.
	 */
	private suspend fun takeServerSettings(
		userId: Long,
		projectId: ProjectId,
		local: ProjectData,
		server: ProjectDataDto,
		onLog: OnSyncLog,
		retryOnConflict: Boolean = true,
	): Boolean {
		val merged = server.data.withBoardsFrom(local)
		val mergedHash = ProjectDataHasher.hash(merged)
		val readHash = ProjectDataHasher.hash(server.data)
		if (mergedHash == readHash || readHash != server.hash) {
			// Record the hash of the data as THIS build stored it, not the server row's hash.
			// When the row carries a field a newer build added, our typed decode stripped it;
			// recording the server hash would make the stored copy look locally edited, and the
			// next sync would upload it, deleting the newer field server-side. With the stored
			// hash, an out-of-date device just keeps fast-forwarding harmlessly. Boards such a row
			// lacks stay here for the same reason, until a build that can read it uploads them.
			storeFromSync(merged, mergedHash, snapshot = local)
			onLog(syncLogI("Project data updated from server", projectDef))
			return true
		}

		val result = api.uploadProjectData(userId, projectId, merged, originalHash = server.hash)
		val success = result.getOrNull()
		if (success != null) {
			storeFromSync(success.data, success.hash, snapshot = local)
			onLog(syncLogI("Project data synced", projectDef))
			return true
		}

		val error = result.exceptionOrNull()
		if (error is ProjectDataConflictException && retryOnConflict) {
			val newer = ProjectDataDto(error.conflict.server, error.conflict.serverHash)
			return takeServerSettings(userId, projectId, local, newer, onLog, retryOnConflict = false)
		}
		logUploadFailure(error, onLog)
		return false
	}

	private suspend fun logUploadFailure(error: Throwable?, onLog: OnSyncLog) {
		Napier.e("Project data upload failed", error)
		onLog(syncLogE("Project data upload failed: ${error?.message}", projectDef))
	}

	/** Stores what the server holds, marking the statistics stale first when the word count goal changes. */
	private suspend fun storeFromSync(data: ProjectData, lastSyncedHash: String, snapshot: ProjectData) {
		if (data.wordCountGoal != snapshot.wordCountGoal) syncStatisticsRefresher.goalChanged()
		repository.updateFromSync(data, lastSyncedHash, snapshot = snapshot)
	}

	/** Uploads [data], made from what is [stored], and settles a conflict over it. */
	private suspend fun upload(
		userId: Long,
		projectId: ProjectId,
		stored: StoredProjectData,
		data: ProjectData,
		originalHash: String?,
		onLog: OnSyncLog,
	): Boolean {
		val result = api.uploadProjectData(userId, projectId, data, originalHash)
		val success = result.getOrNull()
		if (success != null) {
			storeFromSync(success.data, success.hash, snapshot = stored.data)
			onLog(syncLogI("Project data synced", projectDef))
			return true
		}

		val error = result.exceptionOrNull()
		val conflict = error as? ProjectDataConflictException
		if (conflict == null) {
			logUploadFailure(error, onLog)
			return false
		}

		val server = conflict.conflict.server
		val serverHash = conflict.conflict.serverHash
		val resolved = when {
			onlyBoardsChangedThere(stored, server, serverHash) -> {
				onLog(syncLogI("Project data conflict: boards merged", projectDef))
				data.withBoardsFrom(server)
			}
			data.differsOutsideAutoMerged(server) -> {
				onLog(syncLogW("Project data conflict detected", projectDef))
				broker.reportConflict(ProjectDataConflict(local = data, server = server, serverHash = serverHash))
				broker.awaitResolution()
			}
			else -> {
				onLog(syncLogI("Project data conflict: dictionary words, timeline deletions and boards merged", projectDef))
				data.withAutoMerged(server)
			}
		}

		val resolveResult = api.uploadProjectData(
			userId = userId,
			projectId = projectId,
			data = resolved,
			originalHash = serverHash,
		)
		val resolvedDto = resolveResult.getOrNull()
		if (resolvedDto == null) {
			val resolveError = resolveResult.exceptionOrNull()
			Napier.e("Project data conflict resolution failed", resolveError)
			onLog(syncLogE("Project data conflict resolution failed: ${resolveError?.message}", projectDef))
			return false
		}
		storeFromSync(resolvedDto.data, resolvedDto.hash, snapshot = stored.data)
		onLog(syncLogI("Project data synced", projectDef))
		return true
	}

	/**
	 * Never true without a baseline: a restored project checks its settings against the server's. Nor for a
	 * row whose hash this build can't reproduce, which may hold a newer change it can't see.
	 */
	private fun onlyBoardsChangedThere(stored: StoredProjectData, server: ProjectData, serverHash: String): Boolean {
		val syncedSettingsHash = stored.lastSyncedSettingsHash ?: stored.lastSyncedHash
		return ProjectDataHasher.hashSettings(server) == syncedSettingsHash &&
			ProjectDataHasher.hash(server) == serverHash
	}
}
