package repositories

import com.darkrockstudios.apps.hammer.common.data.ExampleProjectRepository
import com.darkrockstudios.apps.hammer.common.data.ExampleProjectRepositoryDesktop
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettings
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.projectmetadata.ProjectMetadataDatasource
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import utils.BaseTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock

class ExampleProjectFirstInstallTest : BaseTest() {

	private val toml = createTomlSerializer()
	private val projectsDir = "/projects".toPath()
	private val exampleDir = projectsDir / ExampleProjectRepository.PROJECT_NAME
	private val bundledTitleScene = exampleDir / "scenes" / "00~Title~1.md"

	private lateinit var ffs: FakeFileSystem
	private lateinit var settings: GlobalSettings
	private lateinit var repository: ExampleProjectRepositoryDesktop

	@BeforeEach
	override fun setup() {
		super.setup()
		ffs = FakeFileSystem()
		ffs.createDirectories(projectsDir)
		setupKoin(module {
			single { ProjectMetadataDatasource(ffs, toml) }
		})

		settings = GlobalSettings(projectsDirectory = projectsDir.toString())
		val store = mockk<GlobalSettingsStore>()
		every { store.globalSettings } answers { settings }
		coEvery { store.updateSettings(any()) } answers {
			settings = firstArg<(GlobalSettings) -> GlobalSettings>()(settings)
		}
		repository = ExampleProjectRepositoryDesktop(store, ffs, toml, Clock.System)
	}

	@Test
	fun `the first install puts the example in a vacant place`() {
		repository.installFirstTime()

		assertTrue(ffs.exists(bundledTitleScene))
	}

	@Test
	fun `the first install never touches what already sits in the example's place`() {
		val usersFile = exampleDir / "notes.txt"
		ffs.createDirectories(exampleDir)
		ffs.write(usersFile) { writeUtf8("Not a project Hammer can load, but still the user's.") }

		repository.installFirstTime()

		assertEquals("Not a project Hammer can load, but still the user's.", ffs.read(usersFile) { readUtf8() })
		assertFalse(ffs.exists(bundledTitleScene))
	}
}
