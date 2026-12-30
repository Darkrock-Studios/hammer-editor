package repositories.scenedraft

import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.drafts.DraftDef
import com.darkrockstudios.apps.hammer.common.data.drafts.SceneDraftsDatasource
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import kotlinx.coroutines.test.runTest
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testProjectId
import utils.BaseTest
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant

class SceneDraftsReIdSceneTest : BaseTest() {

	private lateinit var ffs: FakeFileSystem
	private lateinit var datasource: SceneDraftsDatasource

	/** How many more moves succeed before one fails, or null for no limit. */
	private var movesLeft: Int? = null

	private val projectDef = ProjectDef(
		id = testProjectId("Test Project"),
		name = "Test Project",
		path = "/projects/Test Project".toPath().toHPath(),
	)

	@BeforeEach
	override fun setup() {
		super.setup()
		ffs = FakeFileSystem()
		ffs.createDirectories(projectDef.path.toOkioPath())
		datasource = SceneDraftsDatasource(projectDef, object : ForwardingFileSystem(ffs) {
			override fun atomicMove(source: Path, target: Path) {
				movesLeft?.let {
					if (it == 0) throw IOException("stopped")
					movesLeft = it - 1
				}
				super.atomicMove(source, target)
			}
		})
		listOf(7, 8).forEach { datasource.storeDraft(draft(it), "text $it") }
	}

	private fun draft(id: Int) =
		DraftDef(id = id, sceneId = 3, draftTimestamp = Instant.fromEpochSeconds(1000L + id), draftName = "Draft $id")

	@Test
	fun `every draft moves to the scene's new id`() = runTest {
		datasource.reIdScene(oldId = 3, newId = 9)

		assertEquals(listOf(7, 8), datasource.findDrafts(9).map { it.id })
		assertEquals("text 7", datasource.loadDraftContent(datasource.findDrafts(9).first()))
		assertEquals(listOf(9), datasource.getSceneIdsThatHaveDrafts())
	}

	@Test
	fun `no draft is lost when it stops partway, and a retry finishes it`() = runTest {
		movesLeft = 1
		assertFailsWith<IOException> { datasource.reIdScene(oldId = 3, newId = 9) }
		movesLeft = null

		assertEquals(setOf(7, 8), datasource.getAllDrafts().map { it.id }.toSet())

		datasource.reIdScene(oldId = 3, newId = 9)
		assertEquals(listOf(7, 8), datasource.findDrafts(9).map { it.id })
	}

	@Test
	fun `a file that isn't a draft moves with them under its own name`() = runTest {
		val drafts = datasource.getDraftsDirectory().toOkioPath()
		ffs.write(drafts / "3" / "notes.txt") { writeUtf8("keep me") }

		datasource.reIdScene(oldId = 3, newId = 9)

		assertEquals("keep me", ffs.read(drafts / "9" / "notes.txt") { readUtf8() })
		assertEquals(listOf(7, 8), datasource.findDrafts(9).map { it.id })
	}

	@Test
	fun `a draft downloaded under another scene replaces the copy under its old one`() = runTest {
		datasource.insertSyncDraft(
			ApiProjectEntity.SceneDraftEntity(
				id = 7,
				sceneId = 9,
				created = draft(7).draftTimestamp,
				name = "Draft 7",
				content = "downloaded",
			)
		)

		val stored = datasource.getAllDrafts().single { it.id == 7 }
		assertEquals(9, stored.sceneId)
		assertEquals("downloaded", datasource.loadDraftContent(stored))
		assertEquals(listOf(8), datasource.findDrafts(3).map { it.id })
	}
}
