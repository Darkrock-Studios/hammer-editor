package repositories.sceneeditor

import OUT_OF_ORDER_PROJECT_NAME
import PROJECT_1_NAME
import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.Info
import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.ProjectMetadata
import com.darkrockstudios.apps.hammer.common.data.CResult
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.UpdateSource
import com.darkrockstudios.apps.hammer.common.data.SceneContent
import com.darkrockstudios.apps.hammer.common.data.SceneBuffer
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.migrator.PROJECT_DATA_VERSION
import com.darkrockstudios.apps.hammer.common.data.projectmetadata.ProjectMetadataDatasource
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ValidationFailedException
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.StatisticsRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneContentRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneDatasource
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.scenemetadata.SceneMetadataDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.data.tree.TreeNode
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.common.getDefaultRootDocumentDirectory
import com.darkrockstudios.apps.hammer.create_project_error_blank
import com.darkrockstudios.apps.hammer.create_project_error_null_filename
import createProject
import getProject1Def
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.spyk
import io.mockk.unmockkObject
import kotlinx.coroutines.test.runTest
import net.peanuuutz.tomlkt.Toml
import okio.IOException
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testProjectId
import utils.BaseTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

class SceneEditorRepositoryOtherTest : BaseTest() {

	private lateinit var ffs: FakeFileSystem
	private lateinit var projectPath: HPath
	private lateinit var projectsRepo: ProjectsRepository
	private lateinit var syncJournal: SyncJournal
	private lateinit var projectDef: ProjectDef
	private lateinit var repo: SceneRepository
	private lateinit var idAllocator: IdAllocator
	private lateinit var metadataRepository: ProjectMetadataDatasource
	private lateinit var metadataDatasource: SceneMetadataDatasource
	private lateinit var sceneDatasource: SceneDatasource
	private lateinit var sceneContentRepository: SceneContentRepository
	private lateinit var statisticsRepository: StatisticsRepository
	private var nextId = -1
	private lateinit var toml: Toml

	private val errorException =
		ValidationFailedException(Res.string.create_project_error_null_filename)

	private fun claimId(): Int {
		val id = nextId
		nextId++
		return id
	}

	private fun verifyTreeAndFilesystem() {
		val tree = repo.rawTree

		// Verify tree nodes match file system nodes
		tree.filter { !it.value.isRootScene }.forEach { node ->
			val path = repo.getSceneFilePath(node.value.id)
			val fsScene = sceneDatasource.getSceneFromPath(path)
			assertEquals(node.value, fsScene)
		}

		// Verify that order's match
		verifyOrder(tree.root())
	}

	private fun verifyOrder(node: TreeNode<SceneItem>) {
		if (node.children().isNotEmpty()) {
			for (ii in 0 until node.numChildrenImmedate()) {
				val child = node[ii]
				assertEquals(ii, child.value.order, "Order incorrect for ID: ${child.value.id}")
				verifyOrder(child)
			}
		}
	}

	@BeforeEach
	override fun setup() {
		super.setup()
		ffs = FakeFileSystem()

		val rootDir = getDefaultRootDocumentDirectory()
		ffs.createDirectories(rootDir.toPath())

		toml = createTomlSerializer()

		nextId = 8
		idAllocator = mockk()
		coEvery { idAllocator.claimNextId() } answers { claimId() }
		coEvery { idAllocator.findNextId() } answers { }

		metadataRepository = mockk(relaxUnitFun = true)
		every { metadataRepository.loadMetadata(any()) } returns
			ProjectMetadata(
				info = Info(
					created = Instant.DISTANT_FUTURE,
					lastAccessed = Instant.DISTANT_FUTURE,
					dataVersion = PROJECT_DATA_VERSION,
				)
			)

		metadataDatasource = mockk(relaxed = true)
		statisticsRepository = mockk(relaxed = true)

		syncJournal = mockk()
		every { syncJournal.isServerSynchronized() } returns false
		//coEvery { projectSynchronizer.recordIdDeletion(any()) } just Runs

		projectsRepo = mockk()
		every { projectsRepo.getProjectsDirectory() } returns
			rootDir.toPath().div(SceneRepositoryTestBase.PROJ_DIR).toHPath()

		mockkObject(ProjectsRepository.Companion)

		setupKoin()
	}

