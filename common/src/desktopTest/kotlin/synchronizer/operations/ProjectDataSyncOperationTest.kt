package synchronizer.operations

import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.base.board.BoardDef
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectDataConflictDto
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectDataDto
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectTheme
import com.darkrockstudios.apps.hammer.base.http.synchronizer.ProjectDataConflictException
import com.darkrockstudios.apps.hammer.base.http.synchronizer.ProjectDataHasher
import com.darkrockstudios.apps.hammer.base.timeline.TimelineDef
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.isFailure
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataConflict
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataConflictBroker
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataConflictUnresolvedException
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataDatasource
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataRepository
import com.darkrockstudios.apps.hammer.common.data.projectdata.StoredProjectData
import com.darkrockstudios.apps.hammer.common.data.projectdata.withAutoMerged
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.IdConflictResolutionState
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournalDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogMessage
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.ProjectDataSyncOperation
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.server.ProjectDataApi
import createProjectDirectories
import getProjectDef
import io.mockk.MockKAnnotations
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncStatisticsRefresher
import com.darkrockstudios.apps.hammer.base.http.projectdata.WordCountGoal
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.impl.annotations.MockK
import io.mockk.spyk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import net.peanuuutz.tomlkt.Toml
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import utils.BaseTest
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/**
 * Classical-style: drives a real [ProjectDataRepository] / [ProjectDataDatasource] over a
 * [FakeFileSystem] and a real [ProjectDataConflictBroker]. Only the network ([ProjectDataApi])
 * and the global settings store are mocked. Disk-backed [StoredProjectData] is the observable
 * outcome.
 */
class ProjectDataSyncOperationTest : BaseTest() {

	private val projectDef = getProjectDef(PROJECT_2_NAME)

	@MockK
	private lateinit var api: ProjectDataApi

	@MockK(relaxed = true)
	private lateinit var globalSettingsStore: GlobalSettingsStore

	@MockK(relaxed = true)
	private lateinit var syncJournalDatasource: SyncJournalDatasource

	@MockK(relaxed = true)
	private lateinit var syncStatisticsRefresher: SyncStatisticsRefresher

	private lateinit var fileSystem: FakeFileSystem
	private lateinit var toml: Toml
	private lateinit var datasource: ProjectDataDatasource
	private lateinit var repository: ProjectDataRepository
	private lateinit var broker: ProjectDataConflictBroker

	@BeforeEach
	override fun setup() {
		super.setup()
		MockKAnnotations.init(this, relaxUnitFun = true)

		coEvery { globalSettingsStore.userIdOrThrow() } returns 1L

		fileSystem = FakeFileSystem()
		toml = createTomlSerializer()
		createProjectDirectories(fileSystem)

		setupKoin(module {
			scope<ProjectDefScope> {
				scoped { projectDef }
				scoped { syncJournalDatasource }
			}
		})

		datasource = ProjectDataDatasource(fileSystem, toml, projectDef)
		repository = ProjectDataRepository(datasource, projectDef)
		broker = ProjectDataConflictBroker(projectDef)
	}

	private fun createOperation() = ProjectDataSyncOperation(
		projectDef = projectDef,
		repository = repository,
		api = api,
		broker = broker,
		globalSettingsStore = globalSettingsStore,
		syncStatisticsRefresher = syncStatisticsRefresher,
	)

	private fun state(onlyNew: Boolean = false) = IdConflictResolutionState(
		onlyNew = onlyNew,
		clientSyncData = projectData,
		entityState = entityState,
		serverSyncData = beganResponse,
		collatedIds = collatedIds,
		maxId = 11,
		newClientIds = emptyList(),
	)

	private suspend fun ProjectDataSyncOperation.run(onlyNew: Boolean = false) = execute(
		state = state(onlyNew),
		onProgress = { _, _ -> },
		onLog = {},
		onConflict = {},
		onComplete = {},
	)

	@Test
	fun `server has no data and local is empty is a no-op success`() = runTest {
		coEvery { api.getProjectData(any(), any()) } returns Result.success(null)

		val result = createOperation().run()

		assertTrue(isSuccess(result))
		coVerify(exactly = 0) { api.uploadProjectData(any(), any(), any(), any()) }
	}

