package com.darkrockstudios.apps.hammer.common.data

import com.darkrockstudios.apps.hammer.common.data.projectbackup.ProjectBackupService
import io.github.aakira.napier.Napier

/**
 * Installs the example on a fresh install, replacing [existing], a project already named like it.
 * Fresh settings can sit on an old projects folder, so [existing] may hold the user's edits: it is
 * backed up first, and left as it is if that fails.
 */
class InstallExampleProjectUseCase(
	private val exampleProjectRepository: ExampleProjectRepository,
	private val projectBackupService: ProjectBackupService,
) {
	suspend operator fun invoke(existing: ProjectDef?) {
		if (existing != null && projectBackupService.supportsBackup() &&
			projectBackupService.createBackup(existing) == null
		) {
			Napier.w("Could not back up the existing example project; leaving it as it is")
			return
		}
		exampleProjectRepository.install(existing?.path)
	}
}