	@AfterEach
	override fun tearDown() {
		super.tearDown()
		unmockkObject(ProjectsRepository.Companion)
		sceneContentRepository.onScopeClose(mockk())

		ffs.checkNoOpenFiles()
	}

	private fun configure(projectName: String) {
		projectPath = projectsRepo.getProjectsDirectory().toOkioPath().div(projectName).toHPath()

		projectDef = ProjectDef(
			id = testProjectId(projectName),
			name = projectName,
			path = projectPath
		)
		sceneDatasource = SceneDatasource(projectDef, ffs)

		createProject(ffs, projectName)

		sceneContentRepository = SceneContentRepository(
			projectDef = projectDef,
			sceneDatasource = sceneDatasource,
		)
		repo = SceneRepository(
			projectDef = projectDef,
			syncJournal = syncJournal,
			idAllocator = idAllocator,
			sceneMetadataDatasource = metadataDatasource,
			sceneDatasource = sceneDatasource,
			clock = Clock.System,
		)
	}

	/**
	 * Load a project whose scene's have irregular order numbers
	 * On `initializeSceneEditor()` the orders will be cleaned up
	 */
	@Test
	fun `Cleanup Scene Order`() = runTest {
		configure(OUT_OF_ORDER_PROJECT_NAME)

		val beforeSceneTree: TreeNode<SceneItem> = sceneDatasource.loadSceneTree(repo.rootScene)

		repo.initializeSceneEditor()

		val afterSceneTree: TreeNode<SceneItem> = sceneDatasource.loadSceneTree(repo.rootScene)

		// Make sure the tree was actually changed, initializeProjectEditor()
		// should clean up this out of order project
		assertNotEquals(beforeSceneTree, afterSceneTree)

		verifyTreeAndFilesystem()

		val tree = repo.rawTree
		tree.forEachIndexed { index, node ->
			when (index) {
				0 -> assertTrue(node.value.isRootScene)
				1 -> {
					assertEquals(2, node.value.id)
					assertEquals(0, node.value.order)
				}

				2 -> {
					assertEquals(3, node.value.id)
					assertEquals(0, node.value.order)
				}

				3 -> {
					assertEquals(5, node.value.id)
					assertEquals(1, node.value.order)
				}

				4 -> {
					assertEquals(4, node.value.id)
					assertEquals(2, node.value.order)
				}

				5 -> {
					assertEquals(1, node.value.id)
					assertEquals(1, node.value.order)
				}

				6 -> {
					assertEquals(6, node.value.id)
					assertEquals(2, node.value.order)
				}

				7 -> {
					assertEquals(7, node.value.id)
					assertEquals(3, node.value.order)
				}
			}
		}
	}

	// Regression: a single failing rename during cleanupSceneOrder used to throw all
	// the way out of Activity.onCreate, crashing the app at launch. The cleanup pass
	// is best-effort — the project should still open if rename fails.
	@Test
	fun `Initialize survives IO failure during scene order cleanup`() = runTest {
		configure(OUT_OF_ORDER_PROJECT_NAME)

		val spy = spyk(sceneDatasource)
		every { spy.moveScene(any(), any()) } throws IOException("simulated rename failure")
		sceneDatasource = spy
		sceneContentRepository = SceneContentRepository(
			projectDef = projectDef,
			sceneDatasource = spy,
		)
		repo = SceneRepository(
			projectDef = projectDef,
			syncJournal = syncJournal,
			idAllocator = idAllocator,
			sceneMetadataDatasource = metadataDatasource,
			sceneDatasource = spy,
			clock = Clock.System,
		)

		repo.initializeSceneEditor()

		// The project still opens: the tree is loaded despite the failed rename pass.
		assertTrue(repo.getSceneTree().totalChildren > 0)
		assertNotNull(repo.getSceneItemFromId(1))
	}

