package repositories.scenedraft

import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.drafts.DraftDef
import com.darkrockstudios.apps.hammer.common.data.drafts.SceneDraftsDatasource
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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Instant

/** A failed or interrupted save must leave a draft's file as it was. */
class SceneDraftsDatasourceAtomicSaveTest : BaseTest() {

	private lateinit var ffs: FakeFileSystem
	private lateinit var datasource: SceneDraftsDatasource

	/** When set, every write gets partway through and then fails. */
	private var failWrites = false

	/** Runs as a temp file is opened, before its content is written. */
	private var onTempWrite: (() -> Unit)? = null

	private val projectDef = ProjectDef(
		id = testProjectId("Test Project"),
		name = "Test Project",
		path = "/projects/Test Project".toPath().toHPath(),
	)

	private val draft = DraftDef(id = 7, sceneId = 3, draftTimestamp = Instant.fromEpochSeconds(1000), draftName = "First")

	@BeforeEach
	override fun setup() {
		super.setup()
		ffs = FakeFileSystem()
		ffs.createDirectories(projectDef.path.toOkioPath())
		val failing = object : ForwardingFileSystem(ffs) {
			override fun sink(file: Path, mustCreate: Boolean): Sink {
				if (file.name.endsWith(".tmp")) onTempWrite?.invoke()
				val sink = super.sink(file, mustCreate)
				if (!failWrites) return sink
				return object : ForwardingSink(sink) {
					override fun write(source: Buffer, byteCount: Long) {
						super.write(source, minOf(byteCount, 4))
						throw IOException("disk full")
					}
				}
			}
		}
		datasource = SceneDraftsDatasource(projectDef, failing)
	}

	@AfterEach
	override fun tearDown() {
		super.tearDown()
		ffs.checkNoOpenFiles()
	}

	private fun draftPath() = datasource.getDraftPath(draft).toOkioPath()

	private fun draftFiles() = ffs.listOrNull(draftPath().parent!!) ?: emptyList()

	/** The draft's file holds [text] and is the only file in its directory. */
	private fun assertOnlyDraft(text: String) {
		assertEquals(text, ffs.read(draftPath()) { readUtf8() })
		assertEquals(listOf(draftPath()), draftFiles())
	}

	@Test
	fun `a failed update keeps the draft's old text`() = runTest {
		datasource.storeDraft(draft, "The original draft")
		failWrites = true

		assertFailsWith<IOException> { datasource.updateDraftContent(draft, "An edit that never lands") }

		assertOnlyDraft("The original draft")
	}

	@Test
	fun `a failed sync write keeps the draft's old text`() = runTest {
		datasource.storeDraft(draft, "The original draft")
		failWrites = true

		assertFailsWith<IOException> {
			datasource.insertSyncDraft(
				ApiProjectEntity.SceneDraftEntity(
					id = draft.id,
					sceneId = draft.sceneId,
					created = draft.draftTimestamp,
					name = draft.draftName,
					content = "A synced edit that never lands",
				)
			)
		}

		assertOnlyDraft("The original draft")
	}

	@Test
	fun `a failed create leaves no draft file behind`() = runTest {
		failWrites = true

		assertFailsWith<IOException> { datasource.storeDraft(draft, "Never written") }

		assertEquals(emptyList(), draftFiles())
	}

	@Test
	fun `creating a draft over an existing file fails and keeps the existing one`() = runTest {
		datasource.storeDraft(draft, "The original draft")

		assertNull(datasource.storeDraft(draft, "A duplicate"))

		assertOnlyDraft("The original draft")
	}

	@Test
	fun `a leftover temp file is not read as a draft`() = runTest {
		datasource.storeDraft(draft, "The original draft")
		ffs.write(draftPath().parent!! / ".0123456789abcdef.tmp") { writeUtf8("partial") }

		assertEquals(listOf(draft), datasource.findDrafts(draft.sceneId))
	}

	@Test
	fun `a draft created elsewhere while one is being written is kept`() = runTest {
		onTempWrite = { ffs.write(draftPath()) { writeUtf8("Created elsewhere") } }

		assertFailsWith<IOException> { datasource.storeDraft(draft, "Never written") }

		assertOnlyDraft("Created elsewhere")
	}

	@Test
	fun `an update does not bring back a draft deleted while it was writing`() = runTest {
		datasource.storeDraft(draft, "The original draft")
		onTempWrite = { ffs.delete(draftPath()) }

		assertFalse(datasource.updateDraftContent(draft, "Updated as it was deleted"))

		assertEquals(emptyList(), draftFiles())
	}
}
