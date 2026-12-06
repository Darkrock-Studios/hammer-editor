package repositories.timeline

import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineContainer
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineDatasource
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineEvent
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.ForwardingFileSystem
import okio.ForwardingSink
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testProjectId
import utils.BaseTest
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A save, failed or in progress, must never leave the timeline's file half-written. */
class TimeLineDatasourceAtomicSaveTest : BaseTest() {

	private lateinit var ffs: FakeFileSystem
	private lateinit var datasource: TimeLineDatasource
	private val toml = createTomlSerializer()

	/** When set, every write gets partway through and then fails. */
	private var failWrites = false

	/** When set, runs while a write is partway through, before it finishes. */
	private var midWrite: (() -> Unit)? = null

	private val projectDef = ProjectDef(
		id = testProjectId("Test Project"),
		name = "Test Project",
		path = "/projects/Test Project".toPath().toHPath(),
	)

	private val original = TimeLineContainer(
		listOf(TimeLineEvent(id = 1, order = 0, title = "The original event", content = "Before the edit"))
	)
	private val edited = TimeLineContainer(
		listOf(
			TimeLineEvent(id = 1, order = 0, title = "The edited event", content = "After the edit"),
			TimeLineEvent(id = 2, order = 1, title = "A new event", content = "Added in the same save"),
		)
	)

	@BeforeEach
	override fun setup() {
		super.setup()
		setupKoin()
		ffs = FakeFileSystem()
		val interrupting = object : ForwardingFileSystem(ffs) {
			override fun sink(file: Path, mustCreate: Boolean): Sink {
				val sink = super.sink(file, mustCreate)
				return object : ForwardingSink(sink) {
					override fun write(source: Buffer, byteCount: Long) {
						super.write(source, minOf(byteCount, 4))
						midWrite?.invoke()
						if (failWrites) throw IOException("disk full")
						super.write(source, byteCount - minOf(byteCount, 4))
					}
				}
			}
		}
		datasource = TimeLineDatasource(interrupting, toml)
	}

	@AfterEach
	override fun tearDown() {
		super.tearDown()
		ffs.checkNoOpenFiles()
	}

	private fun timelinePath() = TimeLineDatasource.getTimelineFilePath(projectDef).toOkioPath()

	private fun timelineFiles() = ffs.list(timelinePath().parent!!)

	/** What another reader gets from the file right now, through the datasource's own loader. */
	private fun readNow(): TimeLineContainer? =
		TimeLineDatasource.loadTimelineOrNull(timelinePath().toHPath(), ffs, toml)

	@Test
	fun `a reader during a save sees the old timeline, not a half-written one`() = runTest {
		datasource.storeTimeline(original, projectDef)
		val seen = mutableListOf<TimeLineContainer?>()
		midWrite = { seen += readNow() }

		datasource.storeTimeline(edited, projectDef)

		assertTrue(seen.isNotEmpty(), "the read should have happened mid-write")
		assertEquals(listOf(original), seen.distinct())
		assertEquals(edited, datasource.loadTimeline(projectDef))
		assertEquals(listOf(timelinePath()), timelineFiles())
	}

	@Test
	fun `a failed save keeps the old timeline and leaves nothing behind`() = runTest {
		datasource.storeTimeline(original, projectDef)
		failWrites = true

		assertFailsWith<IOException> { datasource.storeTimeline(edited, projectDef) }

		assertEquals(original, datasource.loadTimeline(projectDef))
		assertEquals(listOf(timelinePath()), timelineFiles())
	}

	@Test
	fun `a failed first save leaves no timeline file`() = runTest {
		failWrites = true

		assertFailsWith<IOException> { datasource.storeTimeline(original, projectDef) }

		assertEquals(emptyList(), timelineFiles())
		assertEquals(TimeLineContainer(emptyList()), datasource.loadTimeline(projectDef))
	}
}