	// Regression for #492: two scene files sharing one id crashed cleanupSceneOrder
	// on project open. loadSceneTree should keep one node per id.
	@Test
	fun `Initialize survives duplicate scene IDs on disk`() = runTest {
		configure(PROJECT_1_NAME)

		val scenesDir = projectPath.toOkioPath().div(SceneDatasource.SCENE_DIRECTORY)
		val duplicate = scenesDir.div("2-Other-6.md")
		ffs.write(duplicate) {
			writeUtf8("# Other\n")
		}

		repo.initializeSceneEditor()

		val tree = repo.rawTree
		val idsInTree = tree
			.filter { !it.value.isRootScene }
			.map { it.value.id }
		assertEquals(
			idsInTree.toSet().size,
			idsInTree.size,
			"Tree contained duplicate ids: $idsInTree",
		)
	}

	@Test
	fun `Create Scene, Invalid Scene Name`() = runTest {
		configure(PROJECT_1_NAME)

		every { ProjectsRepository.validateFileName(any(), any()) } returns CResult.failure(errorException)

		repo.initializeSceneEditor()

		val sceneName = "New Scene"
		val newScene = repo.createScene(null, sceneName)
		assertNull(newScene, "Scene should not have been created")
	}

	// A recovery file that outlived its scene (e.g. its delete failed) must not attach to the next scene to take the id.
	@Test
	fun `Create Scene clears a stale temp recovery file left for its id`() = runTest {
		configure(PROJECT_1_NAME)
		every { ProjectsRepository.validateFileName(any(), any()) } returns CResult.success()
		repo.initializeSceneEditor()
		val reusedId = 8
		val stale = SceneItem(projectDef, SceneItem.Type.Scene, reusedId, "Gone scene", 0)
		sceneDatasource.storeTempSceneBuffer(
			SceneBuffer(SceneContent(stale, "Text of a scene that no longer exists"), true, UpdateSource.Editor),
		)
		assertNotNull(sceneDatasource.loadTempSceneBuffer(stale))

		val newScene = repo.createScene(null, "New Scene")

		assertEquals(reusedId, newScene?.id)
		assertNull(sceneDatasource.loadTempSceneBuffer(stale))
	}

	@Test
	fun `Create Scene, Under Root`() = runTest {
		configure(PROJECT_1_NAME)

		every { ProjectsRepository.validateFileName(any(), any()) } returns CResult.success()

		repo.initializeSceneEditor()

		verifyTreeAndFilesystem()

		val sceneName = "New Scene"
		val newScene = repo.createScene(null, sceneName)
		assertNotNull(newScene)
		assertEquals(sceneName, newScene.name, "Name was incorrect")
		assertEquals(newScene.type, SceneItem.Type.Scene, "Should be scene")
		assertEquals(8, newScene.id, "ID was incorrect")
		assertEquals(4, newScene.order, "Order was incorrect")

		verifyTreeAndFilesystem()
	}

	@Test
	fun `Create Scene, In Group`() = runTest {
		configure(PROJECT_1_NAME)

		every { ProjectsRepository.validateFileName(any(), any()) } returns CResult.success()

		repo.initializeSceneEditor()

		verifyTreeAndFilesystem()

		val sceneName = "New Scene"
		val group = repo.getSceneItemFromId(2)
		assertNotNull(group)
		assertEquals("Chapter ID 2", group.name)

		val newScene = repo.createScene(group, sceneName)
		assertNotNull(newScene)
		assertEquals(sceneName, newScene.name, "Name was incorrect")
		assertEquals(newScene.type, SceneItem.Type.Scene, "Should be scene")
		assertEquals(8, newScene.id, "ID was incorrect")
		assertEquals(3, newScene.order, "Order was incorrect")

		verifyTreeAndFilesystem()
	}