	@Test
	fun `server has no data but local has data uploads with no original hash`() = runTest {
		val local = ProjectData(authorName = "Author")
		datasource.save(StoredProjectData(local, lastSyncedHash = null))
		coEvery { api.getProjectData(any(), any()) } returns Result.success(null)
		coEvery {
			api.uploadProjectData(any(), any(), local, null)
		} returns Result.success(ProjectDataDto(local, "uploaded-hash"))

		val result = createOperation().run()

		assertTrue(isSuccess(result))
		assertEquals("uploaded-hash", repository.state.value?.lastSyncedHash)
		coVerify(exactly = 1) { api.uploadProjectData(any(), any(), local, null) }
	}

	@Test
	fun `server hash matching local records the synced hash when it was missing`() = runTest {
		val local = ProjectData(authorName = "Author")
		val hash = ProjectDataHasher.hash(local)
		datasource.save(StoredProjectData(local, lastSyncedHash = null))
		coEvery { api.getProjectData(any(), any()) } returns
			Result.success(ProjectDataDto(local, hash))

		val result = createOperation().run()

		assertTrue(isSuccess(result))
		assertEquals(hash, repository.state.value?.lastSyncedHash)
		coVerify(exactly = 0) { api.uploadProjectData(any(), any(), any(), any()) }
	}

	@Test
	fun `server hash matching local already recorded is a pure no-op`() = runTest {
		val local = ProjectData(authorName = "Author")
		val hash = ProjectDataHasher.hash(local)
		datasource.save(StoredProjectData(local, lastSyncedHash = hash))
		coEvery { api.getProjectData(any(), any()) } returns
			Result.success(ProjectDataDto(local, hash))

		val result = createOperation().run()

		assertTrue(isSuccess(result))
		assertEquals(StoredProjectData(local, hash), repository.state.value)
	}

	@Test
	fun `a new word count goal from the server marks the statistics stale before it is stored`() = runTest {
		val local = ProjectData(authorName = "Author")
		datasource.save(StoredProjectData(local, lastSyncedHash = ProjectDataHasher.hash(local)))
		val server = local.copy(wordCountGoal = WordCountGoal(WordCountGoal.Cadence.DAY, 500))
		coEvery { api.getProjectData(any(), any()) } returns Result.success(ProjectDataDto(server, "server-hash"))
		var storedWhenMarked: ProjectData? = null
		coEvery { syncStatisticsRefresher.goalChanged() } coAnswers { storedWhenMarked = repository.load().data }

		assertTrue(isSuccess(createOperation().run()))

		assertEquals(local, storedWhenMarked, "marked before the new goal was stored")
		assertEquals(server, repository.load().data)
	}

	@Test
	fun `project data with the same word count goal leaves the statistics alone`() = runTest {
		val local = ProjectData(authorName = "Author")
		datasource.save(StoredProjectData(local, lastSyncedHash = ProjectDataHasher.hash(local)))
		val server = ProjectData(authorName = "Server Author")
		coEvery { api.getProjectData(any(), any()) } returns Result.success(ProjectDataDto(server, "server-hash"))

		assertTrue(isSuccess(createOperation().run()))

		coVerify(exactly = 0) { syncStatisticsRefresher.goalChanged() }
	}

	@Test
	fun `local unchanged since last sync fast-forwards to the server copy`() = runTest {
		val local = ProjectData(authorName = "Author")
		val localHash = ProjectDataHasher.hash(local)
		datasource.save(StoredProjectData(local, lastSyncedHash = localHash))
		val server = ProjectData(authorName = "Server Author")
		coEvery { api.getProjectData(any(), any()) } returns
			Result.success(ProjectDataDto(server, "server-hash"))

		val result = createOperation().run()

		assertTrue(isSuccess(result))
		// The recorded baseline is the hash of the stored data, not the server row's hash —
		// see `fast-forward from a newer-shaped server row must not manufacture a local edit`.
		assertEquals(
			synced(server),
			repository.state.value,
		)
	}

	@Test
	fun `fast-forward from a newer-shaped server row must not manufacture a local edit`() =
		runTest {
			// Simulates a same-protocol peer whose ProjectData gained a field this build doesn't
			// know: the typed decode strips it, so the decoded data hashes differently from the
			// server row's hash.
			val local = ProjectData(authorName = "Author")
			datasource.save(
				StoredProjectData(
					local,
					lastSyncedHash = ProjectDataHasher.hash(local)
				)
			)
			val strippedServerView = ProjectData(authorName = "Server Author")
			val serverRowHash = "hash-including-a-field-this-build-cannot-see"
			coEvery { api.getProjectData(any(), any()) } returns
				Result.success(ProjectDataDto(strippedServerView, serverRowHash))

			assertTrue(isSuccess(createOperation().run()))
			assertEquals(
				synced(strippedServerView),
				repository.state.value,
				"the baseline must be the hash of what was actually stored, not the server row's hash",
			)

			// The next sync must fast-forward again — uploading the stripped copy would delete the
			// unknown field server-side.
			assertTrue(isSuccess(createOperation().run()))
			coVerify(exactly = 0) { api.uploadProjectData(any(), any(), any(), any()) }
	}

