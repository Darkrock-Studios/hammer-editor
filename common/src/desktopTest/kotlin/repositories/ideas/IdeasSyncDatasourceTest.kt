package repositories.ideas

import com.darkrockstudios.apps.hammer.base.IdeaId
import com.darkrockstudios.apps.hammer.base.http.createJsonSerializer
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettings
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.ideasrepository.IdeasDatasource
import com.darkrockstudios.apps.hammer.common.data.ideasrepository.StoryIdeaCodec
import com.darkrockstudios.apps.hammer.common.data.sync.ideassync.IdeasSyncDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.ideassync.IdeasSynchronizationData
import com.darkrockstudios.apps.hammer.common.dependencyinjection.DISPATCHER_IO
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import utils.projectsDirectoryOf
import utils.BaseTest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IdeasSyncDatasourceTest : BaseTest() {

	private lateinit var ffs: FakeFileSystem
	private lateinit var globalSettingsStore: GlobalSettingsStore
	private lateinit var datasource: IdeasSyncDatasource

	private val ideaId = IdeaId("0198c9a1-7b2e-7c43-9f6a-2d8e41b0a55c")

	@BeforeEach
	override fun setup() {
		super.setup()
		ffs = FakeFileSystem()
		globalSettingsStore = mockk<GlobalSettingsStore>()
		every { globalSettingsStore.globalSettings } returns GlobalSettings(projectsDirectory = "/projects")
		setupKoin()

		val ideasDatasource = IdeasDatasource(ffs, StoryIdeaCodec(createTomlSerializer()), projectsDirectoryOf(globalSettingsStore))
		datasource = IdeasSyncDatasource(ffs, createJsonSerializer(), projectsDirectoryOf(globalSettingsStore))
	}

	@Test
	fun `Load without a sidecar returns empty bookkeeping and hasSynced is false`() = runTest {
		assertFalse(datasource.hasSynced())
		assertEquals(IdeasSynchronizationData(), datasource.load())
	}

	@Test
	fun `Save creates the sidecar and marks the install as synced`() = runTest {
		datasource.save(IdeasSynchronizationData(baselines = mapOf(ideaId to "hash-1")))

		assertTrue(datasource.hasSynced())
		assertEquals(mapOf(ideaId to "hash-1"), datasource.load().baselines)
	}

	@Test
	fun `Corrupt sidecar recovers as empty bookkeeping`() = runTest {
		val path = datasource.getSyncDataPath().toOkioPath()
		ffs.write(path) { writeUtf8("{ not json !!!") }

		assertEquals(IdeasSynchronizationData(), datasource.load())
	}

	@Test
	fun `Pending delete is only recorded once a sync has happened`() = runTest {
		datasource.recordPendingDelete(ideaId)
		assertFalse(datasource.hasSynced())

		datasource.save(IdeasSynchronizationData(baselines = mapOf(ideaId to "hash-1")))
		datasource.recordPendingDelete(ideaId)

		val data = datasource.load()
		assertEquals(setOf(ideaId), data.pendingDeletes)
		assertTrue(data.baselines.isEmpty(), "delete must drop the idea's baseline")
	}

	@Test
	fun `Update round-trips through disk`() = runTest {
		datasource.save(IdeasSynchronizationData())

		datasource.update { it.copy(baselines = it.baselines + (ideaId to "h1")) }
		datasource.update { it.copy(pendingDeletes = it.pendingDeletes + IdeaId("other")) }

		val data = datasource.load()
		assertEquals(mapOf(ideaId to "h1"), data.baselines)
		assertEquals(setOf(IdeaId("other")), data.pendingDeletes)
	}

	@Test
	fun `Concurrent updates both land`() = runTest {
		val otherId = IdeaId("0198c9a1-7b2e-7c43-9f6a-2d8e41b0a55d")
		datasource.save(IdeasSynchronizationData())

		listOf(ideaId, otherId).map { id ->
			async { datasource.update { it.copy(pendingDeletes = it.pendingDeletes + id) } }
		}.awaitAll()

		assertEquals(setOf(ideaId, otherId), datasource.load().pendingDeletes)
	}

	@Test
	fun `A load during a save reads the stored data and leaves the saved data`() = runTest {
		// Blocking IO on two threads needs a dispatcher that runs in place.
		setupKoin(module { single<CoroutineContext>(named(DISPATCHER_IO)) { UnconfinedTestDispatcher(scope.testScheduler) } })
		ffs.emulateUnix()
		val fs = PausingFileSystem(ffs)
		val pausing = IdeasSyncDatasource(fs, createJsonSerializer(), projectsDirectoryOf(globalSettingsStore))
		val stored = IdeasSynchronizationData(pendingDeletes = setOf(ideaId))
		val saved = IdeasSynchronizationData(pendingDeletes = setOf(ideaId, IdeaId("other")))
		pausing.save(stored)

		val writerOpened = CountDownLatch(1)
		val readerDoneReading = CountDownLatch(1)
		val writerDone = CountDownLatch(1)
		val failures = mutableListOf<Throwable>()
		var loadedDuringSave: IdeasSynchronizationData? = null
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
