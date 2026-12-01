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
	fun `Overlapping saves both complete in the order they began`() = runTest {
		val (fs, hooked) = hookedDatasource()
		val firstSave = pauseInside({ fs.beforeMove = it }) { hooked.save(stored) }

		val secondSave = async { hooked.save(saved) }
		runCurrent()
		firstSave.finish()
		secondSave.await()

		assertEquals(saved, hooked.load())
	}

	/** [ffs] keeps its default of refusing to move or delete an open file, as Windows does. */
	private fun hookedDatasource(): Pair<HookedFileSystem, IdeasSyncDatasource> {
		// Blocking IO on two threads needs a dispatcher that runs in place.
		setupKoin(module { single<CoroutineContext>(named(DISPATCHER_IO)) { UnconfinedTestDispatcher(scope.testScheduler) } })
		val fs = HookedFileSystem(ffs, datasource.getSyncDataPath().toOkioPath())
		return fs to IdeasSyncDatasource(fs, createJsonSerializer(), projectsDirectoryOf(globalSettingsStore))
	}

	private val stored get() = IdeasSynchronizationData(pendingDeletes = setOf(ideaId))
	private val saved get() = IdeasSynchronizationData(pendingDeletes = setOf(ideaId, IdeaId("other")))
}
