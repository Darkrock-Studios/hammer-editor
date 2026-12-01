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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Sink
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.qualifier.named
import org.koin.dsl.module
import utils.BaseTest
import utils.projectsDirectoryOf
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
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
	fun `A load during a save reads the stored data and leaves the saved data`() = runTest {
		// Blocking IO on two threads needs a dispatcher that runs in place.
		setupKoin(module { single<CoroutineContext>(named(DISPATCHER_IO)) { UnconfinedTestDispatcher(scope.testScheduler) } })
		ffs.emulateUnix()
		val fs = PausingFileSystem(ffs)
		val pausing = AccountSyncDatasource(fs, createJsonSerializer(), projectsDirectoryOf(globalSettingsStore))
		val stored = ProjectsSynchronizationData(deletedProjects = setOf(ProjectId("a")))
		val saved = ProjectsSynchronizationData(deletedProjects = setOf(ProjectId("a"), ProjectId("b")))
		pausing.save(stored)

		val writerOpened = CountDownLatch(1)
		val readerDoneReading = CountDownLatch(1)
		val writerDone = CountDownLatch(1)
		val failures = mutableListOf<Throwable>()
		var loadedDuringSave: ProjectsSynchronizationData? = null
		val writer = thread(start = false) {
			runCatching { runBlocking { pausing.save(saved) } }.onFailure { synchronized(failures) { failures += it } }
			writerDone.countDown()
		}
		fs.afterSink = {
			if (Thread.currentThread() === writer && writerOpened.count > 0) {
				writerOpened.countDown()
				readerDoneReading.awaitOrFail()
			}
		}
		fs.beforeSink = {
			if (Thread.currentThread() !== writer) {
				readerDoneReading.countDown()
				writerDone.awaitOrFail()
			}
		}
		val reader = thread(start = false) {
			runCatching {
				writerOpened.awaitOrFail()
				loadedDuringSave = runBlocking { pausing.load() }
			}.onFailure { synchronized(failures) { failures += it } }
			readerDoneReading.countDown()
		}

		writer.start()
		reader.start()
		writer.join(TIMEOUT_MS)
		reader.join(TIMEOUT_MS)

		assertEquals(emptyList<Throwable>(), failures)
		assertEquals(saved, datasource.load())
		assertEquals(stored, loadedDuringSave)
	}

	@Test
	fun `Delete removes the file`() = runTest {
		datasource.save(ProjectsSynchronizationData())

		datasource.delete()

		assertFalse(ffs.exists(datasource.getSyncDataPath().toOkioPath()))
	}

	private fun CountDownLatch.awaitOrFail() = check(await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) { "Timed out" }

	/** Runs hooks around every sink opened, so a test can pause a write mid-flight. */
	private class PausingFileSystem(delegate: FileSystem) : ForwardingFileSystem(delegate) {
		var beforeSink: (Path) -> Unit = {}
		var afterSink: (Path) -> Unit = {}

		override fun sink(file: Path, mustCreate: Boolean): Sink {
			beforeSink(file)
			return super.sink(file, mustCreate).also { afterSink(file) }
		}
	}

	private companion object {
		const val TIMEOUT_MS = 5_000L
	}
}
