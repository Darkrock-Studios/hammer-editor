package datamigrator

import PROJECT_1_NAME
import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.Info
import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.ProjectMetadata
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.migrator.*
import com.darkrockstudios.apps.hammer.common.data.projectmetadata.ProjectMetadataDatasource
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import getProjectDef
import io.mockk.*
import io.mockk.impl.annotations.MockK
import kotlinx.coroutines.runBlocking
import okio.IOException
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import utils.BaseTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock

class DataMigratorTest : BaseTest() {

	@MockK(relaxed = true)
	private lateinit var globalSettingsStore: GlobalSettingsStore

	@MockK(relaxed = true)
	private lateinit var projectsRepository: ProjectsRepository

	@MockK(relaxed = true)
	private lateinit var projectMetadataDatasource: ProjectMetadataDatasource

	@MockK(relaxed = true)
	private lateinit var entryImagePromoter: EntryImagePromoter

	@BeforeEach
	override fun setup() {
		super.setup()
		MockKAnnotations.init(this, relaxUnitFun = true)
	}

	@Test
	fun `Check Projects Need Migration`() {
		every { projectsRepository.getProjects(any()) } returns
			listOf(
				getProjectDef(PROJECT_1_NAME),
				getProjectDef(PROJECT_2_NAME),
			)

		every {
			projectMetadataDatasource.loadMetadata(getProjectDef(PROJECT_1_NAME))
		} returns ProjectMetadata(
			Info(
				created = Clock.System.now(),
				dataVersion = PROJECT_DATA_VERSION
			)
		)

		every {
			projectMetadataDatasource.loadMetadata(getProjectDef(PROJECT_2_NAME))
		} returns ProjectMetadata(
			Info(
				created = Clock.System.now(),
				dataVersion = 0
			)
		)

		val migrator = DataMigrator(
			globalSettingsStore = globalSettingsStore,
			projectsRepository = projectsRepository,
			projectMetadataDatasource = projectMetadataDatasource,
			entryImagePromoter = entryImagePromoter,
			refreshExampleProject = lazy { mockk(relaxed = true) },
		)

		val migrationNeeded = migrator.checkIfMigrationNeeded()
		assertTrue(migrationNeeded)
	}

	@Test
	fun `No Need Migration`() {
		every { projectsRepository.getProjects(any()) } returns
			listOf(
				getProjectDef(PROJECT_1_NAME),
				getProjectDef(PROJECT_2_NAME),
			)

		every {
			projectMetadataDatasource.loadMetadata(getProjectDef(PROJECT_1_NAME))
		} returns ProjectMetadata(
			Info(
				created = Clock.System.now(),
				dataVersion = PROJECT_DATA_VERSION
			)
		)

		every {
			projectMetadataDatasource.loadMetadata(getProjectDef(PROJECT_2_NAME))
		} returns ProjectMetadata(
			Info(
				created = Clock.System.now(),
				dataVersion = PROJECT_DATA_VERSION
			)
		)

		val migrator = DataMigrator(
			globalSettingsStore = globalSettingsStore,
			projectsRepository = projectsRepository,
			projectMetadataDatasource = projectMetadataDatasource,
			entryImagePromoter = entryImagePromoter,
			refreshExampleProject = lazy { mockk(relaxed = true) },
		)

		val migrationNeeded = migrator.checkIfMigrationNeeded()
		assertFalse(migrationNeeded)
	}

