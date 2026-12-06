package repositories.sceneeditor

import PROJECT_1_NAME
import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.Info
import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.ProjectMetadata
import com.darkrockstudios.apps.hammer.common.data.*
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.projectmetadata.ProjectMetadataDatasource
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.StatisticsRepository
import com.darkrockstudios.apps.hammer.common.data.references.ReferenceIndexRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.*
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.scenemetadata.SceneMetadataDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.data.writingactivity.WritingActivityDatasource
import com.darkrockstudios.apps.hammer.common.data.writingactivity.WritingActivityRepository
import com.darkrockstudios.apps.hammer.common.data.writingactivity.WritingSessionTracker
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import createProject
import getProject1Def
import io.mockk.*
import io.mockk.impl.annotations.MockK
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.AbstractQueuedSynchronizer
import java.util.concurrent.locks.LockSupport
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.peanuuutz.tomlkt.Toml
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import utils.BaseTest
import kotlin.test.*
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Migrated from SceneEditorRepositoryBufferTest after the Phase C extraction.
 *
 * Buffer state, the autosave/debounce engine, and dirty tracking are asserted directly against
 * [SceneContentRepository]. Save behavior with side-effects (timestamps, stats) is exercised
 * through [SceneEditorService] (the orchestrator). A handful of grab-bag structural assertions
 * that lived in the old buffer test still go through [SceneRepository].
 */
class SceneContentRepositoryTest : BaseTest() {

	private lateinit var ffs: FakeFileSystem
	private lateinit var toml: Toml

	@MockK
	private lateinit var syncJournal: SyncJournal

	@MockK
	private lateinit var idAllocator: IdAllocator

	@MockK
	private lateinit var projectMetadataDatasource: ProjectMetadataDatasource

	private lateinit var sceneMetadataDatasource: SceneMetadataDatasource
	private lateinit var sceneDatasource: SceneDatasource
	private lateinit var statisticsRepository: StatisticsRepository
	private lateinit var writingSessionTracker: WritingSessionTracker

	private lateinit var contentRepo: SceneContentRepository
	private lateinit var repo: SceneRepository
	private lateinit var service: SceneEditorService

	@BeforeEach
	override fun setup() {
		super.setup()
		ffs = FakeFileSystem()
		toml = createTomlSerializer()
		MockKAnnotations.init(this, relaxUnitFun = true)
		setupKoin()

		statisticsRepository = mockk(relaxed = true)

		coEvery { projectMetadataDatasource.loadMetadata(any()) } returns ProjectMetadata(
			info = Info(
				created = Instant.parse("2022-01-01T00:00:00.000Z"),
				dataVersion = 1,
			)
		)
		coEvery { syncJournal.isServerSynchronized() } returns false
		coEvery { syncJournal.isEntityDirty(any()) } returns false
		coEvery { syncJournal.markEntityAsDirty(any()) } just Runs
	}

	private fun createStack(
		projectDef: ProjectDef,
		tracker: WritingSessionTracker = mockk(relaxed = true),
		fileSystem: FileSystem = ffs,
	) {
		sceneMetadataDatasource = SceneMetadataDatasource(ffs, toml, projectDef)
		sceneDatasource = SceneDatasource(projectDef, fileSystem)
		contentRepo = SceneContentRepository(projectDef, sceneDatasource)
		val sceneMetadataRepository = SceneMetadataRepository(
			projectDef = projectDef,
			sceneMetadataDatasource = sceneMetadataDatasource,
			projectMetadataDatasource = projectMetadataDatasource,
			strRes = mockk(relaxed = true),
			clock = Clock.System,
		)
		val referenceIndexRepository = mockk<ReferenceIndexRepository>(relaxed = true)
		writingSessionTracker = tracker
		repo = SceneRepository(
			projectDef = projectDef,
			syncJournal = syncJournal,
			idAllocator = idAllocator,
			sceneMetadataDatasource = sceneMetadataDatasource,
			sceneDatasource = sceneDatasource,
			clock = Clock.System,
		)
		service = SceneEditorService(
			sceneEditorRepository = repo,
			sceneContentRepository = contentRepo,
			sceneMetadataRepository = sceneMetadataRepository,
			referenceIndexRepository = referenceIndexRepository,
			statisticsRepository = statisticsRepository,
			writingSessionTracker = writingSessionTracker,
			timeLineRepository = mockk(relaxed = true),
		)
	}

	@Test
	fun `Subscribe to Buffer Updates`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()

		val newContent = SceneContent(
			scene = SceneItem(getProject1Def(), SceneItem.Type.Scene, 1, "Scene ID 1", 0),
			markdown = "New Content!!"
		)

		val onBufferUpdate: (suspend (SceneBuffer) -> Unit) = mockk()
		val sceneBufferSlot = slot<SceneBuffer>()
		coEvery { onBufferUpdate(capture(sceneBufferSlot)) } just Runs

		val subJob = contentRepo.subscribeToBufferUpdates(null, scope, onBufferUpdate)

