package com.darkrockstudios.apps.hammer.common.data.migrator

import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.ProjectMetadata
import com.darkrockstudios.apps.hammer.common.data.ExampleProjectRepository
import com.darkrockstudios.apps.hammer.common.data.RefreshExampleProjectUseCase
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.projectmetadata.ProjectMetadataDatasource
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import io.github.aakira.napier.Napier
import okio.IOException
import okio.Path.Companion.toPath
import org.koin.mp.KoinPlatform.getKoin

// This is only open for testing purposes
open class DataMigrator(
	private val globalSettingsStore: GlobalSettingsStore,
	private val projectsRepository: ProjectsRepository,
	private val projectMetadataDatasource: ProjectMetadataDatasource,
	private val entryImagePromoter: EntryImagePromoter,
	// Lazy: ProjectBackupService, which the use case needs, is built with a DataMigrator.
	private val refreshExampleProject: Lazy<RefreshExampleProjectUseCase>,
) {
	protected open val latestProjectDataVersion: Int = PROJECT_DATA_VERSION
	protected open fun getMigrators(): Map<Int, Migration> {
		val migrators = mutableMapOf<Int, Migration>()

		getKoin().get<Migration0_1>().addToMap(migrators)
		getKoin().get<Migration1_2>().addToMap(migrators)
		getKoin().get<Migration2_3>().addToMap(migrators)
		getKoin().get<Migration3_4>().addToMap(migrators)
		getKoin().get<Migration4_5>().addToMap(migrators)
		getKoin().get<Migration5_6>().addToMap(migrators)
		getKoin().get<Migration6_7>().addToMap(migrators)

		return migrators
	}

	/** Leaves out a project whose metadata cannot be read. */
	private fun getProjects(): List<ProjectData> {
		val projDir = globalSettingsStore.globalSettings.projectsDirectory.toPath()
		return projectsRepository.getProjects(projDir.toHPath()).mapNotNull { projDef ->
			try {
				ProjectData(projDef, projectMetadataDatasource.loadMetadata(projDef))
			} catch (e: IOException) {
				logSkipped(projDef, e)
				null
			}
		}
	}

	/**
	 * A project that cannot be read or upgraded, such as an online-only file on a cloud drive whose
	 * client is not running, is left as it is at its old data version, which the next run retries;
	 * the rest carry on.
	 */
	suspend fun handleDataMigration() {
		// Healed projects start at data version 0, so they are migrated below.
		val healed = tryStep("heal unmarked projects") { projectsRepository.healUnmarkedProjectDirectories() }
			?: emptyList()
		// Before migrating, so an outdated example is replaced rather than migrated.
		tryStep("refresh the example project") {
			refreshExampleProject.value(projectsRepository.findProject(ExampleProjectRepository.PROJECT_NAME))
		}

		if (checkIfMigrationNeeded()) {
			doMigration()
		} else {
			Napier.d("No projects need migration. Skipping.")
		}
		repairMigratedProjects()

		// Migration3_4 moves a pre-4 settings file, stale sync baseline included, into place only
		// after the heal reset the project's sync state.
		healed.forEach {
			tryStep("reset sync state of '${it.name}'") {
				projectsRepository.resetSyncStateAfterRestore(it, serverKnowsProject = false)
			}
		}

		tryStep("resolve duplicate project ids") { projectsRepository.resolveDuplicateProjectIds() }
		// Last, once the steps above have put every project where it stays.
		tryStep("remove orphaned project caches") { projectsRepository.removeOrphanedProjectCaches() }
	}

	private inline fun <T> tryStep(step: String, block: () -> T): T? = try {
		block()
	} catch (e: IOException) {
		Napier.w("Data migration could not $step", e)
		null
	}

	private fun logSkipped(projectDef: ProjectDef, e: Exception) {
		Napier.w("Project '${projectDef.name}' could not be read or upgraded; leaving it as it is", e)
	}

	fun checkIfMigrationNeeded(): Boolean {
		val projects = getProjects()
		return projects.any { projectData ->
			projectData.projectMetadata.info.dataVersion < latestProjectDataVersion
		}
	}

	private fun doMigration() {
		Napier.i("Migrating projects to version: $latestProjectDataVersion")
		val projects = getProjects()
		val migrators = getMigrators()

		projects.forEach { projectData ->
			// Any failure, not just IO: one project's bad data must not keep the app from starting.
			try {
				migrateProject(projectData, migrators)
			} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
				logSkipped(projectData.projectDef, e)
			}
		}
	}

	/** Finishes what a migration logged and skipped, such as an entry image a sync tool held locked. */
	private fun repairMigratedProjects() {
		getProjects()
			.filter { it.projectMetadata.info.dataVersion >= ENTRY_IMAGES_PROMOTED_VERSION }
			.forEach { tryStep("promote entry images of '${it.projectDef.name}'") { entryImagePromoter.promote(it.projectDef) } }
	}

	/** Brings one project up to the current data version, e.g. one just restored from a backup. */
	fun migrateProject(projectDef: ProjectDef) {
		val metadata = projectMetadataDatasource.loadMetadata(projectDef)
		if (metadata.info.dataVersion < latestProjectDataVersion) {
			migrateProject(ProjectData(projectDef, metadata), getMigrators())
		}
	}

	private fun migrateProject(projectData: ProjectData, migrators: Map<Int, Migration>) {
		val projectDataVersion = projectData.projectMetadata.info.dataVersion
		if (projectDataVersion < latestProjectDataVersion) {
			for (version in projectDataVersion + 1..latestProjectDataVersion) {
				val migrator =
					migrators[version] ?: error("Migrator not found for data version: $version")
				Napier.i("Migrating project: '${projectData.projectDef.name}' From: $projectDataVersion To: $version")
				migrator.migrate(projectData.projectDef)

				// Mark that this version migration was successful
				projectMetadataDatasource.updateMetadata(projectData.projectDef) { metadata ->
					metadata.copy(
						info = metadata.info.copy(
							dataVersion = version
						)
					)
				}

				Napier.i("'${projectData.projectDef.name}' migration complete.")
			}
		}
	}
}

private const val ENTRY_IMAGES_PROMOTED_VERSION = 5

private fun Migration.addToMap(migrators: MutableMap<Int, Migration>) {
	migrators[toVersion] = this
}

data class ProjectData(val projectDef: ProjectDef, val projectMetadata: ProjectMetadata)