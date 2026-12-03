package integration

import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ApiSceneType
import com.darkrockstudios.apps.hammer.base.validate.ProjectNameValidator
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.references.TimelineReferenceRemapper
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogLevel
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogMessage
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers.ClientSceneSynchronizer
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import utils.TestStrRes
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Scenes and groups downloaded by sync, named in ways the editor's input limits would not allow. */
class SceneSyncNameIntegrationTest : BaseIntegrationTest() {

	private suspend fun newSynchronizer(): ClientSceneSynchronizer {
		configureProject(PROJECT_2_NAME)
		sceneEditorRepository.initializeSceneEditor()
		return ClientSceneSynchronizer(
			projectDef = projectDef,
			sceneEditorRepository = sceneEditorRepository,
			sceneEditorService = sceneEditorService,
			draftRepository = mockk(relaxed = true),
			serverProjectApi = mockk(),
			timelineReferenceRemapper = TimelineReferenceRemapper(mockk(relaxed = true)),
			strRes = TestStrRes(),
		)
	}

	private fun serverScene(
		id: Int,
		name: String,
		type: ApiSceneType = ApiSceneType.Scene,
		order: Int = 5,
		path: List<Int> = listOf(0),
		archived: Boolean = false,
	) = ApiProjectEntity.SceneEntity(
		id = id,
		sceneType = type,
		order = order,
		name = name,
		path = path,
		content = if (type == ApiSceneType.Scene) "server words" else "",
		archived = archived,
	)

	/** The names the scene files on disk carry, read back from a fresh load. */
	private suspend fun namesOnDisk(): Map<Int, String> {
		sceneEditorRepository.reloadTreeFromDisk()
		return sceneEditorRepository.rawTree.root()
			.map { it.value }
			.filterNot { it.isRootScene }
			.associate { it.id to it.name } +
			sceneEditorRepository.getArchivedScenes().associate { it.id to it.name }
	}

	private fun sceneFileNamesOnDisk(): List<String> =
		ffs.listRecursively(sceneDatasource.getSceneDirectory().toOkioPath()).map { it.name }.toList()

	@Test
	fun `a new scene named beyond the input limits is created as the server names it`() = runTest {
		val sync = newSynchronizer()

		val stored = listOf(
			serverScene(id = 50, name = OVER_LIMIT_NAME, order = 5),
			serverScene(id = 51, name = "Scene #2 @ home", order = 6),
		).map { sync.storeEntity(it, syncId = "sync", onLog = {}) }
		sync.finalizeSync()

		assertEquals(listOf(true, true), stored)
		val names = namesOnDisk()
		assertEquals(OVER_LIMIT_NAME, names[50])
		assertEquals("Scene #2 @ home", names[51])
	}

	@Test
	fun `a new group named beyond the input limits is created as the server names it`() = runTest {
		val sync = newSynchronizer()

		val stored = sync.storeEntity(
			serverScene(id = 50, name = OVER_LIMIT_NAME, type = ApiSceneType.Group),
			syncId = "sync",
			onLog = {},
		)
		sync.finalizeSync()

		assertTrue(stored)
		assertEquals(SceneItem.Type.Group, sceneEditorRepository.getSceneItemFromId(50)?.type)
		assertEquals(OVER_LIMIT_NAME, namesOnDisk()[50])
	}

	@Test
	fun `an existing scene renamed beyond the input limits takes the server name`() = runTest {
		val sync = newSynchronizer()

		val stored = sync.storeEntity(serverScene(id = 1, name = OVER_LIMIT_NAME, order = 0), "sync", {})
		sync.finalizeSync()

		assertTrue(stored)
		assertEquals(OVER_LIMIT_NAME, namesOnDisk()[1])
	}

	@Test
	fun `a new scene or group whose name no file can hold is refused and nothing is created`() = runTest {
		val sync = newSynchronizer()
		val logs = mutableListOf<SyncLogMessage>()

		val stored = listOf(
			serverScene(id = 50, name = "Bad~Name"),
			serverScene(id = 51, name = "  "),
			serverScene(id = 52, name = "名".repeat(90)),
			serverScene(id = 53, name = "Bad~Group", type = ApiSceneType.Group),
		).map { sync.storeEntity(it, syncId = "sync", onLog = { log -> logs.add(log) }) }
		sync.finalizeSync()

		assertEquals(listOf(false, false, false, false), stored)
		assertEquals(emptySet(), namesOnDisk().keys.intersect(setOf(50, 51, 52, 53)))
		assertEquals(4, logs.count { it.level == SyncLogLevel.WARN })
	}

