package com.darkrockstudios.apps.hammer.common.data.notesrepository

import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.isProjectOpenForEditing
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ClientProjectSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogMessage
import com.darkrockstudios.apps.hammer.common.data.temporaryProjectTask
import com.darkrockstudios.apps.hammer.common.util.NetworkConnectivity
import io.github.aakira.napier.Napier
import org.koin.core.component.KoinComponent
import org.koin.core.parameter.parametersOf
import org.koin.core.scope.Scope

/** Saves a note captured outside the editor (the home screen widget), then sends new entities up when it can. */
class QuickNoteCaptureUseCase(
	private val projectsRepository: ProjectsRepository,
	private val networkConnectivity: NetworkConnectivity,
	private val globalSettingsStore: GlobalSettingsStore,
) : KoinComponent {

	/** Returns whether the note was saved. */
	suspend operator fun invoke(projectDef: ProjectDef, noteText: String): Boolean {
		var saved = false
		temporaryProjectTask(projectDef) { projectScope ->
			val notesRepository: NotesRepository = projectScope.get { parametersOf(projectDef) }
			val result = notesRepository.createNote(noteText)
			Napier.d { "Note create in proj: ${projectDef.name} result: $result" }

			saved = isSuccess(result)
			if (saved) syncNewEntities(projectDef, projectScope)
		}
		return saved
	}

	private suspend fun syncNewEntities(projectDef: ProjectDef, projectScope: Scope) {
		// The editor does not hold off for a sync, and an edit saved while one runs loses its dirty mark.
		if (isProjectOpenForEditing(projectDef)) {
			Napier.i { "${projectDef.name} is open in an editor; the note goes up with its next sync." }
			return
		}
		if (!networkConnectivity.hasActiveConnection()) {
			Napier.i { "No internet connection, won't sync right now." }
			return
		}

		if (!globalSettingsStore.hasServer || !projectsRepository.isSyncEnabled(projectDef)) return

		val synchronizer: ClientProjectSynchronizer = projectScope.get()
		val success = synchronizer.sync(
			onProgress = { _, log -> log?.let(::logSync) },
			onLog = ::logSync,
			onConflict = { _ -> Napier.e { "Error: Conflict on new only sync" } },
			onComplete = { Napier.d { "Sync Complete for Project: ${projectDef.name}" } },
			onUnauthorized = { Napier.e { "Error: Must reauthenticate with server." } },
			onlyNew = true,
		)
		Napier.i { "Sync Success: $success" }
	}

	private fun logSync(log: SyncLogMessage) {
		Napier.log(log.level.toNapierLevel(), "ProjectSync", null, "${log.projectName} - ${log.message}")
	}
}