	@Test
	fun `Create Group, In Root`() = runTest {
		configure(PROJECT_1_NAME)

		every { ProjectsRepository.validateFileName(any(), any()) } returns CResult.success()

		repo.initializeSceneEditor()
		verifyTreeAndFilesystem()

		val groupName = "New Group"
		val newGroup = repo.createGroup(null, groupName)
		assertNotNull(newGroup)
		assertEquals(newGroup.type, SceneItem.Type.Group, "Should be group")
		assertEquals(8, newGroup.id, "ID was incorrect")
		assertEquals(4, newGroup.order, "Order was incorrect")

		verifyTreeAndFilesystem()
	}

	@Test
	fun `Create Group, In Group`() = runTest {
		configure(PROJECT_1_NAME)

		every { ProjectsRepository.validateFileName(any(), any()) } returns CResult.success()

		repo.initializeSceneEditor()

		verifyTreeAndFilesystem()

		val groupName = "New Group"
		val group = repo.getSceneItemFromId(2)
		assertNotNull(group)
		assertEquals("Chapter ID 2", group.name)

		val newGroup = repo.createGroup(group, groupName)

		assertNotNull(newGroup)
		assertEquals(groupName, newGroup.name, "Name was incorrect")
		assertEquals(newGroup.type, SceneItem.Type.Group, "Should be scene")
		assertEquals(8, newGroup.id, "ID was incorrect")
		assertEquals(3, newGroup.order, "Order was incorrect")

		verifyTreeAndFilesystem()
	}

	// Names containing newly-allowed OS-forbidden chars (e.g. `\` `/` `?` `:`) must be encoded
	// via ProjectsRepository.encodeForFilename and use the v2 `~` delimiter, otherwise the file
	// path either splits on `\`/`/` or is rejected by the OS. Regression for crash where
	// createScene wrote `1-foo\bar-8.md` to a non-existent parent dir on Windows.
	@Test
	fun `Create Scene, Name With Path-Separator Char Does Not Crash`() = runTest {
		configure(PROJECT_1_NAME)

		every { ProjectsRepository.validateFileName(any(), any()) } returns CResult.success()

		repo.initializeSceneEditor()

		val sceneName = "foo\\bar"
		val newScene = repo.createScene(null, sceneName)
		assertNotNull(newScene, "Scene should have been created")
		assertEquals(sceneName, newScene.name)

		val scenePath = repo.getSceneFilePath(newScene.id).toOkioPath()
		assertTrue(ffs.exists(scenePath), "Scene file should exist at $scenePath")

		val fileName = scenePath.name
		assertTrue(
			SceneDatasource.SCENE_FILENAME_PATTERN.matchEntire(fileName) != null,
			"Filename '$fileName' should match v2 SCENE_FILENAME_PATTERN",
		)
		assertFalse('\\' in fileName, "Raw backslash must not appear in filename '$fileName'")
		assertFalse('/' in fileName, "Raw forward slash must not appear in filename '$fileName'")
	}

	// Companion regression for groups: same encoding rule applies to the directory name.
	@Test
	fun `Create Group, Name With Path-Separator Char Does Not Crash`() = runTest {
		configure(PROJECT_1_NAME)

		every { ProjectsRepository.validateFileName(any(), any()) } returns CResult.success()

		repo.initializeSceneEditor()

		val groupName = "foo\\bar"
		val newGroup = repo.createGroup(null, groupName)
		assertNotNull(newGroup, "Group should have been created")
		assertEquals(groupName, newGroup.name)

		val groupPath = repo.getSceneFilePath(newGroup.id).toOkioPath()
		assertTrue(ffs.exists(groupPath), "Group directory should exist at $groupPath")
		assertTrue(ffs.metadata(groupPath).isDirectory, "Group path should be a directory")

		val dirName = groupPath.name
		assertFalse('\\' in dirName, "Raw backslash must not appear in group dir name '$dirName'")
		assertFalse('/' in dirName, "Raw forward slash must not appear in group dir name '$dirName'")
	}