	@Test
	fun `a timeline edited locally during sync survives a fast-forward`() = runTest {
		val main = TimelineDef.DEFAULT
		val local = ProjectData(authorName = "Author", timelines = listOf(main))
		datasource.save(StoredProjectData(local, lastSyncedHash = ProjectDataHasher.hash(local)))
		val serverOnly = TimelineDef(id = "b2c3d4e5", name = "Second")
		val server = ProjectData(authorName = "Server Author", timelines = listOf(main, serverOnly))
		coEvery { api.getProjectData(any(), any()) } returns
			Result.success(ProjectDataDto(server, "server-hash"))
		val edited = main.copy(laneOrder = listOf("Alice"))
		val snapshotTaken = CompletableDeferred<Unit>()
		val releaseSnapshot = CompletableDeferred<Unit>()
		val gatedDatasource = spyk(datasource)
		coEvery { gatedDatasource.load() } coAnswers {
			val loaded = datasource.load()
			snapshotTaken.complete(Unit)
			releaseSnapshot.await()
			loaded
		}
		repository = ProjectDataRepository(gatedDatasource, projectDef)

		val sync = async { createOperation().run() }
		snapshotTaken.await()
		// Queues on the repository lock the snapshot read still holds; the lock is FIFO, so the
		// edit lands before the install. A replacing transform, so an edit after the install
		// would drop the server's new timeline.
		val editor = launch(start = CoroutineStart.UNDISPATCHED) {
			repository.updateData { it.copy(timelines = listOf(edited)) }
		}
		releaseSnapshot.complete(Unit)
		val result = sync.await()
		editor.join()

		assertTrue(isSuccess(result))
		assertEquals(
			StoredProjectData(
				ProjectData(authorName = "Server Author", timelines = listOf(edited, serverOnly)),
				ProjectDataHasher.hash(server),
				ProjectDataHasher.hash(server),
			),
			repository.state.value,
		)
		coVerify(exactly = 0) { api.uploadProjectData(any(), any(), any(), any()) }
	}

	@Test
	fun `fresh sync with default local data adopts the server copy without uploading`() = runTest {
		// Never synced on this device: no settings.toml, so the repository hands back
		// default ProjectData() with a null lastSyncedHash. The server already has settings.
		val server = ProjectData(authorName = "Server Author")
		coEvery { api.getProjectData(any(), any()) } returns
			Result.success(ProjectDataDto(server, "server-hash"))

		val result = createOperation().run()

		assertTrue(isSuccess(result))
		assertEquals(
			synced(server),
			repository.state.value,
		)
		coVerify(exactly = 0) { api.uploadProjectData(any(), any(), any(), any()) }
	}

	@Test
	fun `local diverged from server uploads with the last synced hash as baseline`() = runTest {
		val local = ProjectData(authorName = "Local Edit")
		datasource.save(StoredProjectData(local, lastSyncedHash = "stale-hash"))
		val server = ProjectData(authorName = "Server")
		coEvery { api.getProjectData(any(), any()) } returns
			Result.success(ProjectDataDto(server, "server-hash"))
		coEvery {
			api.uploadProjectData(any(), any(), local, "stale-hash")
		} returns Result.success(ProjectDataDto(local, "new-hash"))

		val result = createOperation().run()

		assertTrue(isSuccess(result))
		assertEquals("new-hash", repository.state.value?.lastSyncedHash)
		coVerify(exactly = 1) { api.uploadProjectData(any(), any(), local, "stale-hash") }
	}

