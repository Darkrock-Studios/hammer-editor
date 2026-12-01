package synchronizer

import com.darkrockstudios.apps.hammer.base.GroupId
import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.base.http.createJsonSerializer
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettings
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.AccountSyncDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.GroupBaseline
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectBaseline
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectsSynchronizationData
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.RenamedProject
import com.darkrockstudios.apps.hammer.common.dependencyinjection.DISPATCHER_IO
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.qualifier.named
import org.koin.dsl.module
import utils.BaseTest
import utils.HookedFileSystem
import utils.HookedFileSystem.Companion.MOVE_FINISHED
import utils.HookedFileSystem.Companion.MOVE_STARTED
import utils.HookedFileSystem.Companion.READ_CLOSED
import utils.HookedFileSystem.Companion.READ_OPENED
import utils.pauseInside
import utils.projectsDirectoryOf
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AccountSyncDatasourceTest : BaseTest() {

	private lateinit var ffs: FakeFileSystem
	private lateinit var globalSettingsStore: GlobalSettingsStore
	private lateinit var datasource: AccountSyncDatasource

	@BeforeEach
	override fun setup() {
		super.setup()
		setupKoin()
		ffs = FakeFileSystem()
		globalSettingsStore = mockk<GlobalSettingsStore>()
		every { globalSettingsStore.globalSettings } returns GlobalSettings(projectsDirectory = "/projects")
		datasource = AccountSyncDatasource(ffs, createJsonSerializer(), projectsDirectoryOf(globalSettingsStore))
	}

	@Test
	fun `A missing file loads empty without being created`() = runTest {
		val loaded = datasource.load()

		assertEquals(ProjectsSynchronizationData(), loaded)
		assertFalse(ffs.exists(datasource.getSyncDataPath().toOkioPath()))
	}

	@Test
	fun `A corrupt file recovers as empty`() = runTest {
		val path = datasource.getSyncDataPath().toOkioPath()
		ffs.createDirectories(path.parent!!)
		ffs.write(path) { writeUtf8("{ not json") }

		assertEquals(ProjectsSynchronizationData(), datasource.load())
	}

	@Test
	fun `An update replaces a corrupt file`() = runTest {
		val path = datasource.getSyncDataPath().toOkioPath()
		ffs.createDirectories(path.parent!!)
		ffs.write(path) { writeUtf8("{ not json") }

		datasource.update { it.copy(deletedProjects = setOf(ProjectId("a"))) }

		assertEquals(ProjectsSynchronizationData(deletedProjects = setOf(ProjectId("a"))), datasource.load())
	}

	@Test
	fun `A file written before baselines existed keeps its queues`() = runTest {
		val path = datasource.getSyncDataPath().toOkioPath()
		ffs.createDirectories(path.parent!!)
		ffs.write(path) {
			writeUtf8(
				"""{"deletedProjects":["a"],"projectsToDelete":["b"],""" +
					""""projectsToRename":[{"projectId":"c","newName":"New"}]}"""
			)
		}

		val loaded = datasource.load()

		assertEquals(setOf(ProjectId("a")), loaded.deletedProjects)
		assertEquals(setOf(ProjectId("b")), loaded.projectsToDelete)
		assertEquals(setOf(RenamedProject(ProjectId("c"), "New")), loaded.projectsToRename)
		assertTrue(loaded.groupBaselines.isEmpty())
	}

	@Test
	fun `Baselines round trip`() = runTest {
		val data = ProjectsSynchronizationData(
			groupBaselines = mapOf(GroupId("g") to GroupBaseline("Trilogy", GroupId("p"), "Three")),
			projectBaselines = mapOf(ProjectId("x") to ProjectBaseline("Book", GroupId("g"))),
		)

		datasource.save(data)

		assertEquals(data, datasource.load())
	}

	@Test
	fun `A save waits for a load that has the file open`() = runTest {
		val (fs, hooked) = hookedDatasource()
		hooked.save(stored)
		fs.events.clear()
		val loading = pauseInside({ fs.whileReading = it }) { hooked.load() }

		val saving = async { runCatching { hooked.save(saved) } }
		runCurrent()
		val loaded = loading.finish()
		saving.await().getOrThrow()

		assertEquals(stored, loaded)
		assertEquals(listOf(READ_OPENED, READ_CLOSED, MOVE_STARTED, MOVE_FINISHED), fs.events)
		assertEquals(saved, hooked.load())
	}

	@Test
	fun `A load waits for a save that is mid-move`() = runTest {
		val (fs, hooked) = hookedDatasource()
		hooked.save(stored)
		fs.events.clear()
		val saving = pauseInside({ fs.beforeMove = it }) { hooked.save(saved) }

		val loading = async { hooked.load() }
		runCurrent()
		saving.finish()

		assertEquals(saved, loading.await())
		assertEquals(listOf(MOVE_STARTED, MOVE_FINISHED, READ_OPENED, READ_CLOSED), fs.events)
	}

	@Test
	fun `A delete waits for a load that has the file open`() = runTest {
		val (fs, hooked) = hookedDatasource()
		hooked.save(stored)
		val loading = pauseInside({ fs.whileReading = it }) { hooked.load() }

		val deleting = async { runCatching { hooked.delete() } }
		runCurrent()
		val loaded = loading.finish()
		deleting.await().getOrThrow()

		assertEquals(stored, loaded)
		assertFalse(ffs.exists(hooked.getSyncDataPath().toOkioPath()))
	}

	@Test
	fun `Overlapping saves both complete in the order they began`() = runTest {
		val (fs, hooked) = hookedDatasource()
		val firstSave = pauseInside({ fs.beforeMove = it }) { hooked.save(stored) }

		val secondSave = async { hooked.save(saved) }
		runCurrent()
		firstSave.finish()
		secondSave.await()

		assertEquals(saved, hooked.load())
	}

	@Test
	fun `Delete removes the file`() = runTest {
		datasource.save(ProjectsSynchronizationData())

		datasource.delete()

		assertFalse(ffs.exists(datasource.getSyncDataPath().toOkioPath()))
	}

	/** [ffs] keeps its default of refusing to move or delete an open file, as Windows does. */
	private fun hookedDatasource(): Pair<HookedFileSystem, AccountSyncDatasource> {
		// Blocking IO on two threads needs a dispatcher that runs in place.
		setupKoin(module { single<CoroutineContext>(named(DISPATCHER_IO)) { UnconfinedTestDispatcher(scope.testScheduler) } })
		val fs = HookedFileSystem(ffs, datasource.getSyncDataPath().toOkioPath())
		return fs to AccountSyncDatasource(fs, createJsonSerializer(), projectsDirectoryOf(globalSettingsStore))
	}

	private companion object {
		val stored = ProjectsSynchronizationData(deletedProjects = setOf(ProjectId("a")))
		val saved = ProjectsSynchronizationData(deletedProjects = setOf(ProjectId("a"), ProjectId("b")))
	}
}