	@Test
	fun `a new scene whose file name is exactly at the limit is stored`() = runTest {
		val sync = newSynchronizer()
		// Five root siblings: "5~<name>~50.md" is exactly 255 bytes.
		val name = "n".repeat(MAX_FILENAME_BYTES - "5~~50.md".length)

		val stored = sync.storeEntity(serverScene(id = 50, name = name, order = 5), "sync", {})
		sync.finalizeSync()

		assertTrue(stored)
		assertEquals(name, namesOnDisk()[50])
		assertEquals(listOf("5~$name~50.md"), sceneFileNamesOnDisk().filter { it.endsWith("~50.md") })
	}

	@Test
	fun `a new scene whose file name is one byte past the limit is refused and nothing is created`() = runTest {
		val sync = newSynchronizer()
		val name = "n".repeat(MAX_FILENAME_BYTES - "5~~50.md".length + 1)

		val stored = sync.storeEntity(serverScene(id = 50, name = name, order = 5), "sync", {})

		assertFalse(stored)
		assertNull(sceneEditorRepository.getSceneItemFromId(50))
		assertEquals(emptyList(), sceneFileNamesOnDisk().filter { it.endsWith("~50.md") })
	}

	@Test
	fun `an existing scene renamed to a name exactly filling its file name takes it`() = runTest {
		val sync = newSynchronizer()
		val name = "n".repeat(MAX_FILENAME_BYTES - "0~~1.md".length)

		val stored = sync.storeEntity(serverScene(id = 1, name = name, order = 0), "sync", {})
		sync.finalizeSync()

		assertTrue(stored)
		assertEquals(name, namesOnDisk()[1])
	}

	@Test
	fun `a new scene is measured with its order padded to the directory width`() = runTest {
		val sync = newSynchronizer()
		// Ten root siblings, so the writer pads a new scene's order to two digits.
		(51..55).forEach { id -> sync.storeEntity(serverScene(id = id, name = "Scene $id", order = id - 45), "sync", {}) }
		val fitsUnpaddedOnly = "n".repeat(MAX_FILENAME_BYTES - "5~~50.md".length)
		val fitsPadded = "n".repeat(MAX_FILENAME_BYTES - "05~~49.md".length)

		val refused = sync.storeEntity(serverScene(id = 50, name = fitsUnpaddedOnly, order = 5), "sync", {})
		val refusedLeftNoNode = sceneEditorRepository.getSceneItemFromId(50) == null
		val refusedLeftNoFile = sceneFileNamesOnDisk().none { it.endsWith("~50.md") }
		val stored = sync.storeEntity(serverScene(id = 49, name = fitsPadded, order = 5), "sync", {})

		assertFalse(refused)
		assertTrue(refusedLeftNoNode)
		assertTrue(refusedLeftNoFile)
		assertTrue(stored)
		assertEquals(listOf("05~$fitsPadded~49.md"), sceneFileNamesOnDisk().filter { it.endsWith("~49.md") })
	}

	/** Gives the root eleven children, so the writer pads a new root item's order to two digits. */
	private suspend fun ClientSceneSynchronizer.fillRootToElevenChildren() {
		(51..56).forEach { id -> storeEntity(serverScene(id = id, name = "Scene $id", order = id - 45), "sync", {}) }
	}

	private fun archivedFileNames(): List<String> {
		val archiveDir = getArchivedDirectory().toOkioPath()
		return if (ffs.exists(archiveDir)) ffs.list(archiveDir).map { it.name } else emptyList()
	}

	@Test
	fun `a new group whose directory name is exactly at the limit is stored`() = runTest {
		val sync = newSynchronizer()
		sync.fillRootToElevenChildren()
		// "05~<name>~50" is exactly 255 bytes; as a scene file it would be 258.
		val name = "n".repeat(MAX_FILENAME_BYTES - "05~~50".length)

		val stored = sync.storeEntity(serverScene(id = 50, name = name, type = ApiSceneType.Group, order = 5), "sync", {})

		assertTrue(stored)
		assertEquals(listOf("05~$name~50"), sceneFileNamesOnDisk().filter { it.endsWith("~50") })
	}