	@Test
	fun `a word added while the upload is in flight is kept and left pending`() = runTest {
		val local = ProjectData(authorName = "Local Edit")
		datasource.save(StoredProjectData(local, lastSyncedHash = "stale-hash"))
		coEvery { api.getProjectData(any(), any()) } returns
			Result.success(ProjectDataDto(ProjectData(authorName = "Server"), "server-hash"))
		coEvery {
			api.uploadProjectData(any(), any(), local, "stale-hash")
		} coAnswers {
			repository.updateData { it.copy(dictionaryWords = it.dictionaryWords + "kvothe") }
			Result.success(ProjectDataDto(local, "new-hash"))
		}

		val result = createOperation().run()

		assertTrue(isSuccess(result))
		val stored = repository.state.value
		assertEquals(local.copy(dictionaryWords = setOf("kvothe")), stored?.data)
		// The baseline is what the server holds, so the concurrent add uploads next time.
		assertEquals("new-hash", stored?.lastSyncedHash)
	}

	@Test
	fun `a non-conflict upload failure fails the sync`() = runTest {
		val local = ProjectData(authorName = "Local Edit")
		datasource.save(StoredProjectData(local, lastSyncedHash = "stale-hash"))
		coEvery { api.getProjectData(any(), any()) } returns
			Result.success(ProjectDataDto(ProjectData(authorName = "Server"), "server-hash"))
		coEvery {
			api.uploadProjectData(any(), any(), any(), any())
		} returns Result.failure(RuntimeException("upload exploded"))

		val result = createOperation().run()

		assertTrue(isFailure(result))
	}

	@Test
	fun `a failure to load remote data fails the sync`() = runTest {
		coEvery { api.getProjectData(any(), any()) } returns
			Result.failure(RuntimeException("network down"))

		val result = createOperation().run()

		assertTrue(isFailure(result))
	}

	@Test
	fun `a resolved conflict re-uploads against the server hash and succeeds`() = runTest {
		val local = ProjectData(authorName = "Local Edit")
		datasource.save(StoredProjectData(local, lastSyncedHash = "stale-hash"))
		val server = ProjectData(authorName = "Server")
		coEvery { api.getProjectData(any(), any()) } returns
			Result.success(ProjectDataDto(server, "server-hash"))
		coEvery {
			api.uploadProjectData(any(), any(), local, "stale-hash")
		} returns Result.failure(
			ProjectDataConflictException(ProjectDataConflictDto(server, "server-hash"))
		)
		val resolved = ProjectData(authorName = "Merged")
		coEvery {
			api.uploadProjectData(any(), any(), resolved, "server-hash")
		} returns Result.success(ProjectDataDto(resolved, "resolved-hash"))

		val watcher = launch {
			broker.conflicts.receive()
			broker.resolve(resolved)
		}

		val result = createOperation().run()

		assertTrue(isSuccess(result))
		assertEquals(synced(resolved, "resolved-hash"), repository.state.value)
		coVerify(exactly = 1) { api.uploadProjectData(any(), any(), resolved, "server-hash") }
		watcher.cancel()
	}

	@Test
	fun `a dictionary-only conflict merges both sides without a resolver`() = runTest {
		val local = ProjectData(authorName = "Author", dictionaryWords = setOf("local"))
		datasource.save(StoredProjectData(local, lastSyncedHash = "stale-hash"))
		val server = ProjectData(authorName = "Author", dictionaryWords = setOf("server"))
		coEvery { api.getProjectData(any(), any()) } returns
			Result.success(ProjectDataDto(server, "server-hash"))
		coEvery {
			api.uploadProjectData(any(), any(), local, "stale-hash")
		} returns Result.failure(
			ProjectDataConflictException(ProjectDataConflictDto(server, "server-hash"))
		)
		val merged = local.copy(dictionaryWords = setOf("local", "server"))
		coEvery {
			api.uploadProjectData(any(), any(), merged, "server-hash")
		} returns Result.success(ProjectDataDto(merged, "merged-hash"))

		val result = createOperation().run()

		assertTrue(isSuccess(result))
		assertEquals(synced(merged, "merged-hash"), repository.state.value)
		assertTrue(broker.conflicts.tryReceive().isFailure, "no conflict should reach the resolver")
	}