	@Test
	fun `Handle Migration - No Need Migration`() {
		val mockMigrator = mockk<Migration0_1>()
		val testModule = module {
			factory<Migration0_1> { mockMigrator }
			factory<Migration1_2> { mockk(relaxed = true) }
			factory<Migration2_3> { mockk(relaxed = true) }
			factory<Migration3_4> { mockk(relaxed = true) }
			factory<Migration4_5> { mockk(relaxed = true) }
			factory<Migration5_6> { mockk(relaxed = true) }
			factory<Migration6_7> { mockk(relaxed = true) }
		}
		setupKoin(testModule)

		every { projectsRepository.getProjects(any()) } returns
			listOf(
				getProjectDef(PROJECT_1_NAME),
				getProjectDef(PROJECT_2_NAME),
			)

		every {
			projectMetadataDatasource.loadMetadata(getProjectDef(PROJECT_1_NAME))
		} returns ProjectMetadata(
			Info(
				created = Clock.System.now(),
				dataVersion = PROJECT_DATA_VERSION
			)
		)

		every {
			projectMetadataDatasource.loadMetadata(getProjectDef(PROJECT_2_NAME))
		} returns ProjectMetadata(
			Info(
				created = Clock.System.now(),
				dataVersion = PROJECT_DATA_VERSION
			)
		)

		val migrator = DataMigrator(
			globalSettingsStore = globalSettingsStore,
			projectsRepository = projectsRepository,
			projectMetadataDatasource = projectMetadataDatasource,
			entryImagePromoter = entryImagePromoter,
			refreshExampleProject = lazy { mockk(relaxed = true) },
		)

		runBlocking { migrator.handleDataMigration() }

		verify(exactly = 0) { mockMigrator.migrate(any()) }
		// Copied project folders are caught even when nothing needs migrating.
		coVerify(exactly = 1) { projectsRepository.resolveDuplicateProjectIds() }
		verify(exactly = 1) { projectsRepository.removeOrphanedProjectCaches() }
		// Entry images a past migration could not move are retried on every launch.
		verify(exactly = 1) { entryImagePromoter.promote(getProjectDef(PROJECT_1_NAME)) }
		verify(exactly = 1) { entryImagePromoter.promote(getProjectDef(PROJECT_2_NAME)) }

		confirmVerified(mockMigrator)
	}

	@Test
	fun `Handle Migration - Heals unmarked folders before the scan and resets them after migrating`() {
		setupKoin()

		// The healed project is only listed once it has its project.toml back.
		val healedDef = getProjectDef(PROJECT_1_NAME)
		var healed = false
		coEvery { projectsRepository.healUnmarkedProjectDirectories() } answers {
			healed = true
			listOf(healedDef)
		}
		every { projectsRepository.getProjects(any()) } answers {
			if (healed) listOf(healedDef) else emptyList()
		}
		every { projectMetadataDatasource.loadMetadata(healedDef) } returns ProjectMetadata(
			Info(
				created = Clock.System.now(),
				dataVersion = 0
			)
		)

		val migration = spyk(object : Migration {
			override val toVersion = 1
			override fun migrate(projectDef: ProjectDef) {}
		})
		val migrator = object : DataMigrator(
			globalSettingsStore = globalSettingsStore,
			projectsRepository = projectsRepository,
			projectMetadataDatasource = projectMetadataDatasource,
			entryImagePromoter = entryImagePromoter,
			refreshExampleProject = lazy { mockk(relaxed = true) },
		) {
			override val latestProjectDataVersion = 1
			override fun getMigrators(): Map<Int, Migration> = mapOf(1 to migration)
		}

		runBlocking { migrator.handleDataMigration() }

		verify(exactly = 1) { migration.migrate(healedDef) }
		// Still below the version that has Image entities.
		verify(exactly = 0) { entryImagePromoter.promote(any()) }
		coVerifyOrder {
			projectsRepository.healUnmarkedProjectDirectories()
			projectsRepository.getProjects(any())
			migration.migrate(healedDef)
			projectsRepository.resetSyncStateAfterRestore(healedDef, serverKnowsProject = false)
		}
	}

	@Test
	fun `Handle Migration - Migrate 1`() {
		val mockMigrator = mockk<Migration0_1>()
		every { mockMigrator.migrate(any()) } just Runs
		every { mockMigrator.toVersion } returns 1
		val testModule = module {
			factory<Migration0_1> { mockMigrator }
			factory<Migration1_2> { mockk(relaxed = true) }
			factory<Migration2_3> { mockk(relaxed = true) }
			factory<Migration3_4> { mockk(relaxed = true) }
			factory<Migration4_5> { mockk(relaxed = true) }
			factory<Migration5_6> { mockk(relaxed = true) }
			factory<Migration6_7> { mockk(relaxed = true) }
		}
		setupKoin(testModule)

		every { projectsRepository.getProjects(any()) } returns
			listOf(
				getProjectDef(PROJECT_1_NAME),
				getProjectDef(PROJECT_2_NAME),
			)

		val proj1Meta = ProjectMetadata(
			Info(
				created = Clock.System.now(),
				dataVersion = 0
			)
		)
		every {
			projectMetadataDatasource.loadMetadata(getProjectDef(PROJECT_1_NAME))
		} returns proj1Meta

		every {
			projectMetadataDatasource.loadMetadata(getProjectDef(PROJECT_2_NAME))
		} returns ProjectMetadata(
			Info(
				created = Clock.System.now(),
				dataVersion = 1
			)
		)

		val updateMetaSlot = CapturingSlot<(ProjectMetadata) -> ProjectMetadata>()
		every {
			projectMetadataDatasource.updateMetadata(
				any(),
				capture(updateMetaSlot)
			)
		} just Runs

		// Pin latestProjectDataVersion to 1 so this test stays focused on a single 0→1
		// hop regardless of the global PROJECT_DATA_VERSION value.
		val migrator = object : DataMigrator(
			globalSettingsStore = globalSettingsStore,
			projectsRepository = projectsRepository,
			projectMetadataDatasource = projectMetadataDatasource,
			entryImagePromoter = entryImagePromoter,
			refreshExampleProject = lazy { mockk(relaxed = true) },
		) {
			override val latestProjectDataVersion = 1
		}

		runBlocking { migrator.handleDataMigration() }

		verify(exactly = 1) { mockMigrator.migrate(getProjectDef(PROJECT_1_NAME)) }
		assertTrue(updateMetaSlot.isCaptured)

		val updated = updateMetaSlot.captured.invoke(proj1Meta)
		assertEquals(1, updated.info.dataVersion)
	}

