package repositories.projectsrepository

import PROJECT_1_NAME
import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.ProjectMetadata
import com.darkrockstudios.apps.hammer.common.data.groupmetadata.GroupMetadataDatasource
import com.darkrockstudios.apps.hammer.common.data.migrator.PROJECT_DATA_VERSION
import com.darkrockstudios.apps.hammer.common.data.projectmetadata.ProjectMetadataDatasource
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.UnreadableProject
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import createProject
import getProjectDef
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Source
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class ProjectsRepositoryUnreadableTest : ProjectsRepositoryBaseTest() {

	private val offlineReason = "The cloud file provider is not running"

	/** [unreadable]'s project.toml is listed but cannot be read, as an online-only cloud file. */
	private fun offlineRepository(unreadable: String): ProjectsRepository {
		val metadataPath = getProjectDef(unreadable).path.toOkioPath() / ProjectMetadata.FILENAME
		val offline = object : ForwardingFileSystem(ffs) {
			override fun source(file: Path): Source =
				if (file == metadataPath) throw IOException(offlineReason) else super.source(file)
		}
		return ProjectsRepository(
			offline,
			settingsRepo,
			ProjectMetadataDatasource(offline, toml),
			GroupMetadataDatasource(offline, toml),
			toml,
			json,
			deviceLocaleResolver,
		)
	}

	@Test
	fun `The tree lists a project whose metadata cannot be read apart from the readable ones`() {
		createProject(ffs, PROJECT_1_NAME)
		createProject(ffs, PROJECT_2_NAME)
		val metadataPath = getProjectDef(PROJECT_1_NAME).path.toOkioPath() / ProjectMetadata.FILENAME
		val original = ffs.read(metadataPath) { readUtf8() }

		val tree = offlineRepository(PROJECT_1_NAME).getProjectTree()

		assertEquals(listOf(PROJECT_2_NAME), tree.projects.map { it.name })
		assertEquals(
			listOf(UnreadableProject(PROJECT_1_NAME, getProjectDef(PROJECT_1_NAME).path, null, offlineReason)),
			tree.unreadable,
		)
		assertEquals(original, ffs.read(metadataPath) { readUtf8() })
	}

	@Test
	fun `getRecentProjects leaves out a project below the current data version`() {
		createProject(ffs, PROJECT_1_NAME)
		createProject(ffs, PROJECT_2_NAME)
		projectsMetaDatasource.updateMetadata(getProjectDef(PROJECT_2_NAME)) {
			it.copy(info = it.info.copy(dataVersion = PROJECT_DATA_VERSION))
		}
		projectsMetaDatasource.updateMetadata(getProjectDef(PROJECT_1_NAME)) {
			it.copy(info = it.info.copy(dataVersion = PROJECT_DATA_VERSION - 1))
		}

		val recent = projectsRepository().getRecentProjects(limit = 10)

		assertEquals(listOf(PROJECT_2_NAME), recent.map { it.name })
	}
}