	@Test
	fun `a new group whose directory name is one byte past the limit is refused and nothing is created`() = runTest {
		val sync = newSynchronizer()
		sync.fillRootToElevenChildren()
		val name = "n".repeat(MAX_FILENAME_BYTES - "05~~50".length + 1)

		val stored = sync.storeEntity(serverScene(id = 50, name = name, type = ApiSceneType.Group, order = 5), "sync", {})

		assertFalse(stored)
		assertNull(sceneEditorRepository.getSceneItemFromId(50))
		assertEquals(emptyList(), sceneFileNamesOnDisk().filter { it.endsWith("~50") })
	}

	@Test
	fun `a new archived scene whose archived file name is exactly at the limit is stored`() = runTest {
		val sync = newSynchronizer()
		sync.fillRootToElevenChildren()
		// "<name>~50.md" is exactly 255 bytes; with the root's padded order it would be 258.
		val name = "n".repeat(MAX_FILENAME_BYTES - "~50.md".length)

		val stored = sync.storeEntity(serverScene(id = 50, name = name, path = emptyList(), archived = true), "sync", {})

		assertTrue(stored)
		assertEquals(listOf("$name~50.md"), archivedFileNames().filter { it.endsWith("~50.md") })
	}

	@Test
	fun `an existing archived scene renamed to a name exactly at the limit takes it`() = runTest {
		val sync = newSynchronizer()
		sync.fillRootToElevenChildren()
		sync.storeEntity(serverScene(id = 50, name = "Archived", path = emptyList(), archived = true), "sync", {})
		val name = "n".repeat(MAX_FILENAME_BYTES - "~50.md".length)

		val stored = sync.storeEntity(
			serverScene(id = 50, name = name, path = emptyList(), archived = true).copy(content = "updated words"),
			"sync",
			{},
		)

		assertTrue(stored)
		assertEquals(listOf("$name~50.md"), archivedFileNames().filter { it.endsWith("~50.md") })
		val archived = assertNotNull(sceneEditorRepository.getArchivedSceneFromId(50))
		val path = assertNotNull(sceneEditorRepository.resolveScenePathFromFilesystemIncludingArchived(50))
		assertEquals("updated words", sceneEditorRepository.loadSceneMarkdownRaw(archived, path))
	}

	@Test
	fun `an archived scene the server renames takes the server's name`() = runTest {
		val sync = newSynchronizer()
		sync.storeEntity(serverScene(id = 50, name = "Old Name", path = emptyList(), archived = true), "sync", {})

		val stored = sync.storeEntity(
			serverScene(id = 50, name = "New Name", path = emptyList(), archived = true).copy(content = "updated words"),
			"sync",
			{},
		)

		assertTrue(stored)
		assertEquals(listOf("New Name~50.md"), archivedFileNames().filter { it.endsWith("~50.md") })
		val archived = assertNotNull(sceneEditorRepository.getArchivedSceneFromId(50))
		assertEquals("New Name", archived.name)
		val path = assertNotNull(sceneEditorRepository.resolveScenePathFromFilesystemIncludingArchived(50))
		assertEquals("updated words", sceneEditorRepository.loadSceneMarkdownRaw(archived, path))
	}

	@Test
	fun `an archived scene updated under the same name only has its content rewritten`() = runTest {
		val sync = newSynchronizer()
		sync.storeEntity(serverScene(id = 50, name = "Same", path = emptyList(), archived = true), "sync", {})

		val stored = sync.storeEntity(
			serverScene(id = 50, name = "Same", path = emptyList(), archived = true).copy(content = "updated words"),
			"sync",
			{},
		)

		assertTrue(stored)
		assertEquals(listOf("Same~50.md"), archivedFileNames().filter { it.endsWith("~50.md") })
		val archived = assertNotNull(sceneEditorRepository.getArchivedSceneFromId(50))
		val path = assertNotNull(sceneEditorRepository.resolveScenePathFromFilesystemIncludingArchived(50))
		assertEquals("updated words", sceneEditorRepository.loadSceneMarkdownRaw(archived, path))
	}