	@Test
	fun `Handle Migration - Migrate All`() {
		val maxVersion = 4

		val proj1def = getProjectDef(PROJECT_1_NAME)

		val testModule = module {
		}
		setupKoin(testModule)

		every { projectsRepository.getProjects(any()) } returns
			listOf(
				proj1def,
				getProjectDef(PROJECT_2_NAME),
			)

		val proj1Meta = ProjectMetadata(
			Info(
				created = Clock.System.now(),
				dataVersion = 0
			)
		)
		every {
			projectMetadataDatasource.loadMetadata(proj1def)
		} returns proj1Meta

		every {
			projectMetadataDatasource.loadMetadata(getProjectDef(PROJECT_2_NAME))
		} returns ProjectMetadata(
			Info(
				created = Clock.System.now(),
				dataVersion = maxVersion
			)
		)

		val updateMetaSlot = CapturingSlot<(ProjectMetadata) -> ProjectMetadata>()
		every {
			projectMetadataDatasource.updateMetadata(
				any(),
				capture(updateMetaSlot)
			)
		} just Runs

		val migrator1 = spyk(object : Migration {
			override val toVersion = 1
			override fun migrate(projectDef: ProjectDef) {}
		})
		val migrator2 = spyk(object : Migration {
			override val toVersion = 2
			override fun migrate(projectDef: ProjectDef) {}
		})
		val migrator3 = spyk(object : Migration {
			override val toVersion = 3
			override fun migrate(projectDef: ProjectDef) {}
		})
		val migrator4 = spyk(object : Migration {
			override val toVersion = 4
			override fun migrate(projectDef: ProjectDef) {}
		})

		val migrator = object : DataMigrator(
			globalSettingsStore = globalSettingsStore,
			projectsRepository = projectsRepository,
			projectMetadataDatasource = projectMetadataDatasource,
			entryImagePromoter = entryImagePromoter,
			refreshExampleProject = lazy { mockk(relaxed = true) },
		) {
			override val latestProjectDataVersion = maxVersion
			override fun getMigrators(): Map<Int, Migration> {
				return mutableMapOf(
					1 to migrator1,
					2 to migrator2,
					3 to migrator3,
					4 to migrator4,
				)
			}
		}

		runBlocking { migrator.handleDataMigration() }

		verify(exactly = 1) { migrator1.migrate(proj1def) }
		verify(exactly = 1) { migrator2.migrate(proj1def) }
		verify(exactly = 1) { migrator3.migrate(proj1def) }
		verify(exactly = 1) { migrator4.migrate(proj1def) }

		val updated = updateMetaSlot.captured.invoke(proj1Meta)
		assertEquals(4, updated.info.dataVersion)
	}

