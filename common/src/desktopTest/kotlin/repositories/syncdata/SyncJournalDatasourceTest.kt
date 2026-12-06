package repositories.syncdata

import com.darkrockstudios.apps.hammer.base.http.createJsonSerializer
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectSynchronizationData
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournalDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournalDatasource.Companion.SYNC_FILE_NAME
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.clearProjectSyncBaseline
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.writeProjectSyncData
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okio.Path
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testProjectId
import utils.BaseTest
import utils.HookedFileSystem
import utils.HookedFileSystem.Companion.MOVE_FINISHED
import utils.HookedFileSystem.Companion.MOVE_STARTED
import utils.HookedFileSystem.Companion.READ_CLOSED
import utils.HookedFileSystem.Companion.READ_OPENED
import utils.ThreadedCall
import utils.pauseInside
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Instant

/** [ffs] keeps its default of refusing to move or delete an open file, as Windows does. */
class SyncJournalDatasourceTest : BaseTest() {

	private lateinit var ffs: FakeFileSystem
	private lateinit var fs: HookedFileSystem
	private lateinit var json: Json
	private val projectDef = ProjectDef(
		id = testProjectId("Alpha"),
		name = "Alpha",
		path = HPath("/projects/Alpha", "Alpha", true),
	)
	private val journalPath: Path = projectDef.path.toOkioPath() / SYNC_FILE_NAME

	@BeforeEach
	override fun setup() {
		super.setup()
		ffs = FakeFileSystem()
		ffs.createDirectories(projectDef.path.toOkioPath())
		fs = HookedFileSystem(ffs, journalPath)
		json = createJsonSerializer()
	}

	private fun datasource() = SyncJournalDatasource(projectDef, fs, json)

	@Test
	fun `A save waits for a load that has the file open`() {
		datasource().saveSyncData(stored)
		fs.events.clear()
		val loading = pauseInside({ fs.whileReading = it }) { datasource().loadSyncDataOrNull() }

		val saving = ThreadedCall { datasource().saveSyncData(saved) }
		saving.awaitFinishedOrParked()
		val loaded = loading.finish()
		saving.result()

		assertEquals(stored, loaded)
		assertEquals(listOf(READ_OPENED, READ_CLOSED, MOVE_STARTED, MOVE_FINISHED), fs.events)
		assertEquals(saved, runBlocking { datasource().loadSyncDataOrNull() })
	}

	@Test
	fun `A load waits for a save that is mid-move`() {
		datasource().saveSyncData(stored)
		fs.events.clear()
		val saving = pauseInside({ fs.beforeMove = it }) { datasource().saveSyncData(saved) }

		val loading = ThreadedCall { runBlocking { datasource().loadSyncDataOrNull() } }
		loading.awaitFinishedOrParked()
		saving.finish()

		assertEquals(saved, loading.result())
		assertEquals(listOf(MOVE_STARTED, MOVE_FINISHED, READ_OPENED, READ_CLOSED), fs.events)
	}

	@Test
	fun `A scope-less write waits for a load that has the file open`() {
		datasource().saveSyncData(stored)
		val loading = pauseInside({ fs.whileReading = it }) { datasource().loadSyncDataOrNull() }

		val writing = ThreadedCall { writeProjectSyncData(projectDef, fs, json, saved) }
		writing.awaitFinishedOrParked()
		val loaded = loading.finish()
		writing.result()

		assertEquals(stored, loaded)
		assertEquals(saved, runBlocking { datasource().loadSyncDataOrNull() })
	}

	@Test
	fun `Deleting a corrupt journal waits for a load that has the file open`() {
		ffs.write(journalPath) { writeUtf8("}{ not valid json") }
		val loading = pauseInside({ fs.whileReading = it }) { datasource().loadSyncDataOrNull() }

		val clearing = ThreadedCall { clearProjectSyncBaseline(projectDef, fs, json) }
		clearing.awaitFinishedOrParked()
		val loaded = loading.finish()
		clearing.result()

		assertNull(loaded)
		assertFalse(ffs.exists(journalPath))
	}

	private companion object {
		val stored = ProjectSynchronizationData(
			lastId = 1,
			newIds = listOf(1),
			lastSync = Instant.DISTANT_PAST,
			dirty = emptyList(),
			deletedIds = emptySet(),
		)
		val saved = stored.copy(lastId = 2, newIds = listOf(1, 2))
	}
}
