package repositories.syncdata

import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.base.http.createJsonSerializer
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.id.datasources.EncyclopediaIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.ImageIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.NotesIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.SceneDraftIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.SceneIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.TimeLineEventIdDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.EntityOriginalState
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectSynchronizationData
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournalDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournalDatasource.Companion.SYNC_FILE_NAME
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.clearProjectSyncBaseline
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.markProjectRestored
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.readProjectSyncData
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.writeProjectSyncData
import com.darkrockstudios.apps.hammer.common.dependencyinjection.DISPATCHER_IO
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import createProject
import getProjectDef
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.Json
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.koin.core.qualifier.named
import org.koin.dsl.module
import utils.BaseTest
import utils.HookedFileSystem
import utils.PausedCall
import utils.ThreadedCall
import utils.pauseInside
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Two writers of one journal, the first held after it has read the journal and before its write
 * lands. A writer that reads, changes and writes with nothing held in between loses the other's change.
 */
@Timeout(10)
class SyncJournalLostUpdateTest : BaseTest() {

	private lateinit var ffs: FakeFileSystem
	private lateinit var fs: HookedFileSystem
	private lateinit var datasource: SyncJournalDatasource
	private lateinit var journal: SyncJournal
	private val json: Json = createJsonSerializer()
	private val projectDef: ProjectDef = getProjectDef(PROJECT_2_NAME)
	private var beforeSave: () -> Unit = {}

	@BeforeEach
	override fun setup() {
		super.setup()
		ffs = FakeFileSystem()
		createProject(ffs, PROJECT_2_NAME)
		fs = HookedFileSystem(ffs, projectDef.path.toOkioPath() / SYNC_FILE_NAME)
		// Blocking IO on two threads needs a dispatcher that runs in place.
		setupKoin(module {
			single<CoroutineContext>(named(DISPATCHER_IO)) { UnconfinedTestDispatcher(scope.testScheduler) }
			single { SceneIdDatasource(ffs) }
			single { NotesIdDatasource(ffs) }
			single { EncyclopediaIdDatasource(ffs) }
			single { TimeLineEventIdDatasource(ffs, createTomlSerializer()) }
			single { SceneDraftIdDatasource(ffs) }
			single { ImageIdDatasource(ffs) }
		})
		// A whole-file save is a write too: holding the writer at its start covers one that saves outside any lock.
		datasource = spyk(SyncJournalDatasource(projectDef, fs, json))
		every { datasource.saveSyncData(any()) } answers {
			beforeSave()
			callOriginal()
		}
		val globalSettingsStore = mockk<GlobalSettingsStore> {
			every { hasServer } returns true
		}
		journal = SyncJournal(projectDef, globalSettingsStore, mockk(), datasource)
		writeProjectSyncData(projectDef, ffs, json, base)
	}

	private fun <T> holdBeforeWrite(call: suspend () -> T): PausedCall<T> =
		pauseInside({ hook ->
			beforeSave = hook
			fs.beforeMove = hook
		}) { call() }

	private fun <T> whileHeld(first: PausedCall<*>, second: suspend () -> T): T {
		val call = ThreadedCall { runBlocking { second() } }
		call.awaitFinishedOrParked()
		first.finish()
		return call.result()
	}

	private fun stored(): ProjectSynchronizationData = checkNotNull(readProjectSyncData(projectDef, ffs, json))

	@Test
	fun `A dirty mark and a synced hash recorded together both land`() {
		val marking = holdBeforeWrite { journal.markEntityAsDirty(1) }

		whileHeld(marking) { journal.recordSyncedHash(2, "h2-new") }

		val stored = stored()
		assertEquals(listOf(EntityOriginalState(1, "h1")), stored.dirty)
		assertEquals("h2-new", stored.syncedHashes[2])
	}

	@Test
	fun `A new id and a deletion recorded together both land`() {
		val claiming = holdBeforeWrite { journal.recordNewId(26) }

		whileHeld(claiming) { journal.recordIdDeletion(3) }

		val stored = stored()
		assertEquals(listOf(26), stored.newIds)
		assertTrue(3 in stored.deletedIds, "deletedIds: ${stored.deletedIds}")
	}

	@Test
	fun `A project hash invalidated while a synced hash is recorded stays cleared`() {
		val recording = holdBeforeWrite { journal.recordSyncedHash(2, "h2-new") }

		whileHeld(recording) { datasource.invalidateProjectHash() }

		val stored = stored()
		assertNull(stored.cachedProjectHash)
		assertNull(stored.cachedBagHash)
		assertEquals("h2-new", stored.syncedHashes[2])
	}

	@Test
	fun `A sync baseline cleared during a dirty mark stays cleared`() {
		val marking = holdBeforeWrite { journal.markEntityAsDirty(3) }

		whileHeld(marking) { clearProjectSyncBaseline(projectDef, fs, json) }

		val stored = stored()
		assertEquals(emptyMap(), stored.syncedHashes)
		assertEquals(listOf(3), stored.dirty.map { it.id })
	}

	@Test
	fun `A restore flag set during a dirty mark stays set`() {
		val marking = holdBeforeWrite { journal.markEntityAsDirty(3) }

		whileHeld(marking) { markProjectRestored(projectDef, fs, json, serverKnowsProject = true) }

		val stored = stored()
		assertTrue(stored.verifyAllEntities)
		assertEquals(listOf(3), stored.dirty.map { it.id })
	}

	@Test
	fun `A first mutation that rebuilds the journal keeps a concurrent one`() {
		ffs.delete(projectDef.path.toOkioPath() / SYNC_FILE_NAME)
		val claiming = holdBeforeWrite { journal.recordNewId(26) }

		whileHeld(claiming) { journal.markEntityAsDirty(1) }

		val stored = stored()
		assertEquals(listOf(26), stored.newIds)
		assertEquals(listOf(1), stored.dirty.map { it.id })
	}

	@Test
	fun `Creating the journal keeps a mutation made meanwhile`() {
		ffs.delete(projectDef.path.toOkioPath() / SYNC_FILE_NAME)
		val creating = holdBeforeWrite { journal.createSyncData() }

		whileHeld(creating) { journal.recordNewId(26) }

		assertEquals(listOf(26), stored().newIds)
	}

	private companion object {
		val base = ProjectSynchronizationData(
			lastId = 25,
			newIds = emptyList(),
			lastSync = Instant.fromEpochSeconds(1_000_000),
			dirty = emptyList(),
			deletedIds = setOf(24, 25),
			syncedHashes = mapOf(1 to "h1", 2 to "h2", 3 to "h3"),
			cachedProjectHash = "cached",
			cachedBagHash = "cached",
		)
	}
}
