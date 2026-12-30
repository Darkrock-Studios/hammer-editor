package synchronizer

import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ApiSceneType
import com.darkrockstudios.apps.hammer.base.timeline.TimelineKind
import com.darkrockstudios.apps.hammer.common.data.*
import com.darkrockstudios.apps.hammer.common.data.SceneItem.Companion.ROOT_ID
import com.darkrockstudios.apps.hammer.common.data.drafts.DraftDef
import com.darkrockstudios.apps.hammer.common.data.drafts.SceneDraftRepository
import com.darkrockstudios.apps.hammer.common.data.references.TimelineReferenceRemapper
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneEditorService
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.findById
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.scenemetadata.SceneMetadata
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogLevel
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogMessage
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers.ClientSceneSynchronizer
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineDatasource
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineEvent
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineRepository
import com.darkrockstudios.apps.hammer.common.data.tree.Tree
import com.darkrockstudios.apps.hammer.common.data.tree.TreeNode
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.util.StrRes
import PROJECT_1_NAME
import createProject
import getProject1Def
import io.mockk.MockKAnnotations
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okio.fakefilesystem.FakeFileSystem
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import repositories.timeline.writeEventsToDisk
import utils.BaseTest
import utils.fromApiEntity
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class SceneSynchronizerTest : BaseTest() {

	private val def = getProject1Def()

	@MockK
	private lateinit var sceneEditorRepository: SceneRepository

	@MockK
	private lateinit var sceneEditorService: SceneEditorService

	@MockK
	private lateinit var draftRepository: SceneDraftRepository

	@MockK
	private lateinit var serverProjectApi: ServerProjectApi

	private val strRes: StrRes = object : StrRes {
		override suspend fun get(str: StringResource) = "test"
		override suspend fun get(str: StringResource, vararg args: Any) = "test"
		override suspend fun get(str: PluralStringResource, quantity: Int, vararg args: Any) = "test"
	}

	private lateinit var rootNode: TreeNode<SceneItem>
	private lateinit var tree: Tree<SceneItem>

	@BeforeEach
	fun begin() {
		super.setup()
		MockKAnnotations.init(this, relaxUnitFun = true)

		tree = Tree()
		rootNode = TreeNode(rootSceneNode(def))
		tree.setRoot(rootNode)

		// Default mocks for archived scenes - returns empty/null unless overridden
		every { sceneEditorRepository.getArchivedScenes() } returns emptyList()
		every { sceneEditorRepository.getArchivedSceneFromId(any()) } returns null
		every { sceneEditorRepository.canWriteSyncedSceneName(any(), any(), any(), any(), any(), any()) } returns true

		coEvery { sceneEditorService.loadSceneMetadata(any()) } returns SceneMetadata()
		every { draftRepository.findDrafts(any()) } returns emptyList()
	}

	private fun defaultSceneSynchronizer(
		timeLineRepository: TimeLineRepository = mockk(relaxed = true),
	) = ClientSceneSynchronizer(
		projectDef = def,
		sceneEditorRepository = sceneEditorRepository,
		sceneEditorService = sceneEditorService,
		draftRepository = draftRepository,
		serverProjectApi = serverProjectApi,
		timelineReferenceRemapper = TimelineReferenceRemapper(timeLineRepository),
		strRes = strRes,
	)

	@Test
	fun `Download Scene - New Scene`() = runTest {
		////////////////////
		// Setup
		val sceneId = 1
		val syncId = "syncId"
		val serverEntity = ApiProjectEntity.SceneEntity(
			id = 1,
			sceneType = ApiSceneType.Scene,
			order = 0,
			name = "Test Scene",
			path = listOf(0),
			content = "Scene Content",
			outline = "",
			notes = "",
		)
		val filePath = HPath("/", "", true)
		val clientEntity = SceneItem.fromApiEntity(serverEntity, def)
		val content = SceneContent(clientEntity, serverEntity.content)

		every { sceneEditorRepository.getSceneItemFromId(ROOT_ID) } returns rootSceneNode(def)
		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns null
		coEvery {
			sceneEditorService.createSyncedSceneItem(
				parent = rootNode.value,
				name = serverEntity.name,
				isGroup = false,
				id = serverEntity.id,
				order = serverEntity.order
			)
		} coAnswers {
			val entityTreeNode = TreeNode(clientEntity)
			rootNode.addChild(entityTreeNode)
			clientEntity
		}
		every { sceneEditorRepository.rawTree } returns tree
		every { sceneEditorRepository.resolveScenePathFromFilesystem(clientEntity.id) } returns filePath
		coEvery { sceneEditorRepository.storeSceneMarkdownRaw(content, filePath) } returns true

		////////////////////
		// Test
		val sync = defaultSceneSynchronizer()
		val stored = sync.storeEntity(
			serverEntity = serverEntity,
			syncId = syncId,
			onLog = {}
		)
		assertTrue(stored)

		////////////////////
		// Verify
		coVerify(exactly = 1) {
			sceneEditorService.createSyncedSceneItem(
				parent = rootNode.value,
				name = serverEntity.name,
				isGroup = false,
				id = serverEntity.id,
				order = serverEntity.order
			)
		}
		coVerify(exactly = 1) { sceneEditorRepository.storeSceneMarkdownRaw(content, filePath) }
		coVerify(exactly = 1) { sceneEditorService.onContentChanged(content, UpdateSource.Sync) }
	}

	@Test
	fun `Download Scene - Simple update`() = runTest {
		////////////////////
		// Setup
		val sceneId = 1
		val syncId = "syncId"
		val serverEntity = ApiProjectEntity.SceneEntity(
			id = 1,
			sceneType = ApiSceneType.Scene,
			order = 0,
			name = "Test Scene",
			path = listOf(0),
			content = "Scene Content",
			outline = "",
			notes = "",
		)
		val oldContent = "old Scene Content"
		val clientEntity = SceneItem.fromApiEntity(serverEntity.copy(content = oldContent), def)
		val filePath = HPath("/", "", true)
		val content = SceneContent(clientEntity, serverEntity.content)

		every { sceneEditorRepository.getSceneItemFromId(ROOT_ID) } returns rootSceneNode(def)
		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns clientEntity
		every { sceneEditorRepository.rawTree } returns tree
		every { sceneEditorRepository.resolveScenePathFromFilesystem(clientEntity.id) } returns filePath
		coEvery { sceneEditorRepository.storeSceneMarkdownRaw(content, filePath) } returns true

		rootNode.addChild(TreeNode(clientEntity))

		////////////////////
		// Test
		val sync = defaultSceneSynchronizer()
		val stored = sync.storeEntity(
			serverEntity = serverEntity,
			syncId = syncId,
			onLog = {}
		)
		assertTrue(stored)

		////////////////////
		// Verify
		coVerify(exactly = 1) { sceneEditorRepository.storeSceneMarkdownRaw(content, filePath) }
		coVerify(exactly = 1) { sceneEditorService.onContentChanged(content, UpdateSource.Sync) }
	}

	@Test
	fun `Download Scene - Update, move group`() = runTest {
		////////////////////
		// Setup
		val sceneId = 1
		val syncId = "syncId"
		val serverEntity = ApiProjectEntity.SceneEntity(
			id = 1,
			sceneType = ApiSceneType.Scene,
			order = 0,
			name = "Test Scene",
			path = listOf(0),
			content = "Scene Content",
			outline = "",
			notes = "",
		)

		val clientSceneEntity = SceneItem(
			projectDef = def,
			type = SceneItem.Type.Scene,
			id = 1,
			name = "Test Name",
			order = 0
		)

		val filePath = HPath("/", "", true)
		val content = SceneContent(clientSceneEntity, serverEntity.content)

		every { sceneEditorRepository.getSceneItemFromId(ROOT_ID) } returns rootSceneNode(def)
		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns clientSceneEntity
		every { sceneEditorRepository.rawTree } returns tree
		every { sceneEditorRepository.resolveScenePathFromFilesystem(clientSceneEntity.id) } returns filePath
		coEvery { sceneEditorRepository.storeSceneMarkdownRaw(content, filePath) } returns true

		val clientGroupEntity = SceneItem(
			projectDef = def,
			type = SceneItem.Type.Group,
			id = 2,
			name = "Group Name",
			order = 0
		)
		val groupNode = TreeNode(clientGroupEntity)
		rootNode.addChild(groupNode)

		val sceneNode = TreeNode(clientSceneEntity)
		groupNode.addChild(sceneNode)

		////////////////////
		// Test
		val sync = defaultSceneSynchronizer()
		val stored = sync.storeEntity(
			serverEntity = serverEntity,
			syncId = syncId,
			onLog = {}
		)
		assertTrue(stored)

		////////////////////
		// Verify
		coVerify(exactly = 1) { sceneEditorRepository.storeSceneMarkdownRaw(content, filePath) }
		coVerify(exactly = 1) { sceneEditorService.onContentChanged(content, UpdateSource.Sync) }

		assertEquals(0, sceneNode.parent?.value?.id)
		assertEquals(0, groupNode.parent?.value?.id)
	}

	@Test
	fun `Download Group - Simple update`() = runTest {
		////////////////////
		// Setup
		val sceneId = 1
		val syncId = "syncId"
		val serverEntity = ApiProjectEntity.SceneEntity(
			id = 1,
			sceneType = ApiSceneType.Group,
			order = 0,
			name = "Test Group",
			path = listOf(0),
			content = "Scene Content",
			outline = "",
			notes = "",
		)
		val oldName = "old Group Name"
		val clientEntity = SceneItem.fromApiEntity(serverEntity, def).copy(name = oldName)

		every { sceneEditorRepository.getSceneItemFromId(ROOT_ID) } returns rootSceneNode(def)
		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns clientEntity
		every { sceneEditorRepository.rawTree } returns tree

		val entityTreeNode = TreeNode(clientEntity)
		rootNode.addChild(entityTreeNode)

		assertEquals(oldName, entityTreeNode.value.name)

		////////////////////
		// Test
		val sync = defaultSceneSynchronizer()
		val stored = sync.storeEntity(
			serverEntity = serverEntity,
			syncId = syncId,
			onLog = {}
		)
		assertTrue(stored)

		////////////////////
		// Verify
		assertEquals(serverEntity.name, entityTreeNode.value.name)
		coVerify(exactly = 0) { sceneEditorService.createSyncedSceneItem(any(), any(), true, any(), any()) }
	}

	@Test
	fun `Download Group - New group`() = runTest {
		////////////////////
		// Setup
		val sceneId = 1
		val syncId = "syncId"
		val serverEntity = ApiProjectEntity.SceneEntity(
			id = 1,
			sceneType = ApiSceneType.Group,
			order = 0,
			name = "Test Group",
			path = listOf(0),
			content = "Scene Content",
			outline = "",
			notes = "",
		)
		val clientEntity = SceneItem.fromApiEntity(serverEntity, def)

		every { sceneEditorRepository.getSceneItemFromId(ROOT_ID) } returns rootSceneNode(def)
		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns null
		coEvery {
			sceneEditorService.createSyncedSceneItem(
				parent = rootNode.value,
				name = clientEntity.name,
				isGroup = true,
				id = serverEntity.id,
				order = serverEntity.order
			)
		} coAnswers {
			val entityTreeNode = TreeNode(clientEntity)
			rootNode.addChild(entityTreeNode)
			clientEntity
		}
		every { sceneEditorRepository.rawTree } returns tree

		////////////////////
		// Test
		val sync = defaultSceneSynchronizer()
		val stored = sync.storeEntity(
			serverEntity = serverEntity,
			syncId = syncId,
			onLog = {}
		)
		assertTrue(stored)

		////////////////////
		// Verify
		val newGroupNode = tree.findById(serverEntity.id)
		assertNotNull(newGroupNode)

		coVerify(exactly = 1) { sceneEditorService.createSyncedSceneItem(any(), any(), true, any(), any()) }
	}

	@Test
	fun `prepare and finalize never persist unsaved buffers`() = runTest {
		val sync = defaultSceneSynchronizer()

		sync.prepareForSync()
		sync.finalizeSync()

		coVerify(exactly = 0) { sceneEditorService.storeAllBuffers() }
	}

	@Test
	fun `ownsEntity - includes archived scenes`() = runTest {
		////////////////////
		// Setup
		val sceneId = 1
		val archivedScene = SceneItem(
			projectDef = def,
			type = SceneItem.Type.Scene,
			id = sceneId,
			name = "Archived Scene",
			order = 0,
			archived = true,
		)

		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns null // Not in active tree
		every { sceneEditorRepository.getArchivedSceneFromId(sceneId) } returns archivedScene

		////////////////////
		// Test
		val sync = defaultSceneSynchronizer()
		val owns = sync.ownsEntity(sceneId)

		////////////////////
		// Verify
		kotlin.test.assertTrue(owns, "Should own archived scene")
	}

	@Test
	fun `getEntityHash - confirmedReferences in scene metadata change the hash`() = runTest {
		// Defends against a regression where SceneMetadata.confirmedReferences stops being
		// fed into the sync hash. If that breaks, two clients silently never converge on
		// reference state because the change-detection layer thinks nothing changed.
		val sceneId = 42
		val sceneItem = SceneItem(
			projectDef = def,
			type = SceneItem.Type.Scene,
			id = sceneId,
			name = "Scene With Refs",
			order = 0,
		)
		val filePath = HPath("/scene.md", "scene.md", false)

		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns sceneItem
		every { sceneEditorRepository.getArchivedSceneFromId(sceneId) } returns null
		every { sceneEditorRepository.resolveScenePathFromFilesystemIncludingArchived(sceneId) } returns filePath
		every { sceneEditorRepository.getScenePathSegments(filePath) } returns ScenePathSegments(listOf(0))
		coEvery { sceneEditorRepository.loadSceneMarkdownRaw(sceneItem, filePath) } returns "scene text"

		val sync = defaultSceneSynchronizer()

		coEvery { sceneEditorService.loadSceneMetadata(sceneId) } returns
			SceneMetadata(confirmedReferences = setOf(1, 2))
		val hashWithRefs = sync.getEntityHash(sceneId)

		coEvery { sceneEditorService.loadSceneMetadata(sceneId) } returns
			SceneMetadata(confirmedReferences = emptySet())
		val hashWithoutRefs = sync.getEntityHash(sceneId)

		assertNotNull(hashWithRefs)
		assertNotNull(hashWithoutRefs)
		assertNotEquals(
			hashWithRefs, hashWithoutRefs,
			"Scene sync hash must change when confirmedReferences changes, or sync will silently drop the field"
		)
	}

	@Test
	fun `getEntityHash - tags in scene metadata change the hash`() = runTest {
		// Defends against a regression where SceneMetadata.tags stops being fed into the
		// sync hash. If that breaks, two clients silently never converge on tag state
		// because the change-detection layer thinks nothing changed.
		val sceneId = 43
		val sceneItem = SceneItem(
			projectDef = def,
			type = SceneItem.Type.Scene,
			id = sceneId,
			name = "Scene With Tags",
			order = 0,
		)
		val filePath = HPath("/scene.md", "scene.md", false)

		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns sceneItem
		every { sceneEditorRepository.getArchivedSceneFromId(sceneId) } returns null
		every { sceneEditorRepository.resolveScenePathFromFilesystemIncludingArchived(sceneId) } returns filePath
		every { sceneEditorRepository.getScenePathSegments(filePath) } returns ScenePathSegments(listOf(0))
		coEvery { sceneEditorRepository.loadSceneMarkdownRaw(sceneItem, filePath) } returns "scene text"

		val sync = defaultSceneSynchronizer()

		coEvery { sceneEditorService.loadSceneMetadata(sceneId) } returns
			SceneMetadata(tags = setOf("important", "draft"))
		val hashWithTags = sync.getEntityHash(sceneId)

		coEvery { sceneEditorService.loadSceneMetadata(sceneId) } returns
			SceneMetadata(tags = emptySet())
		val hashWithoutTags = sync.getEntityHash(sceneId)

		assertNotNull(hashWithTags)
		assertNotNull(hashWithoutTags)
		assertNotEquals(
			hashWithTags, hashWithoutTags,
			"Scene sync hash must change when tags change, or sync will silently drop the field"
		)
	}

	@Test
	fun `Download Scene - stores tags from server entity into metadata`() = runTest {
		val sceneId = 44
		val syncId = "syncId"
		val serverEntity = ApiProjectEntity.SceneEntity(
			id = sceneId,
			sceneType = ApiSceneType.Scene,
			order = 0,
			name = "Tagged Scene",
			path = listOf(0),
			content = "Scene Content",
			outline = "",
			notes = "",
			tags = setOf("magic", "spoiler"),
		)
		val filePath = HPath("/", "", true)
		val clientEntity = SceneItem.fromApiEntity(serverEntity, def)
		val content = SceneContent(clientEntity, serverEntity.content)

		every { sceneEditorRepository.getSceneItemFromId(ROOT_ID) } returns rootSceneNode(def)
		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns null
		coEvery {
			sceneEditorService.createSyncedSceneItem(
				parent = rootNode.value,
				name = serverEntity.name,
				isGroup = false,
				id = serverEntity.id,
				order = serverEntity.order
			)
		} coAnswers {
			val entityTreeNode = TreeNode(clientEntity)
			rootNode.addChild(entityTreeNode)
			clientEntity
		}
		every { sceneEditorRepository.rawTree } returns tree
		every { sceneEditorRepository.resolveScenePathFromFilesystem(clientEntity.id) } returns filePath
		coEvery { sceneEditorRepository.storeSceneMarkdownRaw(content, filePath) } returns true

		val sync = defaultSceneSynchronizer()
		val stored = sync.storeEntity(
			serverEntity = serverEntity,
			syncId = syncId,
			onLog = {}
		)
		assertTrue(stored)

		coVerify(exactly = 1) {
			sceneEditorService.storeMetadata(
				match { it.tags == setOf("magic", "spoiler") },
				sceneId,
				UpdateSource.Sync,
			)
		}
	}

	@Test
	fun `Download Scene - null server timestamps stay null so the local hash matches the server's`() = runTest {
		val sceneId = 45
		val serverEntity = ApiProjectEntity.SceneEntity(
			id = sceneId,
			sceneType = ApiSceneType.Scene,
			order = 0,
			name = "Legacy Scene",
			path = listOf(0),
			content = "Scene Content",
			created = null,
			lastEdited = null,
		)
		val filePath = HPath("/", "", true)
		val clientEntity = SceneItem.fromApiEntity(serverEntity, def)
		val content = SceneContent(clientEntity, serverEntity.content)

		every { sceneEditorRepository.getSceneItemFromId(ROOT_ID) } returns rootSceneNode(def)
		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns null
		coEvery {
			sceneEditorService.createSyncedSceneItem(
				parent = rootNode.value,
				name = serverEntity.name,
				isGroup = false,
				id = serverEntity.id,
				order = serverEntity.order
			)
		} coAnswers {
			rootNode.addChild(TreeNode(clientEntity))
			clientEntity
		}
		every { sceneEditorRepository.rawTree } returns tree
		every { sceneEditorRepository.resolveScenePathFromFilesystem(sceneId) } returns filePath
		coEvery { sceneEditorRepository.storeSceneMarkdownRaw(content, filePath) } returns true

		val stored = slot<SceneMetadata>()
		coEvery { sceneEditorService.storeMetadata(capture(stored), sceneId, UpdateSource.Sync) } returns Unit

		val sync = defaultSceneSynchronizer()
		assertTrue(sync.storeEntity(serverEntity = serverEntity, syncId = "syncId", onLog = {}))

		assertNull(stored.captured.created)
		assertNull(stored.captured.lastEdited)

		// Hash the stored copy the way a later sync would, and it must be what the server holds:
		// nothing for the heal upload to push, and nothing another device could disagree with.
		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns clientEntity
		every { sceneEditorRepository.resolveScenePathFromFilesystemIncludingArchived(sceneId) } returns filePath
		every { sceneEditorRepository.getScenePathSegments(filePath) } returns ScenePathSegments(listOf(0))
		coEvery { sceneEditorRepository.loadSceneMarkdownRaw(clientEntity, filePath) } returns serverEntity.content
		coEvery { sceneEditorService.loadSceneMetadata(sceneId) } returns stored.captured

		assertEquals(serverEntity.hash(), sync.getEntityHash(sceneId))
	}

	@Test
	fun `ownsEntity - returns false for unknown scene`() = runTest {
		////////////////////
		// Setup
		val sceneId = 999

		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns null
		every { sceneEditorRepository.getArchivedScenes() } returns emptyList()

		////////////////////
		// Test
		val sync = defaultSceneSynchronizer()
		val owns = sync.ownsEntity(sceneId)

		////////////////////
		// Verify
		kotlin.test.assertFalse(owns, "Should not own unknown scene")
	}

	@Test
	fun `createEntityForId - builds entity from an active scene`() = runTest {
		val sceneId = 100
		val sceneItem = SceneItem(
			projectDef = def,
			type = SceneItem.Type.Scene,
			id = sceneId,
			name = "Chapter One",
			order = 3,
		)
		val filePath = HPath("/scene.md", "scene.md", false)

		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns sceneItem
		every { sceneEditorRepository.getPathSegments(sceneItem) } returns listOf(0)
		every {
			sceneEditorRepository.resolveScenePathFromFilesystemIncludingArchived(sceneId)
		} returns filePath
		every { sceneEditorRepository.loadSceneMarkdownRaw(sceneItem, filePath) } returns "Body text"
		coEvery { sceneEditorService.loadSceneMetadata(sceneId) } returns
			SceneMetadata(outline = "The outline", notes = "The notes")

		val sync = defaultSceneSynchronizer()
		val entity = sync.createEntityForId(sceneId)

		assertEquals(sceneId, entity.id)
		assertEquals("Chapter One", entity.name)
		assertEquals(3, entity.order)
		assertEquals(ApiSceneType.Scene, entity.sceneType)
		assertEquals("Body text", entity.content)
		assertEquals(listOf(0), entity.path)
		assertEquals("The outline", entity.outline)
		assertEquals("The notes", entity.notes)
		assertFalse(entity.archived)
	}

	@Test
	fun `createEntityForId - a group carries no content`() = runTest {
		val groupId = 200
		val groupItem = SceneItem(
			projectDef = def,
			type = SceneItem.Type.Group,
			id = groupId,
			name = "Act I",
			order = 0,
		)

		every { sceneEditorRepository.getSceneItemFromId(groupId) } returns groupItem
		every { sceneEditorRepository.getPathSegments(groupItem) } returns listOf(0)
		coEvery { sceneEditorService.loadSceneMetadata(groupId) } returns SceneMetadata()

		val sync = defaultSceneSynchronizer()
		val entity = sync.createEntityForId(groupId)

		assertEquals(ApiSceneType.Group, entity.sceneType)
		assertEquals("", entity.content)
	}

	@Test
	fun `storeEntity - returns false when content fails to store`() = runTest {
		val sceneId = 1
		val serverEntity = ApiProjectEntity.SceneEntity(
			id = sceneId,
			sceneType = ApiSceneType.Scene,
			order = 0,
			name = "Test Scene",
			path = listOf(0),
			content = "Scene Content",
			outline = "",
			notes = "",
		)
		val clientEntity = SceneItem.fromApiEntity(serverEntity, def)
		val filePath = HPath("/", "", true)
		val content = SceneContent(clientEntity, serverEntity.content)

		every { sceneEditorRepository.getSceneItemFromId(ROOT_ID) } returns rootSceneNode(def)
		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns clientEntity
		every { sceneEditorRepository.rawTree } returns tree
		every { sceneEditorRepository.resolveScenePathFromFilesystem(clientEntity.id) } returns filePath
		coEvery { sceneEditorRepository.storeSceneMarkdownRaw(content, filePath) } returns false

		rootNode.addChild(TreeNode(clientEntity))

		val sync = defaultSceneSynchronizer()
		val stored = sync.storeEntity(serverEntity, syncId = "syncId", onLog = {})

		assertFalse(stored)
		coVerify(exactly = 0) { sceneEditorService.onContentChanged(any(), any()) }
	}

	@Test
	fun `storeEntity - archived server scene that is absent locally is created in the archive`() =
		runTest {
			val sceneId = 5
			val serverEntity = ApiProjectEntity.SceneEntity(
				id = sceneId,
				sceneType = ApiSceneType.Scene,
				order = 2,
				name = "Old Chapter",
				path = emptyList(),
				content = "Archived content",
				outline = "",
				notes = "",
				archived = true,
			)

			every { sceneEditorRepository.rawTree } returns tree
			every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns null
			every {
				sceneEditorRepository.resolveScenePathFromFilesystemIncludingArchived(sceneId)
			} returns null
			coEvery {
				sceneEditorRepository.createArchivedScene(
					id = sceneId,
					name = any(),
					order = any(),
					type = any(),
					content = any(),
					metadata = any(),
				)
			} returns SceneItem(
				projectDef = def,
				type = SceneItem.Type.Scene,
				id = sceneId,
				name = "Old Chapter",
				order = 2,
				archived = true,
			)

			val sync = defaultSceneSynchronizer()
			val stored = sync.storeEntity(serverEntity, syncId = "syncId", onLog = {})

			assertTrue(stored)
			coVerify(exactly = 1) {
				sceneEditorRepository.createArchivedScene(
					id = sceneId,
					name = "Old Chapter",
					order = 2,
					type = SceneItem.Type.Scene,
					content = "Archived content",
					metadata = any(),
				)
			}
		}

	@Test
	fun `storeEntity - archived server scene archives the active local copy`() = runTest {
		val sceneId = 6
		val serverEntity = ApiProjectEntity.SceneEntity(
			id = sceneId,
			sceneType = ApiSceneType.Scene,
			order = 0,
			name = "Now Archived",
			path = emptyList(),
			content = "content",
			outline = "",
			notes = "",
			archived = true,
		)
		val activeItem = SceneItem(
			projectDef = def,
			type = SceneItem.Type.Scene,
			id = sceneId,
			name = "Now Archived",
			order = 0,
		)
		val archivedItem = activeItem.copy(archived = true)
		val filePath = HPath("/archived.md", "archived.md", false)

		every { sceneEditorRepository.rawTree } returns tree
		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns activeItem
		coEvery { sceneEditorService.archiveScene(activeItem) } returns true
		every {
			sceneEditorRepository.resolveScenePathFromFilesystemIncludingArchived(sceneId)
		} returns filePath
		every { sceneEditorRepository.getArchivedSceneFromId(sceneId) } returns archivedItem
		coEvery { sceneEditorRepository.storeSceneMarkdownRaw(any(), filePath) } returns true

		val sync = defaultSceneSynchronizer()
		val stored = sync.storeEntity(serverEntity, syncId = "syncId", onLog = {})

		assertTrue(stored)
		coVerify(exactly = 1) { sceneEditorService.archiveScene(activeItem) }
	}

	@Test
	fun `storeEntity - returns false when the active local copy fails to archive`() = runTest {
		val sceneId = 6
		val serverEntity = ApiProjectEntity.SceneEntity(
			id = sceneId,
			sceneType = ApiSceneType.Scene,
			order = 0,
			name = "Now Archived",
			path = emptyList(),
			content = "content",
			outline = "",
			notes = "",
			archived = true,
		)
		val activeItem = SceneItem(
			projectDef = def,
			type = SceneItem.Type.Scene,
			id = sceneId,
			name = "Now Archived",
			order = 0,
		)
		val activePath = HPath("/active.md", "active.md", false)

		every { sceneEditorRepository.rawTree } returns tree
		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns activeItem
		coEvery { sceneEditorService.archiveScene(activeItem) } returns false
		every {
			sceneEditorRepository.resolveScenePathFromFilesystemIncludingArchived(sceneId)
		} returns activePath
		val logs = mutableListOf<SyncLogMessage>()

		val stored = defaultSceneSynchronizer().storeEntity(serverEntity, syncId = "syncId", onLog = { logs.add(it) })

		assertFalse(stored)
		assertEquals(SyncLogLevel.ERROR, logs.last().level)
	}

	@Test
	fun `storeEntity - returns false when an archived scene's content fails to store`() = runTest {
		val sceneId = 7
		val serverEntity = ApiProjectEntity.SceneEntity(
			id = sceneId,
			sceneType = ApiSceneType.Scene,
			order = 0,
			name = "Archived",
			path = emptyList(),
			content = "new content",
			outline = "",
			notes = "",
			archived = true,
		)
		val archivedItem = SceneItem(
			projectDef = def,
			type = SceneItem.Type.Scene,
			id = sceneId,
			name = "Archived",
			order = 0,
			archived = true,
		)
		val filePath = HPath("/archived.md", "archived.md", false)

		every { sceneEditorRepository.rawTree } returns tree
		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns null
		every {
			sceneEditorRepository.resolveScenePathFromFilesystemIncludingArchived(sceneId)
		} returns filePath
		every { sceneEditorRepository.getArchivedSceneFromId(sceneId) } returns archivedItem
		coEvery { sceneEditorRepository.storeSceneMarkdownRaw(any(), filePath) } returns false
		val logs = mutableListOf<SyncLogMessage>()

		val stored = defaultSceneSynchronizer().storeEntity(serverEntity, syncId = "syncId", onLog = { logs.add(it) })

		assertFalse(stored)
		assertEquals(SyncLogLevel.ERROR, logs.last().level)
		coVerify(exactly = 0) { sceneEditorService.storeMetadata(any(), any(), any()) }
	}

	@Test
	fun `deleteEntityLocal - deletes an active scene`() = runTest {
		val sceneId = 1
		val sceneItem = SceneItem(
			projectDef = def,
			type = SceneItem.Type.Scene,
			id = sceneId,
			name = "Doomed",
			order = 0,
		)

		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns sceneItem
		coEvery { sceneEditorService.deleteScene(sceneItem, detachTimeline = false) } returns true

		val sync = defaultSceneSynchronizer()
		sync.deleteEntityLocal(sceneId, onLog = {})

		// The deleting device already detached the timeline and uploaded the result.
		coVerify(exactly = 1) { sceneEditorService.deleteScene(sceneItem, detachTimeline = false) }
	}

	@Test
	fun `deleteEntityLocal - deletes a group as a group`() = runTest {
		val group = item(3, SceneItem.Type.Group)
		val logs = mutableListOf<SyncLogMessage>()
		every { sceneEditorRepository.getSceneItemFromId(3) } returns group
		coEvery { sceneEditorService.deleteGroup(group) } returns true

		defaultSceneSynchronizer().deleteEntityLocal(3, onLog = { logs.add(it) })

		coVerify(exactly = 1) { sceneEditorService.deleteGroup(group) }
		assertEquals(SyncLogLevel.INFO, logs.single().level)
	}

	@Test
	fun `deleteEntityLocal - logs an error when a group cannot be deleted`() = runTest {
		val group = item(3, SceneItem.Type.Group)
		val logs = mutableListOf<SyncLogMessage>()
		every { sceneEditorRepository.getSceneItemFromId(3) } returns group
		coEvery { sceneEditorService.deleteGroup(group) } returns false

		defaultSceneSynchronizer().deleteEntityLocal(3, onLog = { logs.add(it) })

		assertEquals(SyncLogLevel.ERROR, logs.single().level)
	}

	@Test
	fun `groupsInnermostFirst - lists only the asked groups, inner before outer`() {
		plantNestedGroups()

		assertEquals(listOf(3, 2, 1), defaultSceneSynchronizer().groupsInnermostFirst(setOf(1, 2, 3, 10, 99)))
	}

	@Test
	fun `groupsHolding - finds the asked groups above an id at any depth`() {
		plantNestedGroups()
		val sync = defaultSceneSynchronizer()

		assertEquals(setOf(1, 3), sync.groupsHolding(ids = setOf(10), groupIds = setOf(1, 3, 4)))
		assertEquals(emptySet(), sync.groupsHolding(ids = setOf(3), groupIds = setOf(3)))
	}

	@Test
	fun `reIdEntity - returns everything inside a group`() = runTest {
		plantNestedGroups()

		assertEquals(setOf(3, 10), defaultSceneSynchronizer().reIdEntity(oldId = 2, newId = 9))
	}

	@Test
	fun `reIdEntity - returns the scene's drafts`() = runTest {
		plantNestedGroups()
		every { draftRepository.findDrafts(10) } returns
			listOf(DraftDef(id = 20, sceneId = 10, draftTimestamp = Instant.fromEpochSeconds(1), draftName = "Draft"))

		assertEquals(setOf(20), defaultSceneSynchronizer().reIdEntity(oldId = 10, newId = 21))
	}

	private fun item(id: Int, type: SceneItem.Type) =
		SceneItem(projectDef = def, type = type, id = id, name = "Item $id", order = 0)

	/** Groups 1 > 2 > 3 with scene 10 in the innermost, and the empty group 4 beside them. */
	private fun plantNestedGroups() {
		var parent = rootNode
		for (id in 1..3) {
			val node = TreeNode(item(id, SceneItem.Type.Group))
			parent.addChild(node)
			parent = node
		}
		parent.addChild(TreeNode(item(10, SceneItem.Type.Scene)))
		rootNode.addChild(TreeNode(item(4, SceneItem.Type.Group)))
		every { sceneEditorRepository.rawTree } returns tree
	}

	@Test
	fun `deleteEntityLocal - falls back to deleting an archived scene`() = runTest {
		val sceneId = 2
		val archivedItem = SceneItem(
			projectDef = def,
			type = SceneItem.Type.Scene,
			id = sceneId,
			name = "Archived Doomed",
			order = 0,
			archived = true,
		)

		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns null
		every { sceneEditorRepository.getArchivedSceneFromId(sceneId) } returns archivedItem
		coEvery { sceneEditorService.deleteScene(archivedItem, detachTimeline = false) } returns true

		val sync = defaultSceneSynchronizer()
		sync.deleteEntityLocal(sceneId, onLog = {})

		coVerify(exactly = 1) { sceneEditorService.deleteScene(archivedItem, detachTimeline = false) }
	}

	@Test
	fun `deleteEntityLocal - logs an error when the scene is not found`() = runTest {
		val sceneId = 404
		val logs = mutableListOf<SyncLogMessage>()

		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns null
		every { sceneEditorRepository.getArchivedSceneFromId(sceneId) } returns null

		val sync = defaultSceneSynchronizer()
		sync.deleteEntityLocal(sceneId, onLog = { logs.add(it) })

		coVerify(exactly = 0) { sceneEditorService.deleteScene(any(), any()) }
		assertEquals(SyncLogLevel.ERROR, logs.single().level)
	}

	@Test
	fun `Download Group - moves to a new parent`() = runTest {
		val groupId = 1
		val syncId = "syncId"
		val serverEntity = ApiProjectEntity.SceneEntity(
			id = groupId,
			sceneType = ApiSceneType.Group,
			order = 0,
			name = "Roaming Group",
			path = listOf(0),
			content = "",
			outline = "",
			notes = "",
		)
		val clientGroupEntity = SceneItem(
			projectDef = def,
			type = SceneItem.Type.Group,
			id = groupId,
			name = "Roaming Group",
			order = 0,
		)

		every { sceneEditorRepository.getSceneItemFromId(ROOT_ID) } returns rootSceneNode(def)
		every { sceneEditorRepository.getSceneItemFromId(groupId) } returns clientGroupEntity
		every { sceneEditorRepository.rawTree } returns tree

		val parentGroupEntity = SceneItem(
			projectDef = def,
			type = SceneItem.Type.Group,
			id = 2,
			name = "Old Parent",
			order = 0,
		)
		val parentGroupNode = TreeNode(parentGroupEntity)
		rootNode.addChild(parentGroupNode)
		val groupNode = TreeNode(clientGroupEntity)
		parentGroupNode.addChild(groupNode)

		val sync = defaultSceneSynchronizer()
		assertTrue(sync.storeEntity(serverEntity, syncId = syncId, onLog = {}))

		assertEquals(0, groupNode.parent?.value?.id)
	}

	@Test
	fun `storeEntity - unarchives a locally-archived scene the server now reports active`() = runTest {
		val sceneId = 7
		val syncId = "syncId"
		val serverEntity = ApiProjectEntity.SceneEntity(
			id = sceneId,
			sceneType = ApiSceneType.Scene,
			order = 0,
			name = "Back In Play",
			path = listOf(0),
			content = "Scene Content",
			outline = "",
			notes = "",
		)
		val activeItem = SceneItem.fromApiEntity(serverEntity, def)
		val archivedItem = activeItem.copy(archived = true)
		val filePath = HPath("/", "", true)
		val content = SceneContent(activeItem, serverEntity.content)

		every { sceneEditorRepository.getSceneItemFromId(ROOT_ID) } returns rootSceneNode(def)
		every { sceneEditorRepository.getSceneItemFromId(sceneId) } returns activeItem
		every { sceneEditorRepository.getArchivedSceneFromId(sceneId) } returns archivedItem
		coEvery { sceneEditorService.unarchiveScene(archivedItem) } returns activeItem
		every { sceneEditorRepository.rawTree } returns tree
		every { sceneEditorRepository.resolveScenePathFromFilesystem(sceneId) } returns filePath
		coEvery { sceneEditorRepository.storeSceneMarkdownRaw(content, filePath) } returns true

		rootNode.addChild(TreeNode(activeItem))

		val sync = defaultSceneSynchronizer()
		val stored = sync.storeEntity(serverEntity, syncId = syncId, onLog = {})

		assertTrue(stored)
		coVerify(exactly = 1) { sceneEditorService.unarchiveScene(archivedItem) }
	}

	@Test
	fun `reIdEntity - returns the timeline events that place or reference the scene`() = runTest {
		every { sceneEditorRepository.rawTree } returns tree
		setupKoin()
		val ffs = FakeFileSystem()
		val toml = createTomlSerializer()
		createProject(ffs, PROJECT_1_NAME)
		writeEventsToDisk(
			def,
			listOf(
				TimeLineEvent(id = 20, order = 0, kind = TimelineKind.SCENE, subject = 4, cachedTitle = "Landfall"),
				TimeLineEvent(id = 21, order = 1, title = "Storm", references = setOf(4, 7)),
				TimeLineEvent(id = 22, order = 2, title = "Unrelated", references = setOf(7)),
			),
			ffs,
			toml,
		)
		val timeline = TimeLineRepository(def, mockk(), TimeLineDatasource(ffs, toml)).initialize()
		advanceUntilIdle()

		val referrers = defaultSceneSynchronizer(timeline).reIdEntity(oldId = 4, newId = 9)

		assertEquals(setOf(20, 21), referrers)
		val events = timeline.loadTimeline().events.associateBy { it.id }
		assertEquals(9, events.getValue(20).subject)
		assertEquals(setOf(9, 7), events.getValue(21).references)
		assertEquals(setOf(7), events.getValue(22).references)
	}

	@Test
	fun `finishReId - moves what is left of the scene and returns what holds its id`() = runTest {
		plantNestedGroups()
		every { draftRepository.findDrafts(10) } returns
			listOf(DraftDef(id = 20, sceneId = 10, draftTimestamp = Instant.fromEpochSeconds(1), draftName = "Draft"))

		val dependents = defaultSceneSynchronizer().finishReId(oldId = 4, newId = 10)

		assertEquals(setOf(20), dependents)
		coVerify(exactly = 1) { draftRepository.reIdScene(oldId = 4, newId = 10) }
		coVerify(exactly = 1) { sceneEditorService.finishReIdScene(4, 10) }
	}

	@Test
	fun `reloadFromDisk - reloads the scene tree`() = runTest {
		defaultSceneSynchronizer().reloadFromDisk()

		coVerify(exactly = 1) { sceneEditorRepository.reloadTreeFromDisk() }
	}

	@Test
	fun `reIdEntity - re-ids the scene, its buffer and its drafts`() = runTest {
		every { sceneEditorRepository.rawTree } returns tree
		val sync = defaultSceneSynchronizer()
		sync.reIdEntity(oldId = 4, newId = 9)

		coVerify(exactly = 1) { sceneEditorService.reIdScene(4, 9) }
		coVerify(exactly = 1) { draftRepository.reIdScene(oldId = 4, newId = 9) }
	}
}