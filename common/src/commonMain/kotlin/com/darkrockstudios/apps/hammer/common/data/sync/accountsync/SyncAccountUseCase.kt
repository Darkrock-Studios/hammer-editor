package com.darkrockstudios.apps.hammer.common.data.sync.accountsync

import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.base.http.storyideas.StoryIdea
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataConflictBroker
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.common.data.sync.ideassync.IdeaConflict
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ClientProjectSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogMessage
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.syncAccLogI
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.syncLogE
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.syncLogI
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.syncLogW
import com.darkrockstudios.apps.hammer.common.data.temporaryProjectTask
import com.darkrockstudios.apps.hammer.common.util.StrRes
import com.darkrockstudios.apps.hammer.sync_log_begin_account
import com.darkrockstudios.apps.hammer.sync_log_begin_project
import com.darkrockstudios.apps.hammer.sync_log_begin_projects
import com.darkrockstudios.apps.hammer.sync_log_project_conflict
import com.darkrockstudios.apps.hammer.sync_log_project_failed
import com.darkrockstudios.apps.hammer.sync_log_project_unchanged
import io.github.aakira.napier.Napier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import org.koin.core.component.KoinComponent
import org.koin.core.parameter.parametersOf

enum class ProjectSyncOutcome {
	Success,

	/** The change probe confirmed nothing to transfer. */
	Unchanged,
	NeedsResolution,
	Failed,

	/** Excluded by the caller's project filter, or sync is off for the project on this device. */
	Skipped,
}

data class SyncAccountResult(
	val accountSuccess: Boolean,
	val ideasSuccess: Boolean,
	/** Keyed by project name. */
	val projects: Map<String, ProjectSyncOutcome>,
) {
	val allSuccess: Boolean
		get() = accountSuccess && ideasSuccess && projects.values.none {
			it == ProjectSyncOutcome.Failed || it == ProjectSyncOutcome.NeedsResolution
		}
}

interface SyncAccountListener {
	suspend fun onLog(message: SyncLogMessage)

	/**
	 * The local projects that sync, reported before account sync and again after it. A project
	 * with sync off on this device is never reported to the listener.
	 */
	suspend fun onProjectsDiscovered(projects: List<ProjectDef>)

	/** The project is syncing; [progress] is null until the synchronizer reports some. */
	suspend fun onProjectProgress(projectDef: ProjectDef, progress: Float?)

	suspend fun onProjectOutcome(projectDef: ProjectDef, outcome: ProjectSyncOutcome)

	suspend fun onUnauthorized()

	/** Returns the resolved idea, or null to leave the conflict unresolved. */
	suspend fun onIdeaConflict(conflict: IdeaConflict): StoryIdea? = null
}

/**
 * Syncs the account, then every synced project the filter admits, in parallel. Per-project
 * failures are reported as outcomes; failures outside a project propagate to the caller. A project
 * with sync off on this device is left out of every phase, see [ProjectsRepository.isSyncEnabled].
 */
