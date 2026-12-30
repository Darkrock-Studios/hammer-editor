package repositories.id

import PROJECT_1_NAME
import PROJECT_2_NAME
import PROJECT_EMPTY_NAME
import com.darkrockstudios.apps.hammer.base.http.EntityType
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.id.datasources.*
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.PendingReId
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import createProject
import getProject1Def
import getProjectDef
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import net.peanuuutz.tomlkt.Toml
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import utils.BaseTest
import kotlin.test.assertEquals

class IdAllocatorTest : BaseTest() {
	private lateinit var ffs: FakeFileSystem
	private lateinit var idAllocator: IdAllocator
	private lateinit var syncJournal: SyncJournal
	private lateinit var toml: Toml

	private lateinit var sceneIdDatasource: SceneIdDatasource
	private lateinit var notesIdDatasource: NotesIdDatasource
	private lateinit var encyclopediaIdDatasource: EncyclopediaIdDatasource
	private lateinit var timeLineEventIdDatasource: TimeLineEventIdDatasource
	private lateinit var sceneDraftIdDatasource: SceneDraftIdDatasource

	@BeforeEach
	override fun setup() {
		super.setup()

		ffs = FakeFileSystem()
		toml = createTomlSerializer()
		syncJournal = mockk(relaxed = true)

		sceneIdDatasource = SceneIdDatasource(ffs)
		notesIdDatasource = NotesIdDatasource(ffs)
		encyclopediaIdDatasource = EncyclopediaIdDatasource(ffs)
		timeLineEventIdDatasource = TimeLineEventIdDatasource(ffs, toml)
	}

	private fun setupForProject(projectDef: ProjectDef) {
		sceneDraftIdDatasource = SceneDraftIdDatasource(ffs)

		val testModule = module {
			single { syncJournal }
			single { sceneIdDatasource }
			single { notesIdDatasource }
			single { encyclopediaIdDatasource }
			single { timeLineEventIdDatasource }
			single { sceneDraftIdDatasource }
			single { ImageIdDatasource(ffs) }
		}

		setupKoin(testModule)
	}

	@AfterEach
	override fun tearDown() {
		super.tearDown()
		ffs.checkNoOpenFiles()
	}

	@Test
	fun `findNextId no entities`() = runTest {
		createProject(ffs, PROJECT_EMPTY_NAME)
		setupForProject(getProjectDef(PROJECT_EMPTY_NAME))

		every { syncJournal.recordsChanges() } returns false

		idAllocator = IdAllocator(getProjectDef(PROJECT_EMPTY_NAME))
		idAllocator.findNextId()

		assertEquals(1, idAllocator.claimNextId(), "First claimed ID should be 1 in empty project")
		coVerify(exactly = 0) { syncJournal.recordNewId(any()) }
	}

	@Test
	fun `findNextId only Scene Ids`() = runTest {
		createProject(ffs, PROJECT_1_NAME)
		setupForProject(getProjectDef(PROJECT_1_NAME))

		every { syncJournal.recordsChanges() } returns false

		idAllocator = IdAllocator(getProject1Def())
		idAllocator.findNextId()

		assertEquals(8, idAllocator.claimNextId(), "Failed to find last scene ID")
	}

	@Test
	fun `findNextId Scene Ids with larger Deleted Id`() = runTest {
		createProject(ffs, PROJECT_1_NAME)
		setupForProject(getProjectDef(PROJECT_1_NAME))

		// Last real ID is 7 in "Test Project 1"
		every { syncJournal.recordsChanges() } returns true
		coEvery { syncJournal.deletedIds() } returns setOf(8)

		idAllocator = IdAllocator(getProject1Def())
		idAllocator.findNextId()

		assertEquals(9, idAllocator.claimNextId(), "Failed to find last entity ID")
		coVerify { syncJournal.recordNewId(9) }
	}

	@Test
	fun `findNextId leaves the ids of pending re-IDs unused`() = runTest {
		createProject(ffs, PROJECT_1_NAME)
		setupForProject(getProjectDef(PROJECT_1_NAME))

		// Last real ID is 7 in "Test Project 1"
		every { syncJournal.recordsChanges() } returns true
		coEvery { syncJournal.deletedIds() } returns emptySet()
		coEvery { syncJournal.pendingReIds() } returns listOf(
			PendingReId(EntityType.Scene, oldId = 3, newId = 9),
			PendingReId(EntityType.Scene, oldId = 4, newId = 8),
		)

		idAllocator = IdAllocator(getProject1Def())
		idAllocator.findNextId()

		assertEquals(10, idAllocator.claimNextId())
	}

	@Test
	fun `findNextId with all Entity types`() = runTest {
		val projDef = getProjectDef(PROJECT_2_NAME)
		createProject(ffs, PROJECT_2_NAME)
		setupForProject(projDef)

		every { syncJournal.recordsChanges() } returns true

		idAllocator = IdAllocator(projDef)
		idAllocator.findNextId()

		assertEquals(24, idAllocator.claimNextId(), "Failed to find last entity ID")
	}
}