	@Test
	fun `a conflict on another field still reaches the resolver`() = runTest {
		val local = ProjectData(authorName = "Local Edit", dictionaryWords = setOf("local"))
		datasource.save(StoredProjectData(local, lastSyncedHash = "stale-hash"))
		val server = ProjectData(authorName = "Server", dictionaryWords = setOf("server"))
		coEvery { api.getProjectData(any(), any()) } returns
			Result.success(ProjectDataDto(server, "server-hash"))
		coEvery {
			api.uploadProjectData(any(), any(), local, "stale-hash")
		} returns Result.failure(
			ProjectDataConflictException(ProjectDataConflictDto(server, "server-hash"))
		)
		val resolved = ProjectData(authorName = "Merged", dictionaryWords = setOf("local", "server"))
		coEvery {
			api.uploadProjectData(any(), any(), resolved, "server-hash")
		} returns Result.success(ProjectDataDto(resolved, "resolved-hash"))

		var reported: ProjectData? = null
		val watcher = launch {
			reported = broker.conflicts.receive().local
			broker.resolve(resolved)
		}

		val result = createOperation().run()

		assertTrue(isSuccess(result))
		assertEquals(local, reported)
		assertEquals(synced(resolved, "resolved-hash"), repository.state.value)
		watcher.cancel()
	}

	@Test
	fun `a failed conflict-resolution upload fails the sync`() = runTest {
		val local = ProjectData(authorName = "Local Edit")
		datasource.save(StoredProjectData(local, lastSyncedHash = "stale-hash"))
		val server = ProjectData(authorName = "Server")
		coEvery { api.getProjectData(any(), any()) } returns
			Result.success(ProjectDataDto(server, "server-hash"))
		coEvery {
			api.uploadProjectData(any(), any(), local, "stale-hash")
		} returns Result.failure(
			ProjectDataConflictException(ProjectDataConflictDto(server, "server-hash"))
		)
		val resolved = ProjectData(authorName = "Merged")
		coEvery {
			api.uploadProjectData(any(), any(), resolved, "server-hash")
		} returns Result.failure(RuntimeException("resolution rejected"))

		val watcher = launch {
			broker.conflicts.receive()
			broker.resolve(resolved)
		}

		val result = createOperation().run()

		assertTrue(isFailure(result))
		watcher.cancel()
	}

	@Test
	fun `an aborted conflict fails instead of hanging`() = runTest {
		val local = ProjectData(authorName = "Local Edit")
		datasource.save(StoredProjectData(local, lastSyncedHash = "stale-hash"))
		val server = ProjectData(authorName = "Server")
		coEvery { api.getProjectData(any(), any()) } returns
			Result.success(ProjectDataDto(server, "server-hash"))
		coEvery {
			api.uploadProjectData(any(), any(), any(), any())
		} returns Result.failure(
			ProjectDataConflictException(ProjectDataConflictDto(server, "server-hash"))
		)

		// Bulk-sync flow has no resolver: abort the conflict so the sync fails rather than hangs.
		val watcher = launch {
			broker.conflicts.receive()
			broker.abort()
		}

		assertFailsWith<ProjectDataConflictUnresolvedException> {
			createOperation().execute(
				state = state(),
				onProgress = { _: Float, _: SyncLogMessage? -> },
				onLog = {},
				onConflict = {},
				onComplete = {},
			)
		}

		watcher.cancel()
	}

	@Test
	fun `a lite sync leaves conflicting project data for the next full sync without waiting`() = runTest {
		val local = ProjectData(authorName = "Local Edit")
		val stored = StoredProjectData(local, lastSyncedHash = "stale-hash")
		datasource.save(stored)
		val server = ProjectData(authorName = "Server")
		coEvery { api.getProjectData(any(), any()) } returns
			Result.success(ProjectDataDto(server, "server-hash"))
		coEvery {
			api.uploadProjectData(any(), any(), any(), any())
		} returns Result.failure(
			ProjectDataConflictException(ProjectDataConflictDto(server, "server-hash"))
		)

		val result = withTimeout(1.minutes) { createOperation().run(onlyNew = true) }

		assertTrue(isSuccess(result))
		assertEquals(stored, repository.load())
		assertTrue(broker.conflicts.tryReceive().isFailure, "no conflict should reach the resolver")
		coVerify(exactly = 0) { api.uploadProjectData(any(), any(), any(), any()) }
	}