	@Test
	fun `Handle Migration - Migrate 2 to 4`() {
		val maxVersion = 4

		val proj1def = getProjectDef(PROJECT_1_NAME)

		val testModule = module {
		}
		setupKoin(testModule)

		every { projectsRepository.getProjects(any()) } returns
			listOf(
				proj1def,
				getProjectDef(PROJECT_2_NAME),
			)

		val proj1Meta = ProjectMetadata(
			Info(
				created = Clock.System.now(),
				dataVersion = 2
			)
		)
		every {
			projectMetadataDatasource.loadMetadata(proj1def)
		} returns proj1Meta

		every {
			projectMetadataDatasource.loadMetadata(getProjectDef(PROJECT_2_NAME))
		} returns ProjectMetadata(
			Info(
				created = Clock.System.now(),
				dataVersion = maxVersion
			)
		)

		val updateMetaSlot = CapturingSlot<(ProjectMetadata) -> ProjectMetadata>()
		every {
			projectMetadataDatasource.updateMetadata(
				any(),
				capture(updateMetaSlot)
			)
		} just Runs

		val migrator1 = spyk(object : Migration {
			override val toVersion = 1
			override fun migrate(projectDef: ProjectDef) {}
		})
		val migrator2 = spyk(object : Migration {
			override val toVersion = 2
			override fun migrate(projectDef: ProjectDef) {}
		})
		val migrator3 = spyk(object : Migration {
			override val toVersion = 3
			override fun migrate(projectDef: ProjectDef) {}
		})
		val migrator4 = spyk(object : Migration {
			override val toVersion = 4
			override fun migrate(projectDef: ProjectDef) {}
		})

		val migrator = object : DataMigrator(
			globalSettingsStore = globalSettingsStore,
			projectsRepository = projectsRepository,
			projectMetadataDatasource = projectMetadataDatasource,
			entryImagePromoter = entryImagePromoter,
			refreshExampleProject = lazy { mockk(relaxed = true) },
		) {
			override val latestProjectDataVersion = maxVersion
			override fun getMigrators(): Map<Int, Migration> {
				return mutableMapOf(
					1 to migrator1,
					2 to migrator2,
					3 to migrator3,
					4 to migrator4,
				)
			}
		}

		runBlocking { migrator.handleDataMigration() }

		verify(exactly = 0) { migrator1.migrate(proj1def) }
		verify(exactly = 0) { migrator2.migrate(proj1def) }
		verify(exactly = 1) { migrator3.migrate(proj1def) }
		verify(exactly = 1) { migrator4.migrate(proj1def) }

		val updated = updateMetaSlot.captured.invoke(proj1Meta)
		assertEquals(4, updated.info.dataVersion)
	}

	private fun unmigratedMetadata() = ProjectMetadata(
		Info(
			created = Clock.System.now(),
			dataVersion = 0
		)
	)

	private fun migratorWith(migration: Migration) = object : DataMigrator(
		globalSettingsStore = globalSettingsStore,
		projectsRepository = projectsRepository,
		projectMetadataDatasource = projectMetadataDatasource,
		entryImagePromoter = entryImagePromoter,
		refreshExampleProject = lazy { mockk(relaxed = true) },
	) {
		override val latestProjectDataVersion = 1
		override fun getMigrators(): Map<Int, Migration> = mapOf(1 to migration)
	}

	@Test
	fun `Handle Migration - A project that fails to migrate is left at its version and the rest still migrate`() {
		setupKoin()
		val offline = getProjectDef(PROJECT_1_NAME)
		val readable = getProjectDef(PROJECT_2_NAME)
		every { projectsRepository.getProjects(any()) } returns listOf(offline, readable)
		every { projectMetadataDatasource.loadMetadata(any<ProjectDef>()) } returns unmigratedMetadata()
		val migration = spyk(object : Migration {
			override val toVersion = 1
			override fun migrate(projectDef: ProjectDef) {
				if (projectDef == offline) throw IOException("The cloud file provider is not running")
			}
		})

		runBlocking { migratorWith(migration).handleDataMigration() }

		verify(exactly = 1) { migration.migrate(readable) }
		verify(exactly = 1) { projectMetadataDatasource.updateMetadata(readable, any()) }
		// Left at its old version, so the next launch tries it again.
		verify(exactly = 0) { projectMetadataDatasource.updateMetadata(offline, any()) }
		coVerify(exactly = 1) { projectsRepository.removeOrphanedProjectCaches() }
	}

	@Test
	fun `Handle Migration - A project whose metadata cannot be read is skipped and the rest still migrate`() {
		setupKoin()
		val offline = getProjectDef(PROJECT_1_NAME)
		val readable = getProjectDef(PROJECT_2_NAME)
		every { projectsRepository.getProjects(any()) } returns listOf(offline, readable)
		every { projectMetadataDatasource.loadMetadata(offline) } throws
			IOException("The cloud file provider is not running")
		every { projectMetadataDatasource.loadMetadata(readable) } returns unmigratedMetadata()
		val migration = spyk(object : Migration {
			override val toVersion = 1
			override fun migrate(projectDef: ProjectDef) {}
		})

		runBlocking { migratorWith(migration).handleDataMigration() }

		verify(exactly = 1) { migration.migrate(readable) }
		verify(exactly = 0) { migration.migrate(offline) }
	}
}