	@Test
	fun `Delete Scene, In Root`() = runTest {
		configure(PROJECT_2_NAME)

		repo.initializeSceneEditor()

		val sceneId = 6
		val scenePreDelete = repo.getSceneItemFromId(sceneId)
		assertNotNull(scenePreDelete)

		val scenePath = repo.getSceneFilePath(scenePreDelete)

		val deleted = repo.deleteScene(scenePreDelete)
		assertTrue(deleted)

		assertFalse(ffs.exists(scenePath.toOkioPath()), "Scene file was not deleted")

		verifyTreeAndFilesystem()

		val scenePostDelete = repo.getSceneItemFromId(sceneId)
		assertNull(scenePostDelete, "Scene still existed in tree")
	}

	// Regression: a SceneMetadataPanelComponent bound to a scene that gets removed
	// from the tree (e.g. by sync or another component) used to crash with
	// NodeNotFound when its onSceneTreeUpdate refresh hit getSceneFilePath.
	@Test
	fun `getSceneFilePathOrNull returns null for missing scene id`() = runTest {
		configure(PROJECT_2_NAME)

		repo.initializeSceneEditor()

		val sceneId = 6
		val scenePreDelete = repo.getSceneItemFromId(sceneId)
		assertNotNull(scenePreDelete)
		assertNotNull(repo.getSceneFilePathOrNull(sceneId), "Should resolve while scene exists")

		val deleted = repo.deleteScene(scenePreDelete)
		assertTrue(deleted)

		assertNull(
			repo.getSceneFilePathOrNull(sceneId),
			"Should return null once scene is gone from the tree",
		)
	}

	@Test
	fun `Delete Scene, In Group`() = runTest {
		configure(PROJECT_2_NAME)

		repo.initializeSceneEditor()

		val sceneId = 3
		val scenePreDelete = repo.getSceneItemFromId(sceneId)
		assertNotNull(scenePreDelete)

		val scenePath = repo.getSceneFilePath(scenePreDelete)

		val deleted = repo.deleteScene(scenePreDelete)
		assertTrue(deleted)

		assertFalse(ffs.exists(scenePath.toOkioPath()), "Scene file was not deleted")

		verifyTreeAndFilesystem()

		val scenePostDelete = repo.getSceneItemFromId(sceneId)
		assertNull(scenePostDelete, "Scene still existed in tree")
	}

	@Test
	fun `Delete Group, In Root, With Children`() = runTest {
		configure(PROJECT_2_NAME)

		repo.initializeSceneEditor()

		val groupId = 2
		val groupPreDelete = repo.getSceneItemFromId(groupId)
		assertNotNull(groupPreDelete)

		val groupPath = repo.getSceneFilePath(groupPreDelete)

		val deleted = repo.deleteGroup(groupPreDelete)
		assertFalse(deleted)

		assertTrue(ffs.exists(groupPath.toOkioPath()), "Group file was deleted")

		verifyTreeAndFilesystem()

		val groupPostDelete = repo.getSceneItemFromId(groupId)
		assertNotNull(groupPostDelete, "Group no longer existed in tree")
	}