	@Test
	fun `a deletion racing a theme edit keeps the theme and the deletion without a resolver`() = runTest {
		val main = TimelineDef.DEFAULT
		val doomed = TimelineDef(id = "b2c3d4e5", name = "Scratch")
		val local = ProjectData(timelines = listOf(main, doomed))
		datasource.save(StoredProjectData(local, lastSyncedHash = ProjectDataHasher.hash(local)))
		val server = ProjectData(
			theme = ProjectTheme(primary = "#112233", secondary = "#445566"),
			timelines = listOf(main),
			deletedTimelines = setOf(doomed.id),
		)
		coEvery { api.getProjectData(any(), any()) } returns
			Result.success(ProjectDataDto(server, "server-hash"))
		val snapshotTaken = CompletableDeferred<Unit>()
		val releaseSnapshot = CompletableDeferred<Unit>()
		val gatedDatasource = spyk(datasource)
		coEvery { gatedDatasource.load() } coAnswers {
			val loaded = datasource.load()
			snapshotTaken.complete(Unit)
			releaseSnapshot.await()
			loaded
		}
		repository = ProjectDataRepository(gatedDatasource, projectDef)

		val sync = async { createOperation().run() }
		snapshotTaken.await()
		// A rename of the deleted def lands while the sync holds its snapshot; the tombstone wins.
		val editor = launch(start = CoroutineStart.UNDISPATCHED) {
			repository.updateData { data ->
				data.copy(timelines = data.timelines.map { if (it.id == doomed.id) it.copy(name = "Renamed") else it })
			}
		}
		releaseSnapshot.complete(Unit)
		val result = sync.await()
		editor.join()

		assertTrue(isSuccess(result))
		assertEquals(synced(server), repository.state.value)
		assertTrue(broker.conflicts.tryReceive().isFailure, "no conflict should reach the resolver")
		coVerify(exactly = 0) { api.uploadProjectData(any(), any(), any(), any()) }
	}

	@Test
	fun `a 409 that differs only by a timeline deletion merges without a resolver`() = runTest {
		val main = TimelineDef.DEFAULT
		val doomed = TimelineDef(id = "b2c3d4e5", name = "Scratch")
		val local = ProjectData(
			authorName = "Author",
			dictionaryWords = setOf("local"),
			timelines = listOf(main, doomed.copy(name = "Renamed")),
		)
		datasource.save(StoredProjectData(local, lastSyncedHash = "stale-hash"))
		val server = ProjectData(
			authorName = "Author",
			dictionaryWords = setOf("server"),
			timelines = listOf(main),
			deletedTimelines = setOf(doomed.id),
		)
		coEvery { api.getProjectData(any(), any()) } returns
			Result.success(ProjectDataDto(server, "server-hash"))
		coEvery {
			api.uploadProjectData(any(), any(), local, "stale-hash")
		} returns Result.failure(
			ProjectDataConflictException(ProjectDataConflictDto(server, "server-hash"))
		)
		val merged = server.copy(dictionaryWords = setOf("local", "server"))
		coEvery {
			api.uploadProjectData(any(), any(), merged, "server-hash")
		} returns Result.success(ProjectDataDto(merged, "merged-hash"))

		val result = createOperation().run()

		assertTrue(isSuccess(result))
		assertEquals(synced(merged, "merged-hash"), repository.state.value)
		assertTrue(broker.conflicts.tryReceive().isFailure, "no conflict should reach the resolver")
	}

	private val themeHere = ProjectTheme(primary = "#112233", secondary = "#445566")
	private val themeThere = ProjectTheme(primary = "#AABBCC", secondary = "#DDEEFF")
	private val agreed = ProjectData(authorName = "Author", boards = listOf(BoardDef("00000000", "Agreed", at = 1)))
	private val boardHere = BoardDef("0a1b2c3d", "Here", at = 2)
	private val boardThere = BoardDef("1b2c3d4e", "There", at = 3)

	@Test
	fun `a board added here and a theme changed there merge without the broker`() = runTest {
		datasource.save(synced(agreed).copy(data = agreed.withBoard(boardHere)))
		val server = FakeServer(agreed.copy(theme = themeThere).withBoard(boardThere))

		assertSyncsWithoutBroker()

		val merged = agreed.copy(theme = themeThere).withBoard(boardHere).withBoard(boardThere)
		assertEquals(listOf(merged), server.uploads)
		assertEquals(synced(merged), datasource.load())
		assertNextSyncUploadsNothing(server)
	}

	@Test
	fun `a theme changed here and a board added there merge without the broker`() = runTest {
		datasource.save(synced(agreed).copy(data = agreed.copy(theme = themeHere)))
		val server = FakeServer(agreed.withBoard(boardThere))

		assertSyncsWithoutBroker()

		val merged = agreed.copy(theme = themeHere).withBoard(boardThere)
		assertEquals(merged, server.uploads.last())
		assertEquals(synced(merged), datasource.load())
		assertNextSyncUploadsNothing(server)
	}