class SyncAccountUseCase(
	private val projectsRepository: ProjectsRepository,
	private val accountSynchronizer: ClientAccountSynchronizer,
	private val syncLock: AccountSyncLock,
	private val strRes: StrRes,
) : KoinComponent {

	/** Waits for any account sync already running in this process, then syncs. */
	suspend fun execute(
		listener: SyncAccountListener,
		projectFilter: suspend (ProjectDef) -> Boolean = { true },
	): SyncAccountResult = syncLock.mutex.withLock { sync(listener, projectFilter) }

	/** Syncs, or returns null at once if an account sync is already running in this process. */
	suspend fun executeIfIdle(
		listener: SyncAccountListener,
		projectFilter: suspend (ProjectDef) -> Boolean = { true },
	): SyncAccountResult? {
		if (!syncLock.mutex.tryLock()) return null
		return try {
			sync(listener, projectFilter)
		} finally {
			syncLock.mutex.unlock()
		}
	}

	private suspend fun sync(
		listener: SyncAccountListener,
		projectFilter: suspend (ProjectDef) -> Boolean,
	): SyncAccountResult {
		val (initialProjects, initialExcluded) = syncingProjects()
		listener.onProjectsDiscovered(initialProjects)

		listener.onLog(syncAccLogI(strRes.get(Res.string.sync_log_begin_account)))

		var ideasSuccess = true
		val accountSuccess = accountSynchronizer.syncProjects(
			onLog = listener::onLog,
			onUnauthorized = listener::onUnauthorized,
			onIdeaConflict = listener::onIdeaConflict,
			onIdeasSyncResult = { ideasSuccess = it },
		)

		yield()

		if (!accountSuccess) {
			initialProjects.forEach { listener.onProjectOutcome(it, ProjectSyncOutcome.Failed) }
			return SyncAccountResult(
				accountSuccess = false,
				ideasSuccess = ideasSuccess,
				projects = initialExcluded.associate { it.name to ProjectSyncOutcome.Skipped } +
					initialProjects.associate { it.name to ProjectSyncOutcome.Failed },
			)
		}

		listener.onLog(syncAccLogI(strRes.get(Res.string.sync_log_begin_projects)))

		// Account sync may have created or removed local projects.
		val (projects, excluded) = syncingProjects()
		listener.onProjectsDiscovered(projects)

		val outcomes = excluded.associateTo(mutableMapOf()) { it.name to ProjectSyncOutcome.Skipped }
		val (candidates, skipped) = projects.partition { projectFilter(it) }
		skipped.forEach { projectDef ->
			outcomes[projectDef.name] = ProjectSyncOutcome.Skipped
			listener.onProjectOutcome(projectDef, ProjectSyncOutcome.Skipped)
		}

		val unchangedProjectIds = accountSynchronizer.probeUnchangedProjects(candidates)

		val synced = coroutineScope {
			candidates.map { projectDef ->
				async {
					val outcome = if (projectDef.id in unchangedProjectIds) {
						listener.onLog(syncLogI(strRes.get(Res.string.sync_log_project_unchanged), projectDef))
						ProjectSyncOutcome.Unchanged
					} else {
						syncProjectSafely(projectDef, listener)
					}
					listener.onProjectOutcome(projectDef, outcome)
					projectDef.name to outcome
				}
			}.awaitAll()
		}
		outcomes.putAll(synced)

		return SyncAccountResult(
			accountSuccess = true,
			ideasSuccess = ideasSuccess,
			projects = outcomes,
		)
	}

	/** The local projects that sync, then those with sync off on this device. */
	private fun syncingProjects(): Pair<List<ProjectDef>, List<ProjectDef>> =
		// A project the migration left at its old version would sync files it has not yet moved.
		projectsRepository.getProjects().filter(projectsRepository::isUpgraded).partition(projectsRepository::isSyncEnabled)

	private suspend fun syncProjectSafely(
		projectDef: ProjectDef,
		listener: SyncAccountListener,
	): ProjectSyncOutcome {
		return try {
			listener.onProjectProgress(projectDef, null)
			syncProject(projectDef, listener)
		} catch (e: CancellationException) {
			throw e
		} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
			Napier.e("Project sync failed for ${projectDef.name}", e)
			listener.onLog(
				syncLogE(
					strRes.get(Res.string.sync_log_project_failed, e.message ?: "Unknown error"),
					projectDef
				)
			)
			ProjectSyncOutcome.Failed
		}
	}

	private suspend fun syncProject(
		projectDef: ProjectDef,
		listener: SyncAccountListener,
	): ProjectSyncOutcome {
		listener.onLog(syncLogI(strRes.get(Res.string.sync_log_begin_project, projectDef.name), projectDef))

		var success = false
		var conflicted = false

		suspend fun reportConflict() {
			listener.onLog(
				syncLogW(strRes.get(Res.string.sync_log_project_conflict, projectDef.name), projectDef)
			)
			conflicted = true
		}

		try {
			temporaryProjectTask(projectDef) { projScope ->
				val synchronizer: ClientProjectSynchronizer =
					projScope.get { parametersOf(projectDef) }
				val conflictBroker: ProjectDataConflictBroker =
					projScope.get { parametersOf(projectDef) }

				coroutineScope {
					// Bulk account sync has no interactive resolver. A project-data conflict reports
					// to the broker and waits on resolutions forever, leaving the project stuck
					// "Syncing". Watch for it and abort so the project stops instead of hanging.
					val conflictWatcher = launch {
						for (conflict in conflictBroker.conflicts) {
							reportConflict()
							conflictBroker.abort()
						}
					}

					try {
						success = synchronizer.sync(
							onProgress = { progress, message ->
								listener.onProjectProgress(projectDef, progress)
								if (message != null) listener.onLog(message)
							},
							onLog = listener::onLog,
							onConflict = {
								reportConflict()
								throw IllegalStateException("Entity conflict must be handled by Project sync")
							},
							onComplete = {},
							onUnauthorized = listener::onUnauthorized,
						)
					} finally {
						conflictWatcher.cancel()
					}
				}
			}
		} catch (e: CancellationException) {
			throw e
		} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
			// A conflict aborts the entity sync by throwing; that's a resolvable state, not a failure.
			if (!conflicted) throw e
		}

		return when {
			success -> ProjectSyncOutcome.Success
			conflicted -> ProjectSyncOutcome.NeedsResolution
			else -> ProjectSyncOutcome.Failed
		}
	}
}