	@Test
	fun `Delete Group, In Root, No Children`() = runTest {
		configure(PROJECT_2_NAME)

		repo.initializeSceneEditor()

		val groupId = 8
		val groupPreDelete = repo.getSceneItemFromId(groupId)
		assertNotNull(groupPreDelete, "No group for ID: $groupId")

		val groupPath = repo.getSceneFilePath(groupPreDelete)

		val deleted = repo.deleteGroup(groupPreDelete)
		assertTrue(deleted, "deleteGroup returned false")

		assertFalse(ffs.exists(groupPath.toOkioPath()), "Group file was not deleted")

		verifyTreeAndFilesystem()

		val groupPostDelete = repo.getSceneItemFromId(groupId)
		assertNull(groupPostDelete, "Group still existed in tree")
	}

	@Test
	fun `Rename Scene`() = runTest {
		configure(PROJECT_1_NAME)

		every { ProjectsRepository.validateFileName(any(), any()) } returns CResult.success()

		repo.initializeSceneEditor()

		val newSceneName = "New Scene Name"
		val sceneItem = SceneItem(
			projectDef = getProject1Def(),
			type = SceneItem.Type.Scene,
			id = 1,
			name = "Scene ID 1",
			order = 0
		)

		val success = repo.renameScene(sceneItem, newSceneName)
		assertTrue(success)

		val renamedScene = repo.getSceneItemFromId(sceneItem.id)
		assertEquals(newSceneName, renamedScene?.name)

		val path = repo.getSceneFilePath(sceneItem.id)
		val loadedScene = sceneDatasource.getSceneFromFilename(path)
		assertEquals(newSceneName, loadedScene.name)
		assertTrue(ffs.exists(path.toOkioPath()))
	}

	@Test
	fun `Rename Scene twice with the item from before the first rename`() = runTest {
		configure(PROJECT_1_NAME)

		every { ProjectsRepository.validateFileName(any(), any()) } returns CResult.success()

		repo.initializeSceneEditor()

		val sceneItem = SceneItem(
			projectDef = getProject1Def(),
			type = SceneItem.Type.Scene,
			id = 1,
			name = "Scene ID 1",
			order = 0
		)

		assertTrue(repo.renameScene(sceneItem, "First Name"))
		assertTrue(repo.renameScene(sceneItem, "Second Name"))

		assertEquals("Second Name", repo.getSceneItemFromId(sceneItem.id)?.name)

		val path = repo.getSceneFilePath(sceneItem.id)
		assertEquals("Second Name", sceneDatasource.getSceneFromFilename(path).name)
		assertTrue(ffs.exists(path.toOkioPath()))
	}

	@Test
	fun `Rename Scene with invalid name`() = runTest {
		configure(PROJECT_1_NAME)

		every { ProjectsRepository.validateFileName(any(), any()) } returns CResult.failure(
			ValidationFailedException(Res.string.create_project_error_blank)
		)

		repo.initializeSceneEditor()

		val newSceneName = ""
		val sceneItem = SceneItem(
			projectDef = getProject1Def(),
			type = SceneItem.Type.Scene,
			id = 1,
			name = "Scene ID 1",
			order = 0
		)

		val success = repo.renameScene(sceneItem, newSceneName)
		assertFalse(success)

		val renamedScene = repo.getSceneItemFromId(sceneItem.id)
		assertNotEquals(newSceneName, renamedScene?.name)
	}

	@Test
	fun `ReId Scene`() = runTest {
		configure(PROJECT_1_NAME)

		every { ProjectsRepository.validateFileName(any(), any()) } returns CResult.success()

		repo.initializeSceneEditor()

		val oldId = 7
		val newId = 8

		val sceneItem = SceneItem(
			projectDef = getProject1Def(),
			type = SceneItem.Type.Scene,
			id = 7,
			name = "Scene ID 7",
			order = 3
		)

		val oldScene = repo.getSceneFilePath(sceneItem).toOkioPath()
		assertTrue(ffs.exists(oldScene))

		repo.reIdScene(oldId = oldId, newId = newId)

		assertFalse(ffs.exists(oldScene))
		val newScene = repo.getSceneFilePath(sceneItem.copy(id = newId)).toOkioPath()
		assertTrue(ffs.exists(newScene))
	}
}