	@Test
	fun `an app that just gained boards merges them with a theme changed here`() = runTest {
		val old = ProjectData(authorName = "Author")
		datasource.save(StoredProjectData(old.copy(theme = themeHere), lastSyncedHash = ProjectDataHasher.hash(old)))
		val server = FakeServer(old.withBoard(boardThere))

		assertSyncsWithoutBroker()

		assertEquals(old.copy(theme = themeHere).withBoard(boardThere), server.uploads.last())
	}

	@Test
	fun `boards missing on the server are uploaded again in the same sync`() = runTest {
		datasource.save(synced(agreed))
		val stripped = ProjectData(authorName = "Edited by an old app")
		val server = FakeServer(stripped)

		assertSyncsWithoutBroker()

		val restored = stripped.copy(boards = agreed.boards)
		coVerify(exactly = 1) {
			api.uploadProjectData(any(), any(), restored, originalHash = ProjectDataHasher.hash(stripped))
		}
		assertEquals(synced(restored), datasource.load())
		assertNextSyncUploadsNothing(server)
	}

	@Test
	fun `boards are kept but not uploaded when the server row has a field this build can't read`() = runTest {
		datasource.save(synced(agreed))
		val server = FakeServer(ProjectData(authorName = "Newer app"), hash = "hash-with-an-unknown-field")

		assertSyncsWithoutBroker()

		val kept = synced(ProjectData(authorName = "Newer app", boards = agreed.boards))
		assertEquals(kept, datasource.load())
		assertNextSyncUploadsNothing(server)
		assertEquals(kept, datasource.load())
		assertEquals(emptyList(), server.uploads)
	}

	@Test
	fun `a setting changed here still asks when the server row has a field this build can't read`() = runTest {
		datasource.save(synced(agreed).copy(data = agreed.copy(theme = themeHere)))
		FakeServer(agreed.withBoard(boardThere), hash = "hash-with-an-unknown-field")

		assertEquals(1, syncAnsweringConflicts { local, server -> local.withAutoMerged(server) }.size)
	}

	@Test
	fun `a real settings conflict keeps both sides' boards`() = runTest {
		datasource.save(synced(agreed).copy(data = agreed.copy(theme = themeHere).withBoard(boardHere)))
		val server = FakeServer(agreed.copy(theme = themeThere).withBoard(boardThere))

		val conflict = syncAnsweringConflicts { local, server -> server.withAutoMerged(local) }.single()

		assertEquals(themeHere, conflict.local.theme)
		assertEquals(themeThere, conflict.server.theme)
		val merged = agreed.copy(theme = themeThere).withBoard(boardHere).withBoard(boardThere)
		assertEquals(merged, server.uploads.last())
		assertEquals(synced(merged), datasource.load())
	}

	@Test
	fun `restored settings are still checked when both sides have boards`() = runTest {
		datasource.save(StoredProjectData(agreed.copy(theme = themeHere)))
		FakeServer(ProjectData(boards = listOf(boardThere)))

		assertEquals(1, syncAnsweringConflicts { local, server -> local.withAutoMerged(server) }.size)
	}

	@Test
	fun `a board added to default settings takes the server's theme when no settings hash was recorded`() = runTest {
		datasource.save(
			StoredProjectData(ProjectData(boards = listOf(boardHere)), lastSyncedHash = ProjectDataHasher.hash(ProjectData())),
		)
		assertTakesThemeAndUploadsBoard()
	}

	@Test
	fun `a board added before the first sync takes the server's theme`() = runTest {
		datasource.save(StoredProjectData(ProjectData(boards = listOf(boardHere))))
		assertTakesThemeAndUploadsBoard()
	}

	private suspend fun assertTakesThemeAndUploadsBoard() {
		val server = FakeServer(ProjectData(theme = themeThere))

		assertSyncsWithoutBroker()

		val merged = ProjectData(theme = themeThere, boards = listOf(boardHere))
		assertEquals(listOf(merged), server.uploads)
		assertEquals(synced(merged), datasource.load())
	}

	@Test
	fun `a board deleted there disappears here`() = runTest {
		datasource.save(synced(agreed))
		val deleted = agreed.boards.single().copy(name = null, at = 9)
		val server = FakeServer(agreed.copy(boards = listOf(deleted)))

		assertSyncsWithoutBroker()

		assertEquals(listOf(deleted), datasource.load().data.boards)
		assertEquals(emptyList(), server.uploads)
	}

