package synchronizer.operations

import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.base.http.createJsonSerializer
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.globalsettings.ServerSettings
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataDatasource
import com.darkrockstudios.apps.hammer.common.data.projectdata.StoredProjectData
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.*
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.FinalizeSyncOperation
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import getProjectDef
import io.mockk.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import synchronizer.MockSynchronizers
import synchronizer.addSynchronizers
import utils.BaseTest
import utils.TestClock
import utils.TestStrRes
import utils.sharedFlow
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Clock

class FinalizeSyncCancellationTest : BaseTest() {

	@Test
	fun `A sync cancelled while the server ends its session still finalizes the journal`() = runTest {
		val projectDef = getProjectDef(PROJECT_2_NAME)
		val mockSynchronizers = MockSynchronizers(false)
		setupKoin(module {
			scope<ProjectDefScope> {
				scoped<ProjectDef> { projectDef }
				addSynchronizers(mockSynchronizers)
			}
		})
		mockSynchronizers.synchronizers.forEach { synchronizer ->
			coEvery { synchronizer.finalizeSync() } just Runs
			coEvery { synchronizer.hashEntities(any()) } returns emptySet()
			coEvery { synchronizer.ownsEntity(any()) } returns false
		}
		val ffs = FakeFileSystem()
		ffs.createDirectories(projectDef.path.toOkioPath())
		val journal = SyncJournalDatasource(projectDef, ffs, createJsonSerializer())
		journal.saveSyncData(projectData.copy(currentSyncId = beganResponse.syncId))
		val globalSettingsStore = mockk<GlobalSettingsStore> {
			every { serverSettingsUpdates } returns sharedFlow {
				emit(mockk<ServerSettings> { every { userId } returns 1L })
			}
		}
		val ending = CompletableDeferred<Unit>()
		val ended = CompletableDeferred<Result<String>>()
		val serverProjectApi = mockk<ServerProjectApi> {
			coEvery { endProjectSync(any(), any(), any(), any(), any()) } coAnswers {
				ending.complete(Unit)
				ended.await()
			}
		}
		val clock = TestClock(Clock.System)
		val op = FinalizeSyncOperation(
			projectDef = projectDef,
			entitySynchronizers = EntitySynchronizers(projectDef),
			strRes = TestStrRes(),
			clock = clock,
			serverProjectApi = serverProjectApi,
			globalSettingsStore = globalSettingsStore,
			syncJournalDatasource = journal,
			projectDataDatasource = mockk<ProjectDataDatasource> { coEvery { load() } returns StoredProjectData() },
			idAllocator = mockk(relaxed = true),
			syncStatisticsRefresher = mockk(relaxed = true),
		)
		val state = EntityTransferState(
			onlyNew = false,
			clientSyncData = projectData,
			entityState = entityState,
			serverSyncData = beganResponse,
			collatedIds = collatedIds,
			maxId = 12,
			newClientIds = listOf(12),
			allSuccess = true,
		)

		val sync = launch { op.execute(state, { _, _ -> }, {}, {}, {}) }
		ending.await()
		sync.cancel()
		ended.complete(Result.success("ok"))
		sync.join()

		val saved = journal.loadSyncDataOrNull()!!
		assertNull(saved.currentSyncId)
		assertEquals(12, saved.lastId)
		assertEquals(clock.now(), saved.lastSync)
		assertEquals(emptyList(), saved.newIds)
		assertEquals(emptyList(), saved.dirty)
	}
}
