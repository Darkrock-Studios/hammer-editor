package repositories

import com.darkrockstudios.apps.hammer.common.data.ExampleProjectRepository
import com.darkrockstudios.apps.hammer.common.data.ExampleProjectRepositoryDesktop
import com.darkrockstudios.apps.hammer.common.data.InstallExampleProjectUseCase
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettings
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.projectbackup.ProjectBackupDef
import com.darkrockstudios.apps.hammer.common.data.projectbackup.ProjectBackupService
import com.darkrockstudios.apps.hammer.common.data.projectmetadata.ProjectMetadataDatasource
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import testProjectId
import utils.BaseTest
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock

class InstallExampleProjectUseCaseTest : BaseTest() {

	private val toml = createTomlSerializer()
	private val projectsDir = "/projects".toPath()
	private val exampleDir = projectsDir / ExampleProjectRepository.PROJECT_NAME
	private val bundledTitleScene = exampleDir / "scenes" / "00~Title~1.md"
	private val existing = ProjectDef(
		id = testProjectId(ExampleProjectRepository.PROJECT_NAME),
		name = ExampleProjectRepository.PROJECT_NAME,
		path = exampleDir.toHPath(),
	)
	private val usersOwnScene = exampleDir / "scenes" / "99~Written by the user~999.md"

	private lateinit var ffs: FakeFileSystem
	private lateinit var settings: GlobalSettings
	private lateinit var backups: ProjectBackupService
	private lateinit var installExample: InstallExampleProjectUseCase

	@BeforeEach
	override fun setup() {
		super.setup()
		ffs = FakeFileSystem()
		ffs.createDirectories(projectsDir)

		backups = mockk(relaxed = true)
		every { backups.supportsBackup() } returns true
		coEvery { backups.createBackup(any()) } returns mockk<ProjectBackupDef>()
		setupKoin(module {
			single { ProjectMetadataDatasource(ffs, toml) }
		})

		settings = GlobalSettings(projectsDirectory = projectsDir.toString())
		val store = mockk<GlobalSettingsStore>()
		every { store.globalSettings } answers { settings }
		coEvery { store.updateSettings(any()) } answers {
			settings = firstArg<(GlobalSettings) -> GlobalSettings>()(settings)
		}
		installExample = InstallExampleProjectUseCase(ExampleProjectRepositoryDesktop(store, ffs, toml, Clock.System), backups)
	}

	private fun userHasTheirOwnCopy() {
		ffs.createDirectories(exampleDir / "scenes")
		ffs.write(usersOwnScene) { writeUtf8("The user's own words.") }
	}

	private fun install(existing: ProjectDef?) = scope.runTest {
		installExample(existing)
		testScheduler.advanceUntilIdle()
	}

	@Test
	fun `the example is installed where there was none, with nothing to back up`() {
		install(null)

		coVerify(exactly = 0) { backups.createBackup(any()) }
		assertTrue(ffs.exists(bundledTitleScene))
	}

	@Test
	fun `an existing copy is backed up and replaced with the bundle`() {
		userHasTheirOwnCopy()

		install(existing)

		coVerify(exactly = 1) { backups.createBackup(existing) }
		assertFalse(ffs.exists(usersOwnScene), "the old copy is gone")
		assertTrue(ffs.exists(bundledTitleScene), "the bundle is in its place")
	}

	@Test
	fun `an existing copy that cannot be backed up is left as it is`() {
		userHasTheirOwnCopy()
		coEvery { backups.createBackup(any()) } returns null

		install(existing)

		assertTrue(ffs.exists(usersOwnScene))
		assertFalse(ffs.exists(bundledTitleScene))
	}
}