	@Test
	fun `settings changed on the server while boards upload fail this sync and are taken by the next`() = runTest {
		val stored = synced(agreed).copy(data = agreed.withBoard(boardHere))
		datasource.save(stored)
		val server = FakeServer(agreed.withBoard(boardThere))
		server.beforeUpload = { server.replace(agreed.copy(theme = themeThere).withBoard(boardThere)) }

		assertTrue(isFailure(createOperation().run()))

		assertEquals(stored, datasource.load())
		assertEquals(emptyList(), server.uploads)
		assertTrue(broker.conflicts.tryReceive().isFailure, "no conflict should reach the resolver")

		assertSyncsWithoutBroker()

		val merged = agreed.copy(theme = themeThere).withBoard(boardHere).withBoard(boardThere)
		assertEquals(synced(merged), datasource.load())
		assertEquals(merged, server.uploads.last())
	}

	@Test
	fun `a board deleted while boards upload is sent by the next sync`() = runTest {
		datasource.save(synced(agreed).copy(data = agreed.withBoard(boardHere)))
		val server = FakeServer(agreed)
		val deleted = boardHere.copy(name = null, at = 9)
		server.beforeUpload = { repository.updateData { it.copy(boards = agreed.boards + deleted) } }

		assertSyncsWithoutBroker()
		assertEquals(agreed.boards + deleted, datasource.load().data.boards)

		assertSyncsWithoutBroker()
		assertEquals(agreed.boards + deleted, server.uploads.last().boards)
		assertNextSyncUploadsNothing(server)
	}

	@Test
	fun `a setting upload never drops boards the server has and this file lost`() = runTest {
		// An older app that opened these files kept the synced hash and dropped the boards.
		datasource.save(
			StoredProjectData(ProjectData(theme = themeHere), lastSyncedHash = ProjectDataHasher.hash(agreed)),
		)
		val server = FakeServer(agreed)

		assertSyncsWithoutBroker()

		assertEquals(agreed.boards, server.uploads.single().boards)
		assertEquals(agreed.boards, datasource.load().data.boards)
	}

	/** Holds one project data row and checks the baseline of an upload, as the real server does. */
	private inner class FakeServer(data: ProjectData, hash: String = ProjectDataHasher.hash(data)) {
		private var row = ProjectDataDto(data, hash)

		/** Every accepted upload. */
		val uploads = mutableListOf<ProjectData>()

		/** Runs once, as the next upload arrives. */
		var beforeUpload: suspend () -> Unit = {}

		init {
			coEvery { api.getProjectData(any(), any()) } answers { Result.success(row) }
			coEvery { api.uploadProjectData(any(), any(), any(), any()) } coAnswers {
				beforeUpload.also { beforeUpload = {} }()
				if (arg<String?>(3) == row.hash) {
					uploads += arg<ProjectData>(2)
					replace(arg(2))
					Result.success(row)
				} else {
					Result.failure(ProjectDataConflictException(ProjectDataConflictDto(row.data, row.hash)))
				}
			}
		}

		fun replace(data: ProjectData) {
			row = ProjectDataDto(data, ProjectDataHasher.hash(data))
		}
	}

	private suspend fun assertSyncsWithoutBroker() = coroutineScope {
		// Fails the sync instead of leaving it waiting for an answer.
		val watcher = launch {
			broker.conflicts.receive()
			broker.abort()
		}
		assertTrue(isSuccess(createOperation().run()))
		watcher.cancel()
	}

	private suspend fun assertNextSyncUploadsNothing(server: FakeServer) {
		val before = server.uploads.size
		assertSyncsWithoutBroker()
		assertEquals(before, server.uploads.size, "the next sync uploaded again")
	}

	private suspend fun syncAnsweringConflicts(
		answer: (local: ProjectData, server: ProjectData) -> ProjectData,
	): List<ProjectDataConflict> = coroutineScope {
		val seen = mutableListOf<ProjectDataConflict>()
		val watcher = launch {
			for (conflict in broker.conflicts) {
				seen += conflict
				broker.resolve(answer(conflict.local, conflict.server))
			}
		}
		assertTrue(isSuccess(createOperation().run()))
		watcher.cancel()
		seen
	}

	private fun ProjectData.withBoard(board: BoardDef) = copy(boards = boards + board)

	/** [data] as a sync stores it. */
	private fun synced(data: ProjectData, hash: String = ProjectDataHasher.hash(data)) =
		StoredProjectData(data, hash, ProjectDataHasher.hash(data.copy(boards = emptyList())))
}
