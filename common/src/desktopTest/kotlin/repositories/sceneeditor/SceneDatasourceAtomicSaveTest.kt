package repositories.sceneeditor

import PROJECT_1_NAME
import com.darkrockstudios.apps.hammer.common.data.SceneBuffer
import com.darkrockstudios.apps.hammer.common.data.SceneContent
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.UpdateSource
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneDatasource
import com.darkrockstudios.apps.hammer.common.fileio.okio.isLeftoverAtomicWrite
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import createProject
import getProjectDef
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.ForwardingFileSystem
import okio.ForwardingSink
import okio.IOException
import okio.Path
import okio.Sink
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import utils.BaseTest
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A failed or interrupted save must leave a scene's file as it was. */
class SceneDatasourceAtomicSaveTest : BaseTest() {

	private lateinit var ffs: FakeFileSystem
	private lateinit var datasource: SceneDatasource
	private lateinit var scene: SceneItem
	private lateinit var scenePath: Path

	/** When set, every write gets partway through and then fails. */
	private var failWrites = false

	/** Runs after each directory listing. */
	private var afterList: ((Path) -> Unit)? = null

	/** Runs as a temp file is opened, before its content is written. */
	private var onTempWrite: (() -> Unit)? = null

	@BeforeEach
	override fun setup() {
		super.setup()
		ffs = FakeFileSystem()
		createProject(ffs, PROJECT_1_NAME)
		val failing = object : ForwardingFileSystem(ffs) {
			override fun list(dir: Path): List<Path> = super.list(dir).also { afterList?.invoke(dir) }

			override fun sink(file: Path, mustCreate: Boolean): Sink {
				if (file.name.endsWith(".tmp")) onTempWrite?.also { onTempWrite = null }?.invoke()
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
		datasource = SceneDatasource(getProjectDef(PROJECT_1_NAME), failing)
		scenePath = datasource.resolveScenePathFromFilesystem(3)!!.toOkioPath()
		scene = datasource.getSceneFromPath(datasource.resolveScenePathFromFilesystem(3)!!)
	}

	@AfterEach
	override fun tearDown() {
		super.tearDown()
		ffs.checkNoOpenFiles()
	}

	private fun buffer(text: String) = SceneBuffer(SceneContent(scene, text), source = UpdateSource.Editor)

	private fun bufferPath() = datasource.getSceneBufferDirectory().toOkioPath() / "${scene.id}.md"

	/** [dir] holds exactly [expected] files, so no temp file was left behind. */
	private fun assertFiles(dir: Path, vararg expected: Path) {
		assertEquals(expected.map { it.name }.sorted(), ffs.list(dir).filter { ffs.metadata(it).isRegularFile }.map { it.name }.sorted())
	}

	private fun read(path: Path) = ffs.read(path) { readUtf8() }

	@Test
	fun `a failed save keeps the scene's old text`() = runTest {
		val original = read(scenePath)
		val siblings = ffs.list(scenePath.parent!!)
		failWrites = true

		assertFalse(datasource.storeSceneBuffer(buffer("An edit that never lands"), datasource.resolveScenePathFromFilesystem(3)!!))

		assertEquals(original, read(scenePath))
		assertEquals(siblings, ffs.list(scenePath.parent!!))
	}

	@Test
	fun `a save does not bring back a scene deleted while it was writing`() = runTest {
		onTempWrite = { ffs.delete(scenePath) }

		assertFalse(datasource.storeSceneBuffer(buffer("Saved as it was deleted"), datasource.resolveScenePathFromFilesystem(3)!!))

		assertFalse(ffs.exists(scenePath))
		assertEquals(emptyList(), ffs.list(scenePath.parent!!).filter { isLeftoverAtomicWrite(it) })
	}

	@Test
	fun `a failed sync write keeps the scene's old text`() = runTest {
		val original = read(scenePath)
		val siblings = ffs.list(scenePath.parent!!)
		failWrites = true

		assertFalse(
			datasource.storeSceneMarkdownRaw(
				SceneContent(scene, "A synced edit that never lands"),
				datasource.resolveScenePathFromFilesystem(3)!!,
			)
		)

		assertEquals(original, read(scenePath))
		assertEquals(siblings, ffs.list(scenePath.parent!!))
	}

	@Test
	fun `a failed temp buffer save keeps the old buffer`() = runTest {
		datasource.storeTempSceneBuffer(buffer("Unsaved work"))
		failWrites = true

		assertFalse(datasource.storeTempSceneBuffer(buffer("Newer unsaved work that never lands")))

		assertEquals("Unsaved work", read(bufferPath()))
		assertFiles(bufferPath().parent!!, bufferPath())
	}

	@Test
	fun `a failed temp buffer rewrite keeps the old buffer`() = runTest {
		datasource.storeTempSceneBuffer(buffer("Unsaved work"))
		failWrites = true

		assertFailsWith<IOException> { datasource.updateTempSceneBuffer(scene) { "$it, rewritten" } }

		assertEquals("Unsaved work", read(bufferPath()))
		assertFiles(bufferPath().parent!!, bufferPath())
	}

	@Test
	fun `a failed archived scene create leaves no file behind`() = runTest {
		val archived = scene.copy(id = 99, name = "Synced", archived = true)
		val archiveDir = datasource.getArchivedDirectory().toOkioPath()
		val before = ffs.list(archiveDir)
		failWrites = true

		assertFailsWith<IOException> { datasource.createArchivedSceneFile(archived, "Archived text") }

		assertEquals(before, ffs.list(archiveDir))
	}

	@Test
	fun `an empty group holding only a leftover temp file can be deleted`() = runTest {
		val groupPath = datasource.getSceneDirectory().toOkioPath() / "9~Emptied~20"
		datasource.createNewScene(groupPath.toHPath())
		ffs.write(groupPath / ".0123456789abcdef.tmp") { writeUtf8("partial") }
		val group = SceneItem(scene.projectDef, SceneItem.Type.Group, id = 20, name = "Emptied", order = 9)

		assertTrue(datasource.deleteGroup(group))

		assertFalse(ffs.exists(groupPath))
	}

	@Test
	fun `a group holding a file that is not a leftover temp is not deleted`() = runTest {
		val groupPath = datasource.getSceneDirectory().toOkioPath() / "9~Emptied~20"
		datasource.createNewScene(groupPath.toHPath())
		ffs.write(groupPath / "notes.txt") { writeUtf8("the author's") }
		val group = SceneItem(scene.projectDef, SceneItem.Type.Group, id = 20, name = "Emptied", order = 9)

		assertFalse(datasource.deleteGroup(group))

		assertTrue(ffs.exists(groupPath / "notes.txt"))
	}

	@Test
	fun `a file added to a group while it is being deleted is kept`() = runTest {
		val groupPath = datasource.getSceneDirectory().toOkioPath() / "9~Emptied~20"
		datasource.createNewScene(groupPath.toHPath())
		ffs.write(groupPath / ".0123456789abcdef.tmp") { writeUtf8("partial") }
		val group = SceneItem(scene.projectDef, SceneItem.Type.Group, id = 20, name = "Emptied", order = 9)
		afterList = { dir ->
			if (dir == groupPath) {
				afterList = null
				ffs.write(groupPath / "1~Arrived~21.md") { writeUtf8("A scene synced in") }
			}
		}

		assertFalse(datasource.deleteGroup(group))

		assertEquals("A scene synced in", read(groupPath / "1~Arrived~21.md"))
	}

	@Test
	fun `leftover temp files are not read as scenes`() = runTest {
		val tempName = ".0123456789abcdef.tmp"
		val archivedBefore = datasource.getArchivedScenes()
		ffs.write(scenePath.parent!! / tempName) { writeUtf8("partial") }
		ffs.write(datasource.getArchivedDirectory().toOkioPath() / tempName) { writeUtf8("partial") }
		ffs.write(datasource.getSceneBufferDirectory().toOkioPath() / tempName) { writeUtf8("partial") }
		datasource.loadSceneTree(scene)

		assertFalse(datasource.getAllScenePaths().any { it.name == tempName })
		assertEquals(archivedBefore, datasource.getArchivedScenes())
		assertEquals(emptyList(), datasource.getSceneTempBufferContents())
	}
}