	@Test
	fun `an active scene the server archives under a new name is archived under that name`() = runTest {
		val sync = newSynchronizer()

		val stored = sync.storeEntity(serverScene(id = 6, name = "Renamed", path = emptyList(), archived = true), "sync", {})

		assertTrue(stored)
		assertNull(sceneEditorRepository.getSceneItemFromId(6))
		assertEquals(listOf("Renamed~6.md"), archivedFileNames().filter { it.endsWith("~6.md") })
		assertEquals("Renamed", sceneEditorRepository.getArchivedSceneFromId(6)?.name)
	}

	@Test
	fun `an archived scene the server makes active under a shorter name is restored under it`() = runTest {
		val sync = newSynchronizer()
		// Fits only as "<name>~50.md"; no active file name can hold it.
		val archiveOnlyName = "n".repeat(MAX_FILENAME_BYTES - "~50.md".length)
		sync.storeEntity(serverScene(id = 50, name = archiveOnlyName, path = emptyList(), archived = true), "sync", {})

		val stored = sync.storeEntity(serverScene(id = 50, name = "Short", order = 5), "sync", {})
		sync.finalizeSync()

		assertTrue(stored)
		assertEquals("Short", namesOnDisk()[50])
		assertNull(sceneEditorRepository.getArchivedSceneFromId(50))
		assertEquals(emptyList(), archivedFileNames().filter { it.endsWith("~50.md") })
	}

	@Test
	fun `an archived scene the server makes active under a name no active file can hold stays archived`() = runTest {
		val sync = newSynchronizer()
		// Fits "<name>~50.md" exactly; as "5~<name>~50.md" in the root it would be 257.
		val name = "n".repeat(MAX_FILENAME_BYTES - "~50.md".length)
		sync.storeEntity(serverScene(id = 50, name = name, path = emptyList(), archived = true), "sync", {})

		val stored = sync.storeEntity(serverScene(id = 50, name = name, order = 5), "sync", {})

		assertFalse(stored)
		assertNull(sceneEditorRepository.getSceneItemFromId(50))
		assertEquals(listOf("$name~50.md"), archivedFileNames().filter { it.endsWith("~50.md") })
	}

	@Test
	fun `an archived scene whose archived file name is one byte past the limit is refused and nothing changes`() = runTest {
		val sync = newSynchronizer()
		sync.fillRootToElevenChildren()
		sync.storeEntity(serverScene(id = 49, name = "Archived", path = emptyList(), archived = true), "sync", {})
		val before = archivedFileNames()
		val name = "n".repeat(MAX_FILENAME_BYTES - "~50.md".length + 1)

		val storedNew = sync.storeEntity(serverScene(id = 50, name = name, path = emptyList(), archived = true), "sync", {})
		val storedExisting = sync.storeEntity(
			serverScene(id = 49, name = name, path = emptyList(), archived = true).copy(content = "updated words"),
			"sync",
			{},
		)

		assertFalse(storedNew)
		assertFalse(storedExisting)
		assertEquals(before, archivedFileNames())
		val archived = assertNotNull(sceneEditorRepository.getArchivedSceneFromId(49))
		val path = assertNotNull(sceneEditorRepository.resolveScenePathFromFilesystemIncludingArchived(49))
		assertEquals("server words", sceneEditorRepository.loadSceneMarkdownRaw(archived, path))
	}

	@Test
	fun `an existing scene renamed to a name no file can hold is refused and keeps its name`() = runTest {
		val sync = newSynchronizer()
		val oldName = sceneEditorRepository.getSceneItemFromId(1)?.name

		val stored = sync.storeEntity(serverScene(id = 1, name = "Bad~Name", order = 0), "sync", {})
		sync.finalizeSync()

		assertFalse(stored)
		assertEquals(oldName, namesOnDisk()[1])
	}

	@Test
	fun `an archived scene whose name no file can hold is refused and nothing is created`() = runTest {
		val sync = newSynchronizer()

		val stored = sync.storeEntity(
			serverScene(id = 50, name = "Bad~Name", path = emptyList(), archived = true),
			syncId = "sync",
			onLog = {},
		)

		assertFalse(stored)
		val archiveDir = getArchivedDirectory().toOkioPath()
		val archivedFiles = if (ffs.exists(archiveDir)) ffs.list(archiveDir).map { it.name } else emptyList()
		assertEquals(emptyList(), archivedFiles.filter { it.contains("50") })
	}

	private companion object {
		val OVER_LIMIT_NAME = "n".repeat(ProjectNameValidator.MAX_LENGTH + 1)
		const val MAX_FILENAME_BYTES = 255
	}
}
