package com.darkrockstudios.apps.hammer.common.data.sync.accountsync

import com.darkrockstudios.apps.hammer.*
import com.darkrockstudios.apps.hammer.base.GroupId
import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.base.http.ApiGroupDefinition
import com.darkrockstudios.apps.hammer.base.http.ApiProjectDefinition
import com.darkrockstudios.apps.hammer.common.data.CResult
import com.darkrockstudios.apps.hammer.common.data.ClientResult
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectRenameFailed
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.OnSyncLog
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectBaseline
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.syncAccLogE
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.syncAccLogI
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.throwIfSyncSessionInvalid
import com.darkrockstudios.apps.hammer.common.server.ServerProjectsApi
import com.darkrockstudios.apps.hammer.common.util.StrRes
import io.github.aakira.napier.Napier

/**
 * The names and placements of the projects both sides hold, reconciled by the three-way rule of
 * [reconcileProjectAttributes]. Every rename runs before any move. A project's baseline is recorded
 * in the [BaselineLedger] only once every action it needed succeeded.
 */
class ProjectAttributeSyncPhase(
	private val projectsRepository: ProjectsRepository,
	private val serverProjectsApi: ServerProjectsApi,
	private val strRes: StrRes,
) {
	private val placer = LocalProjectPlacer(projectsRepository, strRes)

	/**
	 * The projects left with an action that failed. [renames] are those of them whose name on the
	 * server is still the old one.
	 */
	class Unsettled(val projects: Set<ProjectId>, val renames: Set<ProjectId>)

	suspend fun reconcile(
		syncId: String,
		serverProjects: Collection<ApiProjectDefinition>,
		serverGroups: Collection<ApiGroupDefinition>,
		baselines: Map<ProjectId, ProjectBaseline>,
		excluded: Set<ProjectId>,
		ledger: BaselineLedger,
		onLog: OnSyncLog,
		onUnauthorized: suspend () -> Unit,
	): Unsettled {
		val tree = projectsRepository.getProjectTree()
		val plans = reconcileProjectAttributes(
			local = tree.projects,
			placement = tree.placement,
			server = serverProjects,
			baselines = baselines,
			excluded = excluded,
			confirmedGroupIds = ledger.confirmedGroupIds,
		)

		val current = mutableMapOf<ProjectId, ProjectDef>()
		val failed = mutableSetOf<ProjectId>()
		val failedServerRenames = mutableSetOf<ProjectId>()

		// Recorded as each project finishes: a dead session later in the pass must not drop what the server took.
		fun settle(plan: ProjectReconciliation) {
			if (plan.local.id !in failed) plan.baseline?.let { ledger.recordProject(plan.local.id, it) }
		}

		plans.forEach { plan ->
			val id = plan.local.id
			plan.actions.forEach { action ->
				val ok = when (action) {
					is ProjectAttributeAction.RenameOnServer -> renameOnServer(id, action.name, syncId, onLog, onUnauthorized)
						.also { renamed -> if (!renamed) failedServerRenames += id }

					is ProjectAttributeAction.RenameLocally -> renameLocally(plan.local, action.name, onLog)
						?.also { current[id] = it } != null

					else -> true
				}
				if (!ok) failed += id
			}
			if (plan.actions.none { it.isMove() }) settle(plan)
		}

		val serverGroupsById = serverGroups.associateBy { it.uuid }
		plans.forEach { plan ->
			val id = plan.local.id
			// A rename that failed (e.g. in use) means a move would fail the same way; skip it and
			// keep the id unsettled.
			if (id in failed) return@forEach
			val def = current[id] ?: plan.local
			plan.actions.forEach { action ->
				val ok = when (action) {
					is ProjectAttributeAction.MoveOnServer -> moveOnServer(def, action.groupId, syncId, onLog, onUnauthorized)
					is ProjectAttributeAction.MoveLocally -> {
						val target = tree.nearestLocalGroup(action.groupId, serverGroupsById)
						placer.place(def, tree.placement[id], target, action.groupId, onLog)
					}

					else -> true
				}
				if (!ok) failed += id
			}
			if (plan.actions.any { it.isMove() }) settle(plan)
		}
		return Unsettled(failed, failedServerRenames)
	}

	private suspend fun renameOnServer(
		id: ProjectId,
		name: String,
		syncId: String,
		onLog: OnSyncLog,
		onUnauthorized: suspend () -> Unit,
	): Boolean {
		val result = serverProjectsApi.renameProject(id, syncId, name)
		val error = result.exceptionOrNull() ?: run {
			onLog(syncAccLogI(strRes.get(Res.string.sync_log_account_project_rename_server_success, name)))
			return true
		}
		error.throwIfSyncSessionInvalid()
		Napier.e("Failed to rename project on server: ${id.id}", error)
		onLog(syncAccLogE(strRes.get(Res.string.sync_log_account_project_rename_server_failure, name)))
		if (error.isAuthenticationFailure()) onUnauthorized()
		return false
	}

	/** The renamed project, or null when it could not be renamed. */
	private suspend fun renameLocally(def: ProjectDef, name: String, onLog: OnSyncLog): ProjectDef? {
		val result = projectsRepository.renameProject(def, name, limitEncodedBytes = false)
		if (isSuccess(result)) {
			onLog(syncAccLogI(strRes.get(Res.string.sync_log_account_project_rename_client_from_server_success, name)))
			return result.data
		}
		if (result.isInUse()) {
			placer.logInUse(def, onLog)
		} else {
			onLog(syncAccLogE(strRes.get(Res.string.sync_log_account_project_rename_client_from_server_failure, def.name)))
		}
		return null
	}

	private suspend fun moveOnServer(
		def: ProjectDef,
		groupId: GroupId?,
		syncId: String,
		onLog: OnSyncLog,
		onUnauthorized: suspend () -> Unit,
	): Boolean {
		val result = serverProjectsApi.moveProject(def.id, groupId, syncId)
		val error = result.exceptionOrNull() ?: run {
			onLog(syncAccLogI(strRes.get(Res.string.sync_log_account_project_move_server_success, def.name)))
			return true
		}
		error.throwIfSyncSessionInvalid()
		Napier.e("Failed to move project on server: ${def.name}", error)
		onLog(syncAccLogE(strRes.get(Res.string.sync_log_account_project_move_server_failure, def.name)))
		if (error.isAuthenticationFailure()) onUnauthorized()
		return false
	}
}

private fun ProjectAttributeAction.isMove(): Boolean =
	this is ProjectAttributeAction.MoveOnServer || this is ProjectAttributeAction.MoveLocally

internal fun CResult<*>.isInUse(): Boolean =
	((this as? ClientResult.Failure<*>)?.exception as? ProjectRenameFailed)?.reason ==
		ProjectRenameFailed.Reason.ProjectInUse