		contentRepo.onContentChanged(newContent, UpdateSource.Editor)
		advanceUntilIdle()
		subJob.cancelAndJoin()
		coVerify(atLeast = 1) { onBufferUpdate(any()) }

		assertTrue(sceneBufferSlot.isCaptured)
		val updated = sceneBufferSlot.captured
		assertEquals(newContent.scene, updated.content.scene)
		assertEquals(UpdateSource.Editor, updated.source)
		assertEquals(newContent.markdown, updated.content.markdown)
	}

	@Test
	fun `Subscribe to Buffer Updates for one scene`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()

		val sceneItem2 = SceneItem(getProject1Def(), SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		val newContent = SceneContent(
			scene = SceneItem(getProject1Def(), SceneItem.Type.Scene, 1, "Scene ID 1", 0),
			markdown = "New Content!!"
		)

		val onBufferUpdate: (suspend (SceneBuffer) -> Unit) = mockk()
		coEvery { onBufferUpdate(any()) } just Runs

		val subJob = contentRepo.subscribeToBufferUpdates(sceneItem2, scope, onBufferUpdate)
		contentRepo.onContentChanged(newContent, UpdateSource.Editor)
		advanceUntilIdle()
		subJob.cancelAndJoin()
		coVerify(exactly = 0) { onBufferUpdate(any()) }
	}

	@Test
	fun `Subscribe to Scene Updates`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()

		val summaries = mutableListOf<SceneSummary>()

		val subJob = service.subscribeToSceneUpdates(scope) { summaries.add(it) }
		advanceUntilIdle()
		subJob.cancelAndJoin()

		val summary = summaries.last()
		assertEquals(
			listOf(1, 2, 6, 7),
			summary.sceneTree.root.children.map { it.value.id },
			"Initial summary should carry the project's root scene order",
		)
		assertTrue(summary.hasDirtyBuffer.isEmpty(), "No buffers should be dirty on first load")
	}

	@Test
	fun `Store Scene Buffer when no buffer is loaded`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()

		val sceneItem = SceneItem(getProject1Def(), SceneItem.Type.Scene, 3, "Scene ID 3", 0)

		val stored = service.storeSceneBuffer(sceneItem)
		assertFalse(stored)
	}

	@Test
	fun `Store Scene Buffer raw`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()

		val sceneItem = SceneItem(getProject1Def(), SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		val content = SceneContent(scene = sceneItem, markdown = "Updated scene content ID 3")

		val stored = repo.storeSceneMarkdownRaw(content)
		assertTrue(stored)

		val scene3Path = repo.getSceneFilePath(3).toOkioPath()
		ffs.read(scene3Path) {
			assertEquals(content.markdown, readUtf8())
		}
	}

	@Test
	fun `Replace scene text saves it and drops an older pending editor edit`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()

		val sceneItem = SceneItem(getProject1Def(), SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		service.loadSceneBuffer(sceneItem)

		contentRepo.onContentChanged(SceneContent(sceneItem, "Typed before the replace"), UpdateSource.Editor)
		assertTrue(service.replaceSceneText(sceneItem, "Replaced from outside"))
		advanceUntilIdle()

		assertEquals("Replaced from outside", contentRepo.getSceneBuffer(sceneItem)?.content?.markdown)
		assertFalse(service.hasDirtyBuffer(sceneItem.id))
		ffs.read(repo.getSceneFilePath(3).toOkioPath()) {
			assertEquals("Replaced from outside", readUtf8())
		}
	}

	@Test
	fun `Editor edit made after a replace still applies`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()

		val sceneItem = SceneItem(getProject1Def(), SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		service.loadSceneBuffer(sceneItem)

		service.replaceSceneText(sceneItem, "Replaced from outside")
		contentRepo.onContentChanged(SceneContent(sceneItem, "Typed after the replace"), UpdateSource.Editor)
		advanceUntilIdle()

		assertEquals("Typed after the replace", contentRepo.getSceneBuffer(sceneItem)?.content?.markdown)
		assertTrue(service.hasDirtyBuffer(sceneItem.id))
	}

	@Test
	fun `A save of older text keeps the newer text typed during it`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)
		createStack(projDef)
		service.initialize()
		val sceneItem = SceneItem(getProject1Def(), SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		service.loadSceneBuffer(sceneItem)
		contentRepo.onContentChanged(SceneContent(sceneItem, "Saved text"), UpdateSource.Editor)
		advanceUntilIdle()
		val snapshot = assertNotNull(contentRepo.snapshotBuffer(3))
		contentRepo.onContentChanged(SceneContent(sceneItem, "Saved text and more"), UpdateSource.Editor)
		advanceUntilIdle()

		assertTrue(contentRepo.persistBuffer(snapshot, repo.getSceneFilePath(3)))

		assertEquals("Saved text and more", contentRepo.getSceneBuffer(3)?.content?.markdown)
		assertTrue(contentRepo.hasDirtyBuffer(3))
	}

	@Test
	fun `A save still succeeds when its temp recovery file cannot be deleted`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)
		var failDeletes = false
		val failing = object : ForwardingFileSystem(ffs) {
			override fun delete(path: Path, mustExist: Boolean) {
				if (failDeletes && path.parent?.name == SceneDatasource.BUFFER_DIRECTORY) throw java.io.IOException("disk error")
				super.delete(path, mustExist)
			}
		}
		createStack(projDef, fileSystem = failing)
		service.initialize()
		val sceneItem = SceneItem(projDef, SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		service.loadSceneBuffer(sceneItem)
		contentRepo.onContentChanged(SceneContent(sceneItem, "Text that gets saved"), UpdateSource.Editor)
		advanceUntilIdle()
		val snapshot = assertNotNull(contentRepo.snapshotBuffer(3))
		sceneDatasource.updateTempSceneBuffer(sceneItem) { "Older recovery text" }
		failDeletes = true

		assertTrue(contentRepo.persistBuffer(snapshot, repo.getSceneFilePath(3)))

		assertFalse(contentRepo.hasDirtyBuffer(3))
		ffs.read(repo.getSceneFilePath(3).toOkioPath()) { assertEquals("Text that gets saved", readUtf8()) }
		// The surviving recovery file must not hold older text that a restore would put over this save.
		assertEquals("Text that gets saved", sceneDatasource.loadTempSceneBuffer(sceneItem))
	}

	@Test
	fun `A late finishing older save does not put its text back in the recovery file`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)
		var failDeletes = false
		val failing = object : ForwardingFileSystem(ffs) {
			override fun delete(path: Path, mustExist: Boolean) {
				if (failDeletes && path.parent?.name == SceneDatasource.BUFFER_DIRECTORY) throw java.io.IOException("disk error")
				super.delete(path, mustExist)
			}
		}
		createStack(projDef, fileSystem = failing)
		service.initialize()
		val sceneItem = SceneItem(projDef, SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		service.loadSceneBuffer(sceneItem)
		contentRepo.onContentChanged(SceneContent(sceneItem, "First text"), UpdateSource.Editor)
		advanceUntilIdle()
		val older = assertNotNull(contentRepo.snapshotBuffer(3))
		contentRepo.onContentChanged(SceneContent(sceneItem, "Newer text"), UpdateSource.Editor)
		advanceUntilIdle()
		val newer = assertNotNull(contentRepo.snapshotBuffer(3))
		sceneDatasource.updateTempSceneBuffer(sceneItem) { "Older recovery text" }
		failDeletes = true

		// The newer save's cleanup runs first, then the older save's.
		assertTrue(contentRepo.persistBuffer(newer, repo.getSceneFilePath(3)))
		assertTrue(contentRepo.persistBuffer(older, repo.getSceneFilePath(3)))

		assertEquals("Newer text", sceneDatasource.loadTempSceneBuffer(sceneItem))
	}

	@Test
	fun `A save fails visibly when its stale temp recovery file can neither be deleted nor overwritten`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)
		var failTempChanges = false
		val failing = object : ForwardingFileSystem(ffs) {
			override fun delete(path: Path, mustExist: Boolean) {
				if (failTempChanges && path.parent?.name == SceneDatasource.BUFFER_DIRECTORY) throw java.io.IOException("disk error")
				super.delete(path, mustExist)
			}

			override fun atomicMove(source: Path, target: Path) {
				if (failTempChanges && target.parent?.name == SceneDatasource.BUFFER_DIRECTORY) throw java.io.IOException("disk error")
				super.atomicMove(source, target)
			}
		}
		createStack(projDef, fileSystem = failing)
		service.initialize()
		val sceneItem = SceneItem(projDef, SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		service.loadSceneBuffer(sceneItem)
		contentRepo.onContentChanged(SceneContent(sceneItem, "Text that gets saved"), UpdateSource.Editor)
		advanceUntilIdle()
		val snapshot = assertNotNull(contentRepo.snapshotBuffer(3))
		sceneDatasource.updateTempSceneBuffer(sceneItem) { "Older recovery text" }
		failTempChanges = true

		assertFailsWith<java.io.IOException> { contentRepo.persistBuffer(snapshot, repo.getSceneFilePath(3)) }
	}

	@Test
	fun `Forgetting a buffer does not fail when its temp recovery file cannot be deleted`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)
		var failDeletes = false
		val failing = object : ForwardingFileSystem(ffs) {
			override fun delete(path: Path, mustExist: Boolean) {
				if (failDeletes && path.parent?.name == SceneDatasource.BUFFER_DIRECTORY) throw java.io.IOException("disk error")
				super.delete(path, mustExist)
			}
		}
		createStack(projDef, fileSystem = failing)
		service.initialize()
		val sceneItem = SceneItem(projDef, SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		service.loadSceneBuffer(sceneItem)
		contentRepo.onContentChanged(SceneContent(sceneItem, "Unsaved text"), UpdateSource.Editor)
		advanceUntilIdle()
		failDeletes = true

		contentRepo.forgetBuffer(sceneItem)

		assertNull(contentRepo.getSceneBuffer(3))
		assertFalse(contentRepo.dropBuffer(sceneItem))
	}

	@Test
	fun `Discarding a buffer fails when its temp recovery file cannot be deleted`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)
		var failDeletes = false
		val failing = object : ForwardingFileSystem(ffs) {
			override fun delete(path: Path, mustExist: Boolean) {
				if (failDeletes && path.parent?.name == SceneDatasource.BUFFER_DIRECTORY) throw java.io.IOException("disk error")
				super.delete(path, mustExist)
			}
		}
		createStack(projDef, fileSystem = failing)
		service.initialize()
		val sceneItem = SceneItem(projDef, SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		service.loadSceneBuffer(sceneItem)
		contentRepo.onContentChanged(SceneContent(sceneItem, "Unsaved text"), UpdateSource.Editor)
		advanceUntilIdle()
		failDeletes = true

		assertFailsWith<java.io.IOException> { contentRepo.dropBuffer(sceneItem) }
	}

	@Test
	fun `A temp save still writing when the scene is saved leaves no temp file`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)
		val sceneWritten = CountDownLatch(1)
		var tempLanded = false
		var saveMidWrite: (() -> Unit)? = null
		val racing = object : ForwardingFileSystem(ffs) {
			override fun atomicMove(source: Path, target: Path) {
				val toBuffers = target.parent?.name == SceneDatasource.BUFFER_DIRECTORY
				if (toBuffers) saveMidWrite?.also { saveMidWrite = null }?.invoke()
				super.atomicMove(source, target)
				if (toBuffers) tempLanded = true
				if (SceneDatasource.validateSceneFilename(target.name) && SceneDatasource.getSceneIdFromFilename(target.name) == 3) sceneWritten.countDown()
			}
		}
		createStack(projDef, fileSystem = racing)
		service.initialize()
		val sceneItem = SceneItem(projDef, SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		service.loadSceneBuffer(sceneItem)
		val saved = AtomicBoolean(false)
		var saver: Thread? = null
		saveMidWrite = {
			val snapshot = assertNotNull(contentRepo.snapshotBuffer(3))
			val thread = Thread { saved.set(runBlocking { contentRepo.persistBuffer(snapshot, repo.getSceneFilePath(3)) }) }
			saver = thread
			thread.start()
			// Holds the temp write open until the save has cleared the temp file or is waiting on a lock to.
			assertTrue(sceneWritten.await(10, TimeUnit.SECONDS))
			val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
			while (thread.state != Thread.State.TERMINATED && !thread.isWaitingOnLockIn("persistBuffer")) {
				assertTrue(System.nanoTime() < deadline)
				Thread.onSpinWait()
			}
		}

		contentRepo.onContentChanged(SceneContent(sceneItem, "Saved while its temp save writes"), UpdateSource.Editor)
		advanceUntilIdle()
		assertNotNull(saver).join()

		assertTrue(tempLanded)
		assertTrue(saved.get())
		assertFalse(contentRepo.hasDirtyBuffer(3))
		assertFalse(ffs.exists(getTempBufferPath(3)))
	}

	@Test
	fun `Restoring unsaved edits while they are being rewritten restores the rewrite`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)
		var midRewrite: (() -> Unit)? = null
		val racing = object : ForwardingFileSystem(ffs) {
			override fun atomicMove(source: Path, target: Path) {
				if (target.parent?.name == SceneDatasource.BUFFER_DIRECTORY) midRewrite?.also { midRewrite = null }?.invoke()
				super.atomicMove(source, target)
			}
		}
		createStack(projDef, fileSystem = racing)
		writeTempBuffer(3)
		service.initialize(restoreUnsavedEdits = false)
		val sceneItem = SceneItem(projDef, SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		var restorer: Thread? = null
		midRewrite = {
			val thread = Thread { contentRepo.restoreTempBuffers() }
			restorer = thread
			thread.start()
			val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
			while (thread.state != Thread.State.TERMINATED && !thread.isWaitingOnLockIn("restoreTempBuffers")) {
				assertTrue(System.nanoTime() < deadline)
				Thread.onSpinWait()
			}
		}

		assertTrue(contentRepo.updateUnrestoredEdits(sceneItem) { "Rewritten" })
		assertNotNull(restorer).join()

		assertEquals("Rewritten", contentRepo.getSceneBuffer(3)?.content?.markdown)
	}

	private fun Thread.isWaitingOnLockIn(method: String): Boolean =
		state == Thread.State.WAITING &&
			LockSupport.getBlocker(this) is AbstractQueuedSynchronizer &&
			stackTrace.any { it.methodName == method }

	@Test
	fun `Dropping a buffer does not wait for its temp save to finish writing`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)
		var midWrite: (() -> Unit)? = null
		val stalling = object : ForwardingFileSystem(ffs) {
			override fun sink(file: Path, mustCreate: Boolean): okio.Sink {
				if (file.parent?.name == SceneDatasource.BUFFER_DIRECTORY) midWrite?.also { midWrite = null }?.invoke()
				return super.sink(file, mustCreate)
			}
		}
		createStack(projDef, fileSystem = stalling)
		service.initialize()
		val sceneItem = SceneItem(projDef, SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		service.loadSceneBuffer(sceneItem)
		var dropper: Thread? = null
		var droppedMidWrite = false
		midWrite = {
			val thread = Thread { contentRepo.dropBuffer(sceneItem) }
			dropper = thread
			thread.start()
			thread.join(2000)
			droppedMidWrite = !thread.isAlive
		}

		contentRepo.onContentChanged(SceneContent(sceneItem, "Dropped while its temp save writes"), UpdateSource.Editor)
		advanceUntilIdle()
		assertNotNull(dropper).join()

		assertTrue(droppedMidWrite)
		assertNull(contentRepo.getSceneBuffer(3))
		assertFalse(ffs.exists(getTempBufferPath(3)))
	}

	@Test
	fun `Rewriting scene text keeps edits still in the debounce`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()

		val sceneItem = SceneItem(getProject1Def(), SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		service.loadSceneBuffer(sceneItem)

		contentRepo.onContentChanged(SceneContent(sceneItem, "Content of scene id 3, typed"), UpdateSource.Editor)
		assertTrue(service.rewriteSceneText(sceneItem) { it.replace("scene", "chapter") })
		advanceUntilIdle()

		assertEquals("Content of chapter id 3, typed", contentRepo.getSceneBuffer(sceneItem)?.content?.markdown)
		assertFalse(service.hasDirtyBuffer(sceneItem.id))
		ffs.read(repo.getSceneFilePath(3).toOkioPath()) {
			assertEquals("Content of chapter id 3, typed", readUtf8())
		}
		coVerify { writingSessionTracker.onSceneSaved(3, "Content of scene id 3, typed", UpdateSource.Editor, any()) }
		coVerify { writingSessionTracker.onSceneSaved(3, "Content of chapter id 3, typed", UpdateSource.Repository, any()) }
	}

	@Test
	fun `Rewriting scene text keeps credit for words typed since the baseline`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)
		val globalSettingsStore = mockk<GlobalSettingsStore>(relaxed = true)
		coEvery { globalSettingsStore.ensureInstallId() } returns "device-test"
		val activity = WritingActivityRepository(WritingActivityDatasource(ffs, toml, projDef), globalSettingsStore, projDef)

		createStack(projDef, WritingSessionTracker(activity, Clock.System, projDef))
		service.initialize()

		val sceneItem = SceneItem(getProject1Def(), SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		service.loadSceneBuffer(sceneItem)

		contentRepo.onContentChanged(SceneContent(sceneItem, "Content of scene id 3 typed words here"), UpdateSource.Editor)
		assertTrue(service.rewriteSceneText(sceneItem) { it.replace("scene", "chapter") })
		advanceUntilIdle()
		contentRepo.onContentChanged(
			SceneContent(sceneItem, "Content of chapter id 3 typed words here again"),
			UpdateSource.Editor,
		)
		advanceUntilIdle()

		assertEquals(4, activity.loadOwnLog().sessions.sumOf { it.wordsWritten })
	}

	@Test
	fun `A scene rewritten before it was open is anchored at the rewritten text`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef, mockk(relaxed = true))
		service.initialize()

		val sceneItem = SceneItem(getProject1Def(), SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		assertTrue(service.rewriteSceneText(sceneItem) { it.replace("scene", "chapter") })
		advanceUntilIdle()
		service.loadSceneBuffer(sceneItem)

		verify { writingSessionTracker.ensureBaseline(3, "Content of chapter id 3", any()) }
	}

	@Test
	fun `Rewriting scene text that changes nothing writes nothing`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()

		val sceneItem = SceneItem(getProject1Def(), SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		service.loadSceneBuffer(sceneItem)

		assertFalse(service.rewriteSceneText(sceneItem) { it.replace("Bob", "Robert") })
		advanceUntilIdle()

		assertFalse(service.hasDirtyBuffer(sceneItem.id))
		coVerify(exactly = 0) { writingSessionTracker.onSceneSaved(any(), any(), any(), any()) }
		coVerify(exactly = 0) { statisticsRepository.markDirty() }
	}

	@Test
	fun `Load Scene Buffer, then store it`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()

		val sceneItem = SceneItem(getProject1Def(), SceneItem.Type.Scene, 3, "Scene ID 3", 0)

		val buffer = service.loadSceneBuffer(sceneItem)
		assertEquals(sceneItem, buffer.content.scene)
		assertEquals("Content of scene id 3", buffer.content.markdown)

		val stored = service.storeSceneBuffer(sceneItem)
		assertTrue(stored)
	}

	@Test
	fun `An editor update carrying the loaded text leaves the buffer clean`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()
		val scene = SceneItem(projDef, SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		val loaded = service.loadSceneBuffer(scene)
		val metadataBefore = sceneMetadataDatasource.loadMetadata(scene.id)

		service.onContentChanged(SceneContent(scene, loaded.content.markdown!!), UpdateSource.Editor)
		advanceUntilIdle()

		assertFalse(contentRepo.hasDirtyBuffer(scene.id))
		assertFalse(ffs.exists(getTempBufferPath(scene.id)))
		assertEquals(metadataBefore, sceneMetadataDatasource.loadMetadata(scene.id))

		service.onContentChanged(SceneContent(scene, "A real edit"), UpdateSource.Editor)
		advanceUntilIdle()

		assertTrue(contentRepo.hasDirtyBuffer(scene.id))
		assertTrue(ffs.exists(getTempBufferPath(scene.id)))
	}

	@Test
	fun `No dirty buffers on first load`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()

		assertFalse(contentRepo.hasDirtyBuffers())
	}

	private fun getTempBufferPath(sceneId: Int): Path {
		val bufferDir = sceneDatasource.getSceneBufferDirectory().toOkioPath()
		ffs.createDirectories(bufferDir)
		return bufferDir / "$sceneId.md"
	}

	private fun content(sceneId: Int) = "This is _test_ temp buffer content for Scene $sceneId"

	private fun writeTempBuffer(sceneId: Int) {
		val tempBufPath = getTempBufferPath(sceneId)
		ffs.write(tempBufPath) {
			writeUtf8(content(sceneId))
		}
	}

	@Test
	fun `Dirty buffer on first load because of temp buffer`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		writeTempBuffer(1)

		service.initialize()

		assertTrue(contentRepo.hasDirtyBuffers())
		assertTrue(contentRepo.hasDirtyBuffer(1))
		assertFalse(contentRepo.hasDirtyBuffer(2))
	}

	@Test
	fun `A scope that did not restore temp buffers leaves them on disk`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		writeTempBuffer(1)

		service.initialize(restoreUnsavedEdits = false)
		assertFalse(contentRepo.hasDirtyBuffer(1))

		contentRepo.onScopeClose(mockk())
		assertTrue(ffs.exists(getTempBufferPath(1)))
	}

	@Test
	fun `Closing a project whose folder is gone neither fails nor brings the folder back`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()
		ffs.deleteRecursively(projDef.path.toOkioPath())

		contentRepo.onScopeClose(mockk())

		assertFalse(ffs.exists(projDef.path.toOkioPath()))
	}

	@Test
	fun `Discard Dirty buffer`() = runTest(mainTestDispatcher) {
		val sceneId = 1
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		writeTempBuffer(sceneId)

		service.initialize()
		assertTrue(contentRepo.hasDirtyBuffer(sceneId))

		val sceneItem = SceneItem(getProject1Def(), SceneItem.Type.Scene, sceneId, "Scene ID $sceneId", 0)
		service.discardSceneBuffer(sceneItem)

		assertFalse(contentRepo.hasDirtyBuffer(1))

		val temp2Path = getTempBufferPath(1)
		assertFalse(ffs.exists(temp2Path))
	}

	@Test
	fun `Discard all dirty buffers`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		writeTempBuffer(1)
		writeTempBuffer(3)

		service.initialize()
		assertTrue(contentRepo.hasDirtyBuffers())

		service.discardAllBuffers()

		assertFalse(contentRepo.hasDirtyBuffers())
		assertFalse(ffs.exists(getTempBufferPath(1)))
		assertFalse(ffs.exists(getTempBufferPath(3)))
		ffs.read(repo.getSceneFilePath(1).toOkioPath()) {
			assertEquals("Content of scene id 1", readUtf8())
		}
	}

	@Test
	fun `Discard all drops the dirty buffer of an archived scene`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		writeTempBuffer(1)
		writeTempBuffer(3)

		service.initialize()
		assertTrue(repo.archiveScene(SceneItem(projDef, SceneItem.Type.Scene, 1, "Scene ID 1", 0)))
		assertTrue(contentRepo.hasDirtyBuffer(1))

		service.discardAllBuffers()

		assertFalse(contentRepo.hasDirtyBuffers())
		assertNull(contentRepo.getSceneBuffer(1))
		assertFalse(ffs.exists(getTempBufferPath(1)))
		assertFalse(ffs.exists(getTempBufferPath(3)))
	}

	@Test
	fun `Store all saves the dirty buffer of an archived scene into the archive`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		writeTempBuffer(1)

		service.initialize()
		assertTrue(service.archiveScene(SceneItem(projDef, SceneItem.Type.Scene, 1, "Scene ID 1", 0)))

		service.storeAllBuffers()

		assertFalse(contentRepo.hasDirtyBuffers())
		assertFalse(ffs.exists(getTempBufferPath(1)))
		val archivedPath = assertNotNull(repo.resolveScenePathFromFilesystemIncludingArchived(1))
		ffs.read(archivedPath.toOkioPath()) {
			assertEquals(content(1), readUtf8())
		}
	}

	@Test
	fun `Store all drops the dirty buffer of a deleted scene`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		writeTempBuffer(1)
		writeTempBuffer(3)

		service.initialize()
		// Deleted behind the service's back, so the buffer outlives its scene.
		assertTrue(repo.deleteScene(SceneItem(projDef, SceneItem.Type.Scene, 1, "Scene ID 1", 0)))

		service.storeAllBuffers()

		assertFalse(contentRepo.hasDirtyBuffers())
		assertFalse(ffs.exists(getTempBufferPath(1)))
		ffs.read(repo.getSceneFilePath(3).toOkioPath()) {
			assertEquals(content(3), readUtf8())
		}
	}

	@Test
	fun `Deleting a scene drops its unsaved buffer and temp file`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		writeTempBuffer(1)
		writeTempBuffer(3)

		service.initialize()
		assertTrue(service.deleteScene(SceneItem(projDef, SceneItem.Type.Scene, 1, "Scene ID 1", 0)))

		assertNull(contentRepo.getSceneBuffer(1))
		assertFalse(ffs.exists(getTempBufferPath(1)))
		assertTrue(contentRepo.hasDirtyBuffer(3))
		assertTrue(ffs.exists(getTempBufferPath(3)))
	}

	@Test
	fun `A flushed edit stays saved when its debounce elapses`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()
		val scene = SceneItem(projDef, SceneItem.Type.Scene, 3, "Scene ID 3", 0)
		service.loadSceneBuffer(scene)

		service.onContentChanged(SceneContent(scene, "Flushed edit"), UpdateSource.Editor)
		contentRepo.flushPendingContent(scene.id)
		assertTrue(service.storeSceneBuffer(scene))
		advanceUntilIdle()

		assertEquals("Flushed edit", contentRepo.getSceneBuffer(scene)?.content?.markdown)
		assertFalse(contentRepo.hasDirtyBuffer(scene.id))
		assertFalse(ffs.exists(getTempBufferPath(3)))
		ffs.read(repo.getSceneFilePath(3).toOkioPath()) {
			assertEquals("Flushed edit", readUtf8())
		}
	}

	@Test
	fun `Archiving a scene keeps edits still waiting in the debounce`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()
		val scene = SceneItem(projDef, SceneItem.Type.Scene, 1, "Scene ID 1", 0)
		service.loadSceneBuffer(scene)

		service.onContentChanged(SceneContent(scene, "Typed just before archiving"), UpdateSource.Editor)
		assertTrue(service.archiveScene(scene))
		advanceUntilIdle()

		val archivedPath = assertNotNull(repo.resolveScenePathFromFilesystemIncludingArchived(1))
		ffs.read(archivedPath.toOkioPath()) {
			assertEquals("Typed just before archiving", readUtf8())
		}
		assertNull(contentRepo.getSceneBuffer(1))
		assertFalse(ffs.exists(getTempBufferPath(1)))
	}

	@Test
	fun `Archiving a scene keeps edits typed after its last autosave`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()
		val scene = SceneItem(projDef, SceneItem.Type.Scene, 1, "Scene ID 1", 0)
		service.loadSceneBuffer(scene)
		service.onContentChanged(SceneContent(scene, "Autosaved"), UpdateSource.Editor)
		advanceUntilIdle()
		assertTrue(contentRepo.hasDirtyBuffer(1))

		service.onContentChanged(SceneContent(scene, "Autosaved, then more"), UpdateSource.Editor)
		assertTrue(service.archiveScene(scene))
		advanceUntilIdle()

		val archivedPath = assertNotNull(repo.resolveScenePathFromFilesystemIncludingArchived(1))
		ffs.read(archivedPath.toOkioPath()) {
			assertEquals("Autosaved, then more", readUtf8())
		}
		assertFalse(contentRepo.hasDirtyBuffers())
		assertFalse(ffs.exists(getTempBufferPath(1)))
	}

	@Test
	fun `Deleting a scene drops edits still waiting in the debounce`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()
		val scene = SceneItem(projDef, SceneItem.Type.Scene, 1, "Scene ID 1", 0)
		service.loadSceneBuffer(scene)

		service.onContentChanged(SceneContent(scene, "Typed just before deleting"), UpdateSource.Editor)
		assertTrue(service.deleteScene(scene))
		advanceUntilIdle()
		service.storeAllBuffers()

		assertNull(contentRepo.getSceneBuffer(1))
		assertFalse(contentRepo.hasDirtyBuffers())
		assertFalse(ffs.exists(getTempBufferPath(1)))
		assertNull(repo.resolveScenePathFromFilesystemIncludingArchived(1))
	}

	@Test
	fun `Scope close keeps the temp file of an unsaved buffer`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		writeTempBuffer(1)
		writeTempBuffer(3)

		service.initialize()
		service.storeSceneBuffer(SceneItem(projDef, SceneItem.Type.Scene, 3, "Scene ID 3", 0))
		// A stray temp file whose buffer is clean.
		writeTempBuffer(3)

		contentRepo.onScopeClose(mockk())

		ffs.read(getTempBufferPath(1)) {
			assertEquals(content(1), readUtf8())
		}
		assertFalse(ffs.exists(getTempBufferPath(3)))
	}

	@Test
	fun `Unsaved buffer survives a scope close and reopen`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		writeTempBuffer(1)
		service.initialize()
		contentRepo.onScopeClose(mockk())

		createStack(projDef)
		service.initialize()

		assertTrue(contentRepo.hasDirtyBuffer(1))
		assertEquals(content(1), contentRepo.getSceneBuffer(1)?.content?.markdown)
	}

	@Test
	fun `Synced content leaves no temp file to reload as unsaved`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()
		val scene = SceneItem(projDef, SceneItem.Type.Scene, 1, "Scene ID 1", 0)
		contentRepo.onContentChanged(SceneContent(scene, "From the server"), UpdateSource.Sync)
		advanceUntilIdle()

		assertEquals("From the server", contentRepo.getSceneBuffer(1)?.content?.markdown)
		assertFalse(contentRepo.hasDirtyBuffer(1))
		assertFalse(ffs.exists(getTempBufferPath(1)))

		createStack(projDef)
		service.initialize()

		assertFalse(contentRepo.hasDirtyBuffers())
	}

	@Test
	fun `Store all dirty buffers`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		writeTempBuffer(1)
		writeTempBuffer(3)

		service.initialize()

		assertTrue(contentRepo.hasDirtyBuffers())
		assertTrue(contentRepo.hasDirtyBuffer(1))
		assertTrue(contentRepo.hasDirtyBuffer(3))

		service.storeAllBuffers()

		assertFalse(ffs.exists(getTempBufferPath(1)))
		assertFalse(ffs.exists(getTempBufferPath(3)))

		assertFalse(contentRepo.hasDirtyBuffers())
		assertFalse(contentRepo.hasDirtyBuffer(1))
		assertFalse(contentRepo.hasDirtyBuffer(3))

		val scene1Path = repo.getSceneFilePath(1).toOkioPath()
		ffs.read(scene1Path) {
			assertEquals(content(1), readUtf8())
		}

		val scene2Path = repo.getSceneFilePath(3).toOkioPath()
		ffs.read(scene2Path) {
			assertEquals(content(3), readUtf8())
		}
	}

	@Test
	fun `Resolve path for scene ID`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		val path = repo.resolveScenePathFromFilesystem(3)?.toOkioPath()
		assertNotNull(path)

		val pathSegments = path.segments.reversed()
		assertEquals("0-Scene ID 3-3.md", pathSegments[0])
		assertEquals("1-Chapter ID 2-2", pathSegments[1])
		assertEquals("scenes", pathSegments[2])
	}

	@Test
	fun `Get all scenes`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()

		val scenes = repo.getScenes()
		assertEquals(
			listOf(
				getSceneItem(1, 0),
				getSceneItem(2, 1, SceneItem.Type.Group),
				getSceneItem(6, 2),
				getSceneItem(7, 3),
				getSceneItem(3, 0),
				getSceneItem(4, 1),
				getSceneItem(5, 2),
			).sortedBy { it.id },
			scenes.sortedBy { it.id }
		)
	}

	private fun getSceneItem(
		id: Int,
		order: Int,
		type: SceneItem.Type = SceneItem.Type.Scene
	): SceneItem {
		return SceneItem(
			projectDef = getProject1Def(),
			type = type,
			id = id,
			name = if (type == SceneItem.Type.Scene) "Scene ID $id" else "Chapter ID $id",
			order = order
		)
	}

	@Test
	fun `Rationalize Tree`() = runTest(mainTestDispatcher) {
		val projDef = getProject1Def()
		createProject(ffs, PROJECT_1_NAME)

		createStack(projDef)
		service.initialize()

		val oldPath1 = repo.getSceneFilePath(1).toOkioPath()
		val oldPath6 = repo.getSceneFilePath(6).toOkioPath()

		assertTrue(ffs.exists(oldPath1))
		assertTrue(ffs.exists(oldPath6))

		val node1 = repo.rawTree.find { it.id == 1 }
		val node6 = repo.rawTree.find { it.id == 6 }

		node1.value = node1.value.copy(order = 2)
		node6.value = node6.value.copy(order = 0)

		repo.rationalizeTree()

		assertFalse(ffs.exists(oldPath1))
		assertFalse(ffs.exists(oldPath6))

		val newPath1 = repo.getSceneFilePath(1).toOkioPath()
		val newPath6 = repo.getSceneFilePath(6).toOkioPath()

		assertTrue(ffs.exists(newPath1))
		assertTrue(ffs.exists(newPath6))

		assertNotEquals(oldPath1, newPath1)
		assertNotEquals(oldPath6, newPath6)
	}
}
