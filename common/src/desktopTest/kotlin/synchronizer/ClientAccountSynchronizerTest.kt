package synchronizer

import com.darkrockstudios.apps.hammer.base.GroupId
import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.base.http.*
import com.darkrockstudios.apps.hammer.common.data.CResult
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettings
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.globalsettings.ServerSettings
import com.darkrockstudios.apps.hammer.common.data.migrator.DataMigrator
import com.darkrockstudios.apps.hammer.common.data.projectbackup.RestoredBoards
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectInUseException
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectOwner
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectRenameFailed
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectTree
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData
import com.darkrockstudios.apps.hammer.base.http.synchronizer.ProjectContentHasher
import com.darkrockstudios.apps.hammer.base.http.writeToml
import com.darkrockstudios.apps.hammer.base.http.synchronizer.ProjectDataHasher
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataDatasource
import com.darkrockstudios.apps.hammer.common.data.projectdata.StoredProjectData
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.AccountSessionLock
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.AccountSyncDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.ClientAccountSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.ProjectAttributeSyncPhase
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.groups.GroupSyncPhase
import com.darkrockstudios.apps.hammer.common.data.sync.ideassync.ClientIdeasSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.EntityOriginalState
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectCreateResolver
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectBaseline
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectSynchronizationData
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectsSynchronizationData
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.RenamedProject
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournalDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.markProjectRestored
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.common.server.HttpFailureException
import com.darkrockstudios.apps.hammer.common.server.ServerProjectsApi
import com.darkrockstudios.apps.hammer.common.util.NetworkConnectivity
import com.darkrockstudios.apps.hammer.common.util.StrRes
import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.sync_log_account_project_adopt_conflict
import com.darkrockstudios.apps.hammer.sync_log_account_project_adopt_folder
import com.darkrockstudios.apps.hammer.sync_log_account_project_create_local_failure
import com.darkrockstudios.apps.hammer.sync_log_account_project_create_server_failure
import com.darkrockstudios.apps.hammer.sync_log_account_project_create_client_name_excluded
import com.darkrockstudios.apps.hammer.sync_log_account_project_create_shared_name_taken
import com.darkrockstudios.apps.hammer.sync_log_account_project_create_server_success
import com.darkrockstudios.apps.hammer.sync_log_account_project_delete_kept_excluded
import com.darkrockstudios.apps.hammer.sync_log_account_project_delete_reminted
import com.darkrockstudios.apps.hammer.sync_log_account_project_deleted_elsewhere
import com.darkrockstudios.apps.hammer.sync_log_account_project_id_reminted
import com.darkrockstudios.apps.hammer.sync_log_account_project_renamed_name_taken
import com.darkrockstudios.apps.hammer.sync_log_account_project_in_use
import com.darkrockstudios.apps.hammer.sync_log_account_project_name_awaits_delete
import com.darkrockstudios.apps.hammer.sync_log_account_project_parked
import com.darkrockstudios.apps.hammer.sync_log_account_project_resumed
import com.darkrockstudios.apps.hammer.sync_log_account_project_rename_client_from_server_failure
import org.jetbrains.compose.resources.StringResource
import io.ktor.http.*
import io.mockk.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import net.peanuuutz.tomlkt.Toml
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testProjectId
import utils.BaseTest
import utils.Gate
import utils.HookedFileSystem
import utils.RecordingStrRes
import utils.ThreadedCall
import utils.projectsDirectoryOf
import utils.TestStrRes
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class ClientAccountSynchronizerTest : BaseTest() {

	private lateinit var ffs: FakeFileSystem
	private lateinit var json: Json
	private lateinit var globalSettingsStore: GlobalSettingsStore
	private lateinit var projectsRepository: ProjectsRepository
	private lateinit var serverProjectsApi: ServerProjectsApi
	private lateinit var ideasSynchronizer: ClientIdeasSynchronizer
	private lateinit var networkConnectivity: NetworkConnectivity
	private lateinit var dataMigrator: DataMigrator

	private val projectsDirPath = "/projects".toPath()
	private val syncFilePath = projectsDirPath / "sync.json"

	private fun emptySyncData() = ProjectsSynchronizationData(
		deletedProjects = emptySet(),
		projectsToDelete = emptySet(),
		projectsToRename = emptySet(),
	)

	private fun writeSyncData(data: ProjectsSynchronizationData) {
		ffs.write(syncFilePath) { writeUtf8(json.encodeToString(data)) }
	}

	private fun readSyncData(): ProjectsSynchronizationData =
		json.decodeFromString(ffs.read(syncFilePath) { readUtf8() })

	/** The local projects, all at the top level. */
	private fun stubLocalProjects(projects: List<ProjectDef>) {
		every { projectsRepository.getProjectTree(any()) } returns
			ProjectTree(emptyList(), projects, projects.associate { it.id to null })
	}

	private fun emptyServerResponse(syncId: String = "sync-1") = BeginProjectsSyncResponse(
		syncId = syncId,
		projects = emptySet(),
		deletedProjects = emptySet(),
	)

	private fun projectDef(name: String, id: ProjectId = testProjectId(name)) =
		ProjectDef(id = id, name = name, path = HPath("$projectsDirPath/$name", name, true))

	private fun serverSettings(userId: Long) = ServerSettings(
		ssl = false,
		url = "example.com",
		email = "test@example.com",
		userId = userId,
		bearerToken = null,
		refreshToken = null,
	)

	private fun conflict(errorCode: String) = HttpFailureException(
		statusCode = HttpStatusCode.Conflict,
		error = HttpResponseError(error = "Conflict", displayMessage = "nope", errorCode = errorCode),
	)

	private fun unauthorizedException() = HttpFailureException(
		statusCode = HttpStatusCode.Unauthorized,
		error = HttpResponseError(error = "Unauthorized", displayMessage = "nope"),
	)

	private fun accountSyncDatasource() = AccountSyncDatasource(ffs, json, projectsDirectoryOf(globalSettingsStore))

	private fun createSynchronizer(
		strRes: StrRes = TestStrRes(),
		sessionLock: AccountSessionLock = AccountSessionLock(),
		fileSystem: FileSystem = ffs,
	) = ClientAccountSynchronizer(
		fileSystem = fileSystem,
		globalSettingsStore = globalSettingsStore,
		projectsRepository = projectsRepository,
		serverProjectsApi = serverProjectsApi,
		accountSyncDatasource = accountSyncDatasource(),
		groupSyncPhase = GroupSyncPhase(projectsRepository, serverProjectsApi, strRes),
		projectAttributeSyncPhase = ProjectAttributeSyncPhase(projectsRepository, serverProjectsApi, strRes),
		projectCreateResolver = ProjectCreateResolver(serverProjectsApi, projectsRepository, accountSyncDatasource(), sessionLock),
		sessionLock = sessionLock,
		ideasSynchronizer = ideasSynchronizer,
		dataMigrator = dataMigrator,
		networkConnectivity = networkConnectivity,
		json = json,
		toml = Toml,
		strRes = strRes,
	)

	@BeforeEach
	override fun setup() {
		super.setup()
		setupKoin()
		ffs = FakeFileSystem()
		ffs.createDirectories(projectsDirPath)
		json = createJsonSerializer()

		globalSettingsStore = mockk(relaxed = true)
		projectsRepository = mockk(relaxed = true)
		every { projectsRepository.isSyncEnabled(any()) } returns true
		every { projectsRepository.isUpgraded(any()) } returns true
		every { projectsRepository.getOwner(any()) } returns null
		serverProjectsApi = mockk()
		ideasSynchronizer = mockk()
		coEvery { ideasSynchronizer.syncIdeas(any(), any(), any(), any()) } returns true
		networkConnectivity = mockk()
		dataMigrator = mockk(relaxed = true)

		every { globalSettingsStore.globalSettings } returns GlobalSettings(projectsDirectory = "/projects")
		every { globalSettingsStore.serverSettings } returns serverSettings(userId = 1)
		every { projectsRepository.getProjectsDirectory() } returns HPath("/projects", "projects", true)
		every { projectsRepository.getProjectDirectory(any()) } answers {
			HPath("$projectsDirPath/${firstArg<String>()}", firstArg(), true)
		}
		every { projectsRepository.getProjectTree(any()) } returns ProjectTree.EMPTY
		every { projectsRepository.findProject(any<ProjectId>()) } returns null
		coEvery { projectsRepository.adoptUnmarkedDirectory(any(), any(), any()) } returns null

		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(emptyServerResponse())
		coEvery { serverProjectsApi.endProjectsSync(any()) } returns Result.success("ok")
		coEvery { networkConnectivity.hasActiveConnection() } returns true
	}

	private fun cleanProjectSyncData(hash: String?, algoVersion: Int = ProjectContentHasher.ALGO_VERSION) =
		ProjectSynchronizationData(
			lastId = 0,
			newIds = emptyList(),
			lastSync = Instant.DISTANT_PAST,
			dirty = emptyList(),
			deletedIds = emptySet(),
			cachedProjectHash = hash,
			cachedBagHash = hash?.let { "bag-hash" },
			hashAlgoVersion = algoVersion,
		)

	private fun writeProjectSyncData(projectDef: ProjectDef, data: ProjectSynchronizationData) {
		val path = projectDef.path.toOkioPath() / "sync.json"
		path.parent?.let { ffs.createDirectories(it) }
		ffs.write(path) { writeUtf8(json.encodeToString(data)) }
	}

	private fun writeProjectData(projectDef: ProjectDef, data: StoredProjectData) {
		val path = projectDef.path.toOkioPath() / ProjectDataDatasource.FILENAME
		path.parent?.let { ffs.createDirectories(it) }
		ffs.writeToml(path, Toml, data)
	}

	@Test
	fun `a project opening its own session waits for a running account sync's session to end`() = runTest {
		val sessionLock = AccountSessionLock()
		var begins = 0
		coEvery { serverProjectsApi.beginProjectsSync() } coAnswers {
			begins++
			if (begins == 1) Result.success(emptyServerResponse()) else Result.failure(conflict("busy"))
		}
		val accountSessionEnding = CompletableDeferred<Unit>()
		val releaseAccountSession = CompletableDeferred<Unit>()
		coEvery { serverProjectsApi.endProjectsSync(any()) } coAnswers {
			accountSessionEnding.complete(Unit)
			releaseAccountSession.await()
			Result.success("ok")
		}
		val resolver = ProjectCreateResolver(serverProjectsApi, projectsRepository, accountSyncDatasource(), sessionLock)

		val accountSync = launch { createSynchronizer(sessionLock = sessionLock).syncProjects({}, {}) }
		accountSessionEnding.await()
		val projectCreate = launch { resolver.createInOwnSession(projectDef("Draft")) }
		testScheduler.runCurrent()
		val beginsWhileAccountSessionOpen = begins
		releaseAccountSession.complete(Unit)
		accountSync.join()
		projectCreate.join()

		assertEquals(1, beginsWhileAccountSessionOpen)
		assertEquals(2, begins)
	}

	@Test
	fun `probe sends a clean project's cached hashes and returns the server's unchanged set`() = runTest {
		val projectId = ProjectId("uuid-alpha")
		val def = projectDef("Alpha", projectId)
		writeProjectSyncData(def, cleanProjectSyncData(hash = "alpha-hash"))

		val captured = slot<List<ProjectHashItem>>()
		coEvery { serverProjectsApi.probeProjectChanges(capture(captured)) } returns
			Result.success(ProjectsSyncProbeResponse(unchangedProjects = setOf(projectId)))

		val result = createSynchronizer()
			.probeUnchangedProjects(listOf(def))

		assertEquals(setOf(projectId), result)
		assertEquals(listOf(ProjectHashItem(projectId, "alpha-hash", "bag-hash")), captured.captured)
	}

	@Test
	fun `probe skips a project with pending journal work and never calls the server`() = runTest {
		val projectId = ProjectId("uuid-beta")
		val def = projectDef("Beta", projectId)
		writeProjectSyncData(
			def,
			cleanProjectSyncData(hash = "beta-hash").copy(dirty = listOf(EntityOriginalState(1, "old"))),
		)

		val result = createSynchronizer()
			.probeUnchangedProjects(listOf(def))

		assertTrue(result.isEmpty())
		coVerify(exactly = 0) { serverProjectsApi.probeProjectChanges(any()) }
	}

	@Test
	fun `a project with a cached hash but no cached bag hash is not probed`() = runTest {
		val def = projectDef("Eta", ProjectId("uuid-eta"))
		writeProjectSyncData(def, cleanProjectSyncData(hash = "eta-hash").copy(cachedBagHash = null))

		val result = createSynchronizer().probeUnchangedProjects(listOf(def))

		assertTrue(result.isEmpty())
		coVerify(exactly = 0) { serverProjectsApi.probeProjectChanges(any()) }
	}

	@Test
	fun `a project with a pending bag change is not probed`() = runTest {
		val def = projectDef("Kappa", ProjectId("uuid-kappa"))
		writeProjectSyncData(
			def,
			cleanProjectSyncData(hash = "kappa-hash").copy(bagChangedAt = Instant.fromEpochSeconds(1)),
		)

		val result = createSynchronizer().probeUnchangedProjects(listOf(def))

		assertTrue(result.isEmpty())
		coVerify(exactly = 0) { serverProjectsApi.probeProjectChanges(any()) }
	}

	@Test
	fun `a project with restored boards waiting for a full sync is not probed`() = runTest {
		val def = projectDef("Lambda", ProjectId("uuid-lambda"))
		writeProjectSyncData(
			def,
			cleanProjectSyncData(hash = "lambda-hash").copy(restoredBoards = RestoredBoards(at = 1, boardIds = setOf("a"))),
		)

		val result = createSynchronizer().probeUnchangedProjects(listOf(def))

		assertTrue(result.isEmpty())
		coVerify(exactly = 0) { serverProjectsApi.probeProjectChanges(any()) }
	}

	@Test
	fun `probe ignores a cache written under an older algorithm version`() = runTest {
		val projectId = ProjectId("uuid-gamma")
		val def = projectDef("Gamma", projectId)
		writeProjectSyncData(
			def,
			cleanProjectSyncData(hash = "gamma-hash", algoVersion = ProjectContentHasher.ALGO_VERSION - 1),
		)

		val result = createSynchronizer()
			.probeUnchangedProjects(listOf(def))

		assertTrue(result.isEmpty())
		coVerify(exactly = 0) { serverProjectsApi.probeProjectChanges(any()) }
	}

	@Test
	fun `probe ignores a project with no cached hash`() = runTest {
		val projectId = ProjectId("uuid-delta")
		val def = projectDef("Delta", projectId)
		writeProjectSyncData(def, cleanProjectSyncData(hash = null))

		val result = createSynchronizer()
			.probeUnchangedProjects(listOf(def))

		assertTrue(result.isEmpty())
		coVerify(exactly = 0) { serverProjectsApi.probeProjectChanges(any()) }
	}

	@Test
	fun `probe does not skip a project restored from a backup`() = runTest {
		val projectId = ProjectId("uuid-theta")
		val def = projectDef("Theta", projectId)
		// The backup's journal was clean and cached a hash that may still match the server.
		writeProjectSyncData(def, cleanProjectSyncData(hash = "theta-hash"))

		markProjectRestored(def, ffs, json, serverKnowsProject = true)

		val result = createSynchronizer()
			.probeUnchangedProjects(listOf(def))

		assertTrue(result.isEmpty(), "the restored project must get a full sync to be conflict-checked")
		coVerify(exactly = 0) { serverProjectsApi.probeProjectChanges(any()) }
	}

	@Test
	fun `probe does not skip a restored project that a lite sync re-cached`() = runTest {
		val projectId = ProjectId("uuid-iota")
		val def = projectDef("Iota", projectId)
		writeProjectSyncData(def, cleanProjectSyncData(hash = "iota-hash").copy(verifyAllEntities = true))

		val result = createSynchronizer()
			.probeUnchangedProjects(listOf(def))

		assertTrue(result.isEmpty())
		coVerify(exactly = 0) { serverProjectsApi.probeProjectChanges(any()) }
	}

	@Test
	fun `A journal save waits for the probe's read of that journal`() {
		val projectId = ProjectId("uuid-zeta")
		val def = projectDef("Zeta", projectId)
		val stored = cleanProjectSyncData(hash = "zeta-hash")
		val saved = stored.copy(cachedProjectHash = null, cachedBagHash = null)
		writeProjectSyncData(def, stored)
		coEvery { serverProjectsApi.probeProjectChanges(any()) } returns
			Result.success(ProjectsSyncProbeResponse(unchangedProjects = setOf(projectId)))
		// ffs keeps its default of refusing to move a file that is open, as Windows does.
		val fs = HookedFileSystem(ffs, def.path.toOkioPath() / "sync.json")
		val readHeld = Gate()
		fs.whileReading = readHeld.hook
		val probing = ThreadedCall { runBlocking { createSynchronizer(fileSystem = fs).probeUnchangedProjects(listOf(def)) } }
		readHeld.awaitEntered()

		val saving = ThreadedCall { SyncJournalDatasource(def, fs, json).saveSyncData(saved) }
		saving.awaitFinishedOrParked()
		readHeld.release()
		val unchanged = probing.result()
		saving.result()

		assertEquals(setOf(projectId), unchanged)
		assertEquals(saved, json.decodeFromString<ProjectSynchronizationData>(ffs.read(def.path.toOkioPath() / "sync.json") { readUtf8() }))
	}

	@Test
	fun `probe failure falls back to syncing everything`() = runTest {
		val projectId = ProjectId("uuid-epsilon")
		val def = projectDef("Epsilon", projectId)
		writeProjectSyncData(def, cleanProjectSyncData(hash = "epsilon-hash"))

		coEvery { serverProjectsApi.probeProjectChanges(any()) } returns
			Result.failure(unauthorizedException())

		val result = createSynchronizer()
			.probeUnchangedProjects(listOf(def))

		assertTrue(result.isEmpty())
	}

	@Test
	fun `probe skips a project whose project-data changed but entity journal is clean`() = runTest {
		val projectId = ProjectId("uuid-zeta")
		val def = projectDef("Zeta", projectId)
		// Clean entity journal + a cached hash, but project-data diverges from its last-synced hash.
		writeProjectSyncData(def, cleanProjectSyncData(hash = "zeta-hash"))
		writeProjectData(
			def,
			StoredProjectData(
				data = ProjectData(authorName = "Edited"),
				lastSyncedHash = ProjectDataHasher.hash(ProjectData()),
			),
		)

		val result = createSynchronizer()
			.probeUnchangedProjects(listOf(def))

		assertTrue(result.isEmpty(), "a project-data-only edit must not be probe-skipped")
		coVerify(exactly = 0) { serverProjectsApi.probeProjectChanges(any()) }
	}

	@Test
	fun `probe treats an unreadable journal as ineligible without throwing`() = runTest {
		val projectId = ProjectId("uuid-eta")
		val def = projectDef("Eta", projectId)
		val path = def.path.toOkioPath() / "sync.json"
		path.parent?.let { ffs.createDirectories(it) }
		ffs.write(path) { writeUtf8("}{ not valid json") }

		val result = createSynchronizer()
			.probeUnchangedProjects(listOf(def))

		assertTrue(result.isEmpty())
		coVerify(exactly = 0) { serverProjectsApi.probeProjectChanges(any()) }
	}

	@Test
	fun `shouldAutoSync true when enabled and connected`() = runTest {
		every { globalSettingsStore.globalSettings } returns
			GlobalSettings(projectsDirectory = "/projects", automaticSyncing = true)
		coEvery { networkConnectivity.hasActiveConnection() } returns true
		assertTrue(createSynchronizer().shouldAutoSync())
	}

	@Test
	fun `shouldAutoSync false when automatic syncing disabled`() = runTest {
		every { globalSettingsStore.globalSettings } returns
			GlobalSettings(projectsDirectory = "/projects", automaticSyncing = false)
		assertFalse(createSynchronizer().shouldAutoSync())
	}

	@Test
	fun `shouldAutoSync false when there is no active connection`() = runTest {
		every { globalSettingsStore.globalSettings } returns
			GlobalSettings(projectsDirectory = "/projects", automaticSyncing = true)
		coEvery { networkConnectivity.hasActiveConnection() } returns false
		assertFalse(createSynchronizer().shouldAutoSync())
	}

	@Test
	fun `deleteSyncData removes the account sync file`() = runTest {
		writeSyncData(emptySyncData().copy(projectsToDelete = setOf(ProjectId.randomUUID())))

		createSynchronizer().deleteSyncData()

		assertFalse(ffs.exists(syncFilePath))
	}

	@Test
	fun `deleteProject queues deletion and clears a pending rename`() = runTest {
		val id = ProjectId.randomUUID()
		val def = projectDef("MyNovel", id)
		writeSyncData(emptySyncData().copy(projectsToRename = setOf(RenamedProject(id, "Renamed"))))

		createSynchronizer().deleteProject(def)

		val result = readSyncData()
		assertEquals(setOf(id), result.projectsToDelete)
		assertTrue(result.projectsToRename.isEmpty())
	}

	@Test
	fun `loadSyncData preserves deletion ids across a load and save cycle`() = runTest {
		val validId = ProjectId.randomUUID()
		writeSyncData(
			emptySyncData().copy(
				projectsToDelete = setOf(validId),
				deletedProjects = setOf(validId),
			)
		)

		// Any mutation forces a load+save cycle.
		createSynchronizer().deleteProject(projectDef("AnyProject", ProjectId.randomUUID()))

		val result = readSyncData()
		assertTrue(validId in result.projectsToDelete)
		assertEquals(setOf(validId), result.deletedProjects)
	}

	@Test
	fun `syncProjects with no changes ends the sync and reports success`() = runTest {
		writeSyncData(emptySyncData())
		stubLocalProjects(emptyList())

		var unauthorized = false
		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = { unauthorized = true })

		assertTrue(result)
		assertFalse(unauthorized)
		coVerify { serverProjectsApi.endProjectsSync("sync-1") }
	}

	@Test
	fun `syncProjects returns false and does not flag auth when begin sync fails generically`() = runTest {
		writeSyncData(emptySyncData())
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.failure(RuntimeException("boom"))

		var unauthorized = false
		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = { unauthorized = true })

		assertFalse(result)
		assertFalse(unauthorized)
		coVerify(exactly = 0) { serverProjectsApi.endProjectsSync(any()) }
	}

	@Test
	fun `syncProjects calls onUnauthorized when begin sync fails with auth error`() = runTest {
		writeSyncData(emptySyncData())
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.failure(unauthorizedException())

		var unauthorized = false
		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = { unauthorized = true })

		assertFalse(result)
		assertTrue(unauthorized)
	}

	@Test
	fun `syncProjects creates a local-only project on the server under its own id`() = runTest {
		writeSyncData(emptySyncData())
		val localId = ProjectId.randomUUID()
		val def = projectDef("LocalNovel", localId)

		stubLocalProjects(listOf(def))
		coEvery { serverProjectsApi.createProject("LocalNovel", localId, "sync-1") } returns
			Result.success(CreateProjectResponse(localId, alreadyExisted = false))

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify { serverProjectsApi.createProject("LocalNovel", localId, "sync-1") }
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
	}

	@Test
	fun `syncProjects adopts the id the server answers a create with`() = runTest {
		writeSyncData(emptySyncData())
		val localId = ProjectId.randomUUID()
		val serverId = ProjectId.randomUUID()
		val def = projectDef("LocalNovel", localId)

		// A server older than name refusal answers a same-named project with its id.
		stubLocalProjects(listOf(def))
		coEvery { serverProjectsApi.createProject("LocalNovel", localId, "sync-1") } returns
			Result.success(CreateProjectResponse(serverId, alreadyExisted = true))

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify { projectsRepository.setProjectId(def, serverId) }
	}

	@Test
	fun `syncProjects does not adopt a server id another local project holds`() = runTest {
		writeSyncData(emptySyncData())
		val localId = ProjectId.randomUUID()
		val renamedId = ProjectId.randomUUID()
		val def = projectDef("Foo", localId)
		val renamed = projectDef("Bar", renamedId)

		// "Bar" was renamed from "Foo" here, but the server still has it as "Foo", so it answers the
		// new "Foo" with Bar's id.
		stubLocalProjects(listOf(def))
		every { projectsRepository.findProject(renamedId) } returns renamed
		coEvery { serverProjectsApi.createProject("Foo", localId, "sync-1") } returns
			Result.success(CreateProjectResponse(renamedId, alreadyExisted = true))

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
		val logged = strRes.calls.single { it.first == Res.string.sync_log_account_project_adopt_conflict }
		assertEquals(listOf<Any>("Foo", "Bar"), logged.second)
		val resources = strRes.calls.map { it.first }
		assertFalse(resources.contains(Res.string.sync_log_account_project_create_server_success))
	}

	@Test
	fun `syncProjects renames a project aside when the server already has its name`() = runTest {
		writeSyncData(emptySyncData())
		val localId = ProjectId.randomUUID()
		val def = projectDef("Foo", localId)
		val renamed = projectDef("Foo (2)", localId)

		// A synced project here was renamed to "Foo" elsewhere and still has its old name on this device.
		stubLocalProjects(listOf(def))
		coEvery { serverProjectsApi.createProject("Foo", localId, "sync-1") } returns
			Result.failure(conflict(ApiErrorCode.PROJECT_NAME_TAKEN))
		every { projectsRepository.renameProject(def, "Foo (2)", limitEncodedBytes = false) } returns
			CResult.success(renamed)
		coEvery { serverProjectsApi.createProject("Foo (2)", localId, "sync-1") } returns
			Result.success(CreateProjectResponse(localId, alreadyExisted = false))

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify { serverProjectsApi.createProject("Foo (2)", localId, "sync-1") }
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
		val logged = strRes.calls.single { it.first == Res.string.sync_log_account_project_renamed_name_taken }
		assertEquals(listOf<Any>("Foo", "Foo (2)"), logged.second)
		assertEquals(ProjectBaseline("Foo (2)", null), readSyncData().projectBaselines[localId])
	}

	@Test
	fun `syncProjects renames aside past names taken locally or on the server`() = runTest {
		writeSyncData(emptySyncData())
		val localId = ProjectId.randomUUID()
		val def = projectDef("Foo", localId)
		val third = projectDef("Foo (3)", localId)
		val fourth = projectDef("Foo (4)", localId)

		stubLocalProjects(listOf(def))
		coEvery { serverProjectsApi.createProject("Foo", localId, "sync-1") } returns
			Result.failure(conflict(ApiErrorCode.PROJECT_NAME_TAKEN))
		every { projectsRepository.renameProject(def, "Foo (2)", limitEncodedBytes = false) } returns
			CResult.failure(ProjectRenameFailed(ProjectRenameFailed.Reason.AlreadyExists))
		every { projectsRepository.renameProject(def, "Foo (3)", limitEncodedBytes = false) } returns
			CResult.success(third)
		coEvery { serverProjectsApi.createProject("Foo (3)", localId, "sync-1") } returns
			Result.failure(conflict(ApiErrorCode.PROJECT_NAME_TAKEN))
		every { projectsRepository.renameProject(third, "Foo (4)", limitEncodedBytes = false) } returns
			CResult.success(fourth)
		coEvery { serverProjectsApi.createProject("Foo (4)", localId, "sync-1") } returns
			Result.success(CreateProjectResponse(localId, alreadyExisted = false))

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		val logged = strRes.calls.filter { it.first == Res.string.sync_log_account_project_renamed_name_taken }
		assertEquals(listOf<List<Any>>(listOf("Foo", "Foo (3)"), listOf("Foo (3)", "Foo (4)")), logged.map { it.second })
		assertTrue(strRes.calls.any { it.first == Res.string.sync_log_account_project_create_server_success })
	}

	@Test
	fun `syncProjects logs a rename aside even when the retried create fails`() = runTest {
		writeSyncData(emptySyncData())
		val localId = ProjectId.randomUUID()
		val def = projectDef("Foo", localId)

		stubLocalProjects(listOf(def))
		coEvery { serverProjectsApi.createProject("Foo", localId, "sync-1") } returns
			Result.failure(conflict(ApiErrorCode.PROJECT_NAME_TAKEN))
		every { projectsRepository.renameProject(def, "Foo (2)", limitEncodedBytes = false) } returns
			CResult.success(projectDef("Foo (2)", localId))
		coEvery { serverProjectsApi.createProject("Foo (2)", localId, "sync-1") } returns
			Result.failure(IllegalStateException("server down"))

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		val logged = strRes.calls.single { it.first == Res.string.sync_log_account_project_renamed_name_taken }
		assertEquals(listOf<Any>("Foo", "Foo (2)"), logged.second)
		assertTrue(strRes.calls.any { it.first == Res.string.sync_log_account_project_create_server_failure })
	}

	@Test
	fun `syncProjects leaves a project it cannot rename aside for a later sync`() = runTest {
		writeSyncData(emptySyncData())
		val localId = ProjectId.randomUUID()
		val def = projectDef("Foo", localId)

		stubLocalProjects(listOf(def))
		coEvery { serverProjectsApi.createProject("Foo", localId, "sync-1") } returns
			Result.failure(conflict(ApiErrorCode.PROJECT_NAME_TAKEN))
		every { projectsRepository.renameProject(def, "Foo (2)", limitEncodedBytes = false) } returns
			CResult.failure(ProjectRenameFailed(ProjectRenameFailed.Reason.MoveFailed))

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify(exactly = 1) { serverProjectsApi.createProject(any(), any(), any()) }
		assertTrue(strRes.calls.any { it.first == Res.string.sync_log_account_project_create_server_failure })
		assertTrue(strRes.calls.none { it.first == Res.string.sync_log_account_project_renamed_name_taken })
		assertNull(readSyncData().projectBaselines[localId])
	}

	@Test
	fun `syncProjects waits for a name whose rename away failed to reach the server`() = runTest {
		val renamedId = ProjectId.randomUUID()
		val newId = ProjectId.randomUUID()
		writeSyncData(emptySyncData().copy(projectBaselines = mapOf(renamedId to ProjectBaseline("Foo"))))
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("Foo", renamedId)))
		)
		stubLocalProjects(listOf(projectDef("Bar", renamedId), projectDef("foo", newId)))
		coEvery { serverProjectsApi.renameProject(renamedId, "sync-1", "Bar") } returns
			Result.failure(conflict(ApiErrorCode.PROJECT_SYNC_IN_PROGRESS))
		coEvery { serverProjectsApi.createProject("foo", newId, "sync-1") } returns
			Result.failure(conflict(ApiErrorCode.PROJECT_NAME_TAKEN))

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		verify(exactly = 0) { projectsRepository.renameProject(any(), any(), any()) }
		val logged = strRes.calls.single { it.first == Res.string.sync_log_account_project_adopt_conflict }
		assertEquals(listOf<Any>("foo", "Bar"), logged.second)
		assertNull(readSyncData().projectBaselines[newId])
	}

	@Test
	fun `syncProjects creates under a name freed by a rename even when that project's move failed`() = runTest {
		val renamedId = ProjectId.randomUUID()
		val newId = ProjectId.randomUUID()
		val groupId = GroupId.randomUUID()
		writeSyncData(emptySyncData().copy(projectBaselines = mapOf(renamedId to ProjectBaseline("Foo", groupId))))
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("Foo", renamedId, groupId)))
		)
		stubLocalProjects(listOf(projectDef("Bar", renamedId), projectDef("Foo", newId)))
		coEvery { serverProjectsApi.renameProject(renamedId, "sync-1", "Bar") } returns Result.success("ok")
		coEvery { serverProjectsApi.moveProject(renamedId, null, "sync-1") } returns
			Result.failure(conflict(ApiErrorCode.PROJECT_SYNC_IN_PROGRESS))
		coEvery { serverProjectsApi.createProject("Foo", newId, "sync-1") } returns
			Result.success(CreateProjectResponse(newId, alreadyExisted = false))

		createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertEquals(ProjectBaseline("Foo"), readSyncData().projectBaselines[newId])
	}

	@Test
	fun `syncProjects waits for the name of a project whose delete failed to reach the server`() = runTest {
		val deletedId = ProjectId.randomUUID()
		val newId = ProjectId.randomUUID()
		writeSyncData(emptySyncData().copy(projectsToDelete = setOf(deletedId)))
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("Foo", deletedId)))
		)
		stubLocalProjects(listOf(projectDef("Foo", newId)))
		coEvery { serverProjectsApi.deleteProject(deletedId, "sync-1") } returns
			Result.failure(conflict(ApiErrorCode.PROJECT_SYNC_IN_PROGRESS))
		coEvery { serverProjectsApi.createProject("Foo", newId, "sync-1") } returns
			Result.failure(conflict(ApiErrorCode.PROJECT_NAME_TAKEN))

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		verify(exactly = 0) { projectsRepository.renameProject(any(), any(), any()) }
		val logged = strRes.calls.single { it.first == Res.string.sync_log_account_project_name_awaits_delete }
		assertEquals(listOf<Any>("Foo"), logged.second)
		assertNull(readSyncData().projectBaselines[newId])
	}

	@Test
	fun `syncProjects re-mints an id another account holds and retries once`() = runTest {
		writeSyncData(emptySyncData())
		val takenId = ProjectId.randomUUID()
		val def = projectDef("LocalNovel", takenId)
		val reminted = slot<ProjectId>()

		stubLocalProjects(listOf(def))
		coEvery { projectsRepository.setProjectId(def, capture(reminted)) } answers { def.copy(id = reminted.captured) }
		var attempts = 0
		coEvery { serverProjectsApi.createProject("LocalNovel", any(), "sync-1") } answers {
			if (attempts++ == 0) {
				Result.failure(conflict(ApiErrorCode.PROJECT_ID_TAKEN))
			} else {
				Result.success(CreateProjectResponse(reminted.captured, alreadyExisted = false))
			}
		}

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify(exactly = 2) { serverProjectsApi.createProject("LocalNovel", any(), "sync-1") }
		coVerify { serverProjectsApi.createProject("LocalNovel", reminted.captured, "sync-1") }
		assertNotEquals(takenId, reminted.captured)
		val resources = strRes.calls.map { it.first }
		assertTrue(resources.contains(Res.string.sync_log_account_project_id_reminted))
		assertTrue(resources.contains(Res.string.sync_log_account_project_create_server_success))
	}

	@Test
	fun `syncProjects gives up after one re-mint`() = runTest {
		writeSyncData(emptySyncData())
		val def = projectDef("LocalNovel", ProjectId.randomUUID())
		val reminted = slot<ProjectId>()

		stubLocalProjects(listOf(def))
		coEvery { projectsRepository.setProjectId(def, capture(reminted)) } answers { def.copy(id = reminted.captured) }
		coEvery { serverProjectsApi.createProject("LocalNovel", any(), "sync-1") } returns
			Result.failure(conflict(ApiErrorCode.PROJECT_ID_TAKEN))

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify(exactly = 2) { serverProjectsApi.createProject("LocalNovel", any(), "sync-1") }
		val resources = strRes.calls.map { it.first }
		assertTrue(resources.contains(Res.string.sync_log_account_project_create_server_failure))
	}

	@Test
	fun `syncProjects skips a project the account deleted elsewhere`() = runTest {
		writeSyncData(emptySyncData())
		val id = ProjectId.randomUUID()
		val def = projectDef("LocalNovel", id)

		stubLocalProjects(listOf(def))
		coEvery { serverProjectsApi.createProject("LocalNovel", id, "sync-1") } returns
			Result.failure(conflict(ApiErrorCode.PROJECT_DELETED))

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		// Tombstones stay dead: no re-mint, no retry.
		coVerify(exactly = 1) { serverProjectsApi.createProject(any(), any(), any()) }
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
		val logged = strRes.calls.single { it.first == Res.string.sync_log_account_project_deleted_elsewhere }
		assertEquals(listOf<Any>("LocalNovel"), logged.second)
	}

	@Test
	fun `syncProjects recreates a project whose cached id the server neither holds nor tombstoned`() = runTest {
		writeSyncData(emptySyncData())
		val staleId = ProjectId.randomUUID()
		val def = projectDef("ResetServerNovel", staleId)

		// The server has no record of this id at all: not a live project, not a tombstone.
		// This is what a client sees after syncing against a different or since-reset server.
		stubLocalProjects(listOf(def))
		coEvery { serverProjectsApi.createProject("ResetServerNovel", staleId, "sync-1") } returns
			Result.success(CreateProjectResponse(staleId, alreadyExisted = false))

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		// The id is the client's: the project is recreated under it, not re-identified.
		coVerify { serverProjectsApi.createProject("ResetServerNovel", staleId, "sync-1") }
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
	}

	@Test
	fun `syncProjects does not recreate a project whose id the server tombstoned`() = runTest {
		val id = ProjectId.randomUUID()
		val def = projectDef("TombstonedNovel", id)
		// Already recorded as deleted, so deleteLocalProjects does not act on it again; the folder is
		// still on disk (put back by a file-sync tool, or a local delete that failed).
		writeSyncData(emptySyncData().copy(deletedProjects = setOf(id)))
		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(deletedProjects = setOf(id)))
		stubLocalProjects(listOf(def))

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify(exactly = 0) { serverProjectsApi.createProject(any(), any(), any()) }
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
	}

	@Test
	fun `syncProjects keeps a server-deleted project that is not yet upgraded and deletes an upgraded one`() = runTest {
		writeSyncData(emptySyncData())
		val oldDef = projectDef("OldNovel", ProjectId.randomUUID())
		val upgradedDef = projectDef("UpgradedNovel", ProjectId.randomUUID())
		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(deletedProjects = setOf(oldDef.id, upgradedDef.id)))
		every { projectsRepository.findProject(oldDef.id) } returns oldDef
		every { projectsRepository.findProject(upgradedDef.id) } returns upgradedDef
		every { projectsRepository.isUpgraded(oldDef) } returns false

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify(exactly = 0) { projectsRepository.deleteProject(oldDef) }
		coVerify(exactly = 1) { projectsRepository.deleteProject(upgradedDef) }
	}

	@Test
	fun `syncProjects does not let a server project claim a kept project that is not yet upgraded`() = runTest {
		writeSyncData(emptySyncData())
		val oldDef = projectDef("OldNovel", ProjectId.randomUUID())
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(
				projects = setOf(ApiProjectDefinition("OldNovel", ProjectId.randomUUID())),
				deletedProjects = setOf(oldDef.id),
			)
		)
		stubLocalProjects(listOf(oldDef))
		every { projectsRepository.findProject(oldDef.id) } returns oldDef
		every { projectsRepository.isUpgraded(oldDef) } returns false

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
		coVerify(exactly = 0) { projectsRepository.deleteProject(any()) }
	}

	@Test
	fun `syncProjects does not recreate a project whose cached id the server still lists`() = runTest {
		writeSyncData(emptySyncData())
		val id = ProjectId.randomUUID()
		val def = projectDef("KnownNovel", id)

		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("KnownNovel", id)))
		)
		stubLocalProjects(listOf(def))

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify(exactly = 0) { serverProjectsApi.createProject(any(), any(), any()) }
	}

	@Test
	fun `syncProjects does not resurrect a project queued for deletion that is still on disk`() = runTest {
		val id = ProjectId.randomUUID()
		val def = projectDef("DoomedNovel", id)
		writeSyncData(emptySyncData().copy(projectsToDelete = setOf(id)))

		// processProjectSyncData strips a queued-for-deletion project out of the server list, so
		// liveness has to be judged against the raw begin_sync response. The local folder is still
		// present here (restored by a file-sync tool), which is what puts it back in getProjects.
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("DoomedNovel", id)))
		)
		coEvery { serverProjectsApi.deleteProject(id, "sync-1") } returns Result.success("ok")
		stubLocalProjects(listOf(def))

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify { serverProjectsApi.deleteProject(id, "sync-1") }
		coVerify(exactly = 0) { serverProjectsApi.createProject(any(), any(), any()) }
	}

	@Test
	fun `syncProjects deletes a server project this client marked for deletion`() = runTest {
		val id = ProjectId.randomUUID()
		writeSyncData(emptySyncData().copy(projectsToDelete = setOf(id)))
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("Doomed", id)))
		)
		stubLocalProjects(emptyList())
		coEvery { serverProjectsApi.deleteProject(id, "sync-1") } returns Result.success("ok")

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify { serverProjectsApi.deleteProject(id, "sync-1") }
		val sync = readSyncData()
		assertTrue(sync.projectsToDelete.isEmpty())
		assertEquals(setOf(id), sync.deletedProjects)
	}

	@Test
	fun `syncProjects keeps a deletion queued while the project is syncing`() = runTest {
		val id = ProjectId.randomUUID()
		writeSyncData(emptySyncData().copy(projectsToDelete = setOf(id)))
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("Doomed", id)))
		)
		stubLocalProjects(emptyList())
		coEvery { serverProjectsApi.deleteProject(id, "sync-1") } returns
			Result.failure(conflict(ApiErrorCode.PROJECT_SYNC_IN_PROGRESS))

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		val sync = readSyncData()
		assertEquals(setOf(id), sync.projectsToDelete)
		assertTrue(sync.deletedProjects.isEmpty())
		coVerify(exactly = 0) { serverProjectsApi.createProject(any(), any(), any()) }
		coVerify(exactly = 0) { projectsRepository.createProject(any(), any(), any(), any(), any(), limitEncodedBytes = any()) }
	}

	@Test
	fun `syncProjects drops a queued deletion for an id the server never knew`() = runTest {
		val id = ProjectId.randomUUID()
		writeSyncData(emptySyncData().copy(projectsToDelete = setOf(id)))
		stubLocalProjects(emptyList())

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		// Deleted before it ever synced: a tombstone would only refuse a later create of the id.
		coVerify(exactly = 0) { serverProjectsApi.deleteProject(any(), any()) }
		val sync = readSyncData()
		assertTrue(sync.projectsToDelete.isEmpty())
		assertTrue(sync.deletedProjects.isEmpty())
	}

	@Test
	fun `syncProjects deletes a local project the server has deleted`() = runTest {
		val id = ProjectId.randomUUID()
		val def = projectDef("GoneNovel")
		writeSyncData(emptySyncData())
		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(deletedProjects = setOf(id)))
		every { projectsRepository.findProject(id) } returns def
		stubLocalProjects(emptyList())

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify { projectsRepository.deleteProject(def) }
	}

	@Test
	fun `syncProjects drops a rename queued against an id the server never knew`() = runTest {
		val deadId = ProjectId.randomUUID()
		writeSyncData(emptySyncData().copy(projectsToRename = setOf(RenamedProject(deadId, "NewName"))))
		stubLocalProjects(emptyList())

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		// Attempting it would fail every session forever and log an error each time.
		coVerify(exactly = 0) { serverProjectsApi.renameProject(any(), any(), any()) }
		assertTrue(readSyncData().projectsToRename.isEmpty())
	}

	@Test
	fun `syncProjects pushes a legacy queued rename once, then clears the queue`() = runTest {
		val id = ProjectId.randomUUID()
		writeSyncData(emptySyncData().copy(projectsToRename = setOf(RenamedProject(id, "NewName"))))
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("OldName", id)))
		)
		stubLocalProjects(listOf(projectDef("NewName", id)))
		coEvery { serverProjectsApi.renameProject(id, "sync-1", "NewName") } returns Result.success("ok")

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify(exactly = 1) { serverProjectsApi.renameProject(id, "sync-1", "NewName") }
		val stored = readSyncData()
		assertTrue(stored.projectsToRename.isEmpty())
		assertEquals(ProjectBaseline("NewName"), stored.projectBaselines[id])
	}

	@Test
	fun `a legacy queued rename that fails keeps its seed so the next sync pushes it again`() = runTest {
		val id = ProjectId.randomUUID()
		writeSyncData(emptySyncData().copy(projectsToRename = setOf(RenamedProject(id, "NewName"))))
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("OldName", id)))
		)
		stubLocalProjects(listOf(projectDef("NewName", id)))
		coEvery { serverProjectsApi.renameProject(id, "sync-1", "NewName") } returns
			Result.failure(conflict("name_taken"))

		createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		val stored = readSyncData()
		assertTrue(stored.projectsToRename.isEmpty())
		assertEquals(ProjectBaseline("OldName"), stored.projectBaselines[id])
	}

	@Test
	fun `syncProjects frees a deleted project's name before renaming another project into it`() = runTest {
		val deletedId = ProjectId.randomUUID()
		val keptId = ProjectId.randomUUID()
		val keptDef = projectDef("FooBar", keptId)

		writeSyncData(
			emptySyncData().copy(
				projectsToDelete = setOf(deletedId),
				projectsToRename = setOf(RenamedProject(keptId, "FooBar")),
			)
		)
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(
				projects = setOf(
					ApiProjectDefinition("FooBar", deletedId),
					ApiProjectDefinition("FooBar V2", keptId),
				)
			)
		)
		coEvery { serverProjectsApi.deleteProject(deletedId, "sync-1") } returns Result.success("ok")
		coEvery { serverProjectsApi.renameProject(keptId, "sync-1", "FooBar") } returns Result.success("ok")
		stubLocalProjects(listOf(keptDef))

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		// A project name is unique per account on the server, so renaming first collides with
		// the project this same sync is about to delete.
		coVerifyOrder {
			serverProjectsApi.deleteProject(deletedId, "sync-1")
			serverProjectsApi.renameProject(keptId, "sync-1", "FooBar")
		}
		assertTrue(readSyncData().projectsToRename.isEmpty())
	}

	@Test
	fun `syncProjects drops a rename queued against a project the server has deleted`() = runTest {
		val id = ProjectId.randomUUID()
		val def = projectDef("GoneNovel")
		writeSyncData(emptySyncData().copy(projectsToRename = setOf(RenamedProject(id, "NewName"))))
		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(deletedProjects = setOf(id)))
		every { projectsRepository.findProject(id) } returns def
		stubLocalProjects(emptyList())

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		// The project is gone on both sides; the rename could only 404 and requeue forever.
		coVerify(exactly = 0) { serverProjectsApi.renameProject(any(), any(), any()) }
		assertTrue(readSyncData().projectsToRename.isEmpty())
	}

	@Test
	fun `syncProjects does not recreate a project deleted locally that the server still lists`() = runTest {
		val id = ProjectId.randomUUID()
		val serverProject = ApiProjectDefinition(name = "DeadNovel", uuid = id)
		writeSyncData(emptySyncData().copy(projectsToDelete = setOf(id)))

		// The begin_sync snapshot was taken before our delete request, so it still lists the project.
		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(projects = setOf(serverProject)))
		coEvery { serverProjectsApi.deleteProject(id, "sync-1") } returns Result.success("ok")
		stubLocalProjects(emptyList())
		every { projectsRepository.findProject(any<String>()) } returns null
		every { projectsRepository.createProject(any(), any(), any(), limitEncodedBytes = false) } returns CResult.success(projectDef("DeadNovel"))

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify { serverProjectsApi.deleteProject(id, "sync-1") }
		coVerify(exactly = 0) { projectsRepository.createProject(any(), any(), any(), limitEncodedBytes = any()) }
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
	}

	@Test
	fun `syncProjects creates a local project from a new server project`() = runTest {
		writeSyncData(emptySyncData())
		val serverId = ProjectId.randomUUID()
		val serverProject = ApiProjectDefinition(name = "ServerNovel", uuid = serverId)
		val createdDef = projectDef("ServerNovel")

		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(projects = setOf(serverProject)))
		stubLocalProjects(emptyList())
		every { projectsRepository.findProject("ServerNovel") } returns null
		every { projectsRepository.createProject("ServerNovel", any(), any(), limitEncodedBytes = false) } returns CResult.success(createdDef)

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify { projectsRepository.adoptUnmarkedDirectory("ServerNovel", serverId, true) }
		coVerify { projectsRepository.createProject("ServerNovel", false, serverId, limitEncodedBytes = false) }
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
		verify(exactly = 0) { dataMigrator.migrateProject(any()) }
	}

	@Test
	fun `syncProjects adopts an unmarked local folder named like a new server project`() = runTest {
		writeSyncData(emptySyncData())
		val serverId = ProjectId.randomUUID()
		val adoptedDef = projectDef("ServerNovel")

		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("ServerNovel", serverId))))
		stubLocalProjects(emptyList())
		every { projectsRepository.findProject("ServerNovel") } returns null
		coEvery { projectsRepository.adoptUnmarkedDirectory("ServerNovel", serverId, true) } returns adoptedDef

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify(exactly = 0) { projectsRepository.createProject(any(), any(), any(), limitEncodedBytes = any()) }
		coVerify(exactly = 0) { serverProjectsApi.createProject(any(), any(), any()) }
		// Migration can move a stale pre-4 baseline into place, so the reset must follow it.
		coVerifyOrder {
			projectsRepository.adoptUnmarkedDirectory("ServerNovel", serverId, true)
			dataMigrator.migrateProject(adoptedDef)
			projectsRepository.resetSyncStateAfterRestore(adoptedDef, true)
		}
		val logged = strRes.calls.single { it.first == Res.string.sync_log_account_project_adopt_folder }
		assertEquals(listOf<Any>("ServerNovel"), logged.second)
	}

	@Test
	fun `syncProjects keeps an adopted folder when its migration fails`() = runTest {
		writeSyncData(emptySyncData())
		val serverId = ProjectId.randomUUID()
		val adoptedDef = projectDef("ServerNovel")

		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("ServerNovel", serverId))))
		stubLocalProjects(emptyList())
		every { projectsRepository.findProject("ServerNovel") } returns null
		coEvery { projectsRepository.adoptUnmarkedDirectory("ServerNovel", serverId, true) } returns adoptedDef
		every { dataMigrator.migrateProject(adoptedDef) } throws IllegalStateException("bad data")

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify { projectsRepository.resetSyncStateAfterRestore(adoptedDef, true) }
		coVerify(exactly = 0) { projectsRepository.createProject(any(), any(), any(), limitEncodedBytes = any()) }
		coVerify(exactly = 0) { serverProjectsApi.createProject(any(), any(), any()) }
	}

	@Test
	fun `syncProjects logs a folder it cannot adopt and carries on with the rest`() = runTest {
		writeSyncData(emptySyncData())
		val brokenId = ProjectId.randomUUID()
		val otherId = ProjectId.randomUUID()

		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(
				projects = setOf(
					ApiProjectDefinition("Unwritable", brokenId),
					ApiProjectDefinition("OtherNovel", otherId),
				)
			)
		)
		stubLocalProjects(emptyList())
		every { projectsRepository.findProject(any<String>()) } returns null
		coEvery { projectsRepository.adoptUnmarkedDirectory("Unwritable", brokenId, true) } throws
			IOException("read-only folder")
		every { projectsRepository.createProject("OtherNovel", any(), any(), limitEncodedBytes = false) } returns
			CResult.success(projectDef("OtherNovel"))

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		// Creating it would fail on the same directory.
		coVerify(exactly = 0) { projectsRepository.createProject("Unwritable", any(), any(), limitEncodedBytes = any()) }
		coVerify { projectsRepository.createProject("OtherNovel", false, otherId, limitEncodedBytes = false) }
		val logged = strRes.calls.single { it.first == Res.string.sync_log_account_project_create_local_failure }
		assertEquals(listOf<Any>("Unwritable"), logged.second)
	}

	@Test
	fun `syncProjects keeps an adopted folder when resetting its sync state fails`() = runTest {
		writeSyncData(emptySyncData())
		val serverId = ProjectId.randomUUID()
		val adoptedDef = projectDef("ServerNovel")

		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("ServerNovel", serverId))))
		stubLocalProjects(emptyList())
		every { projectsRepository.findProject("ServerNovel") } returns null
		coEvery { projectsRepository.adoptUnmarkedDirectory("ServerNovel", serverId, true) } returns adoptedDef
		coEvery { projectsRepository.resetSyncStateAfterRestore(adoptedDef, true) } throws IOException("disk full")

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		assertTrue(strRes.calls.any { it.first == Res.string.sync_log_account_project_adopt_folder })
		coVerify(exactly = 0) { projectsRepository.createProject(any(), any(), any(), limitEncodedBytes = any()) }
	}

	@Test
	fun `syncProjects logs the project name when local creation from a server project fails`() = runTest {
		writeSyncData(emptySyncData())
		val serverId = ProjectId.randomUUID()
		val serverProject = ApiProjectDefinition(name = "ServerNovel", uuid = serverId)

		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(projects = setOf(serverProject)))
		stubLocalProjects(emptyList())
		every { projectsRepository.findProject("ServerNovel") } returns null
		every { projectsRepository.createProject("ServerNovel", any(), any(), limitEncodedBytes = false) } returns
			CResult.failure(error = "creation failed")

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		val logged = strRes.calls.single { it.first == Res.string.sync_log_account_project_create_local_failure }
		assertEquals(listOf<Any>("ServerNovel"), logged.second)
	}

	@Test
	fun `syncProjects adopts a same-named server project instead of uploading a duplicate`() = runTest {
		writeSyncData(emptySyncData())
		val serverId = ProjectId.randomUUID()
		val duplicateId = ProjectId.randomUUID()
		val def = projectDef("MyNovel", duplicateId)

		// Same name on both sides, and the local copy has never been synced anywhere.
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("MyNovel", serverId)))
		)
		stubLocalProjects(listOf(def))
		every { projectsRepository.findProject("MyNovel") } returns def
		coEvery { serverProjectsApi.createProject("MyNovel", any(), "sync-1") } returns
			Result.success(CreateProjectResponse(duplicateId, alreadyExisted = false))

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		// Uploading first would leave an orphan second "MyNovel" on the server that every
		// other device then downloads as an empty duplicate.
		coVerify(exactly = 0) { serverProjectsApi.createProject(any(), any(), any()) }
		coVerify { projectsRepository.setProjectId(def, serverId) }
		coVerify(exactly = 0) { projectsRepository.setProjectId(def, duplicateId) }
		coVerify(exactly = 0) { projectsRepository.adoptUnmarkedDirectory(any(), any(), any()) }
	}

	@Test
	fun `syncProjects leaves a project bound to a live server project alone when another shares its name`() = runTest {
		writeSyncData(emptySyncData())
		val liveId = ProjectId.randomUUID()
		val orphanId = ProjectId.randomUUID()
		val def = projectDef("My Novel", liveId)

		// An account that still carries an orphan duplicate from the old upload-first ordering:
		// its name sanitizes to the name of a local project already bound to a different server
		// project.
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(
				projects = setOf(
					ApiProjectDefinition("My Novel", liveId),
					ApiProjectDefinition("My#Novel", orphanId),
				)
			)
		)
		stubLocalProjects(listOf(def))
		every { projectsRepository.findProject("My Novel") } returns def

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		// Adopting the orphan abandons the server project actually holding the manuscript.
		coVerify(exactly = 0) { projectsRepository.setProjectId(def, orphanId) }
		coVerify(exactly = 0) { serverProjectsApi.createProject(any(), any(), any()) }
		coVerify(exactly = 0) { projectsRepository.adoptUnmarkedDirectory(any(), any(), any()) }
	}

	@Test
	fun `syncProjects binds only the first of two server projects sharing one local name`() = runTest {
		writeSyncData(emptySyncData())
		val firstId = ProjectId.randomUUID()
		val secondId = ProjectId.randomUUID()
		val createdDef = projectDef("My Novel", firstId)

		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(
				projects = setOf(
					ApiProjectDefinition("My Novel", firstId),
					ApiProjectDefinition("My#Novel", secondId),
				)
			)
		)
		stubLocalProjects(emptyList())
		every { projectsRepository.findProject("My Novel") } returnsMany listOf(null, createdDef)
		every { projectsRepository.createProject("My Novel", any(), any(), limitEncodedBytes = false) } returns CResult.success(createdDef)

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		verify(exactly = 1) { projectsRepository.createProject("My Novel", any(), any(), limitEncodedBytes = false) }
		verify { projectsRepository.createProject("My Novel", false, firstId, limitEncodedBytes = false) }
		// The second one would silently steal the only local project the first just claimed.
		coVerify(exactly = 0) { projectsRepository.setProjectId(createdDef, secondId) }
	}

	@Test
	fun `syncProjects sanitizes an illegal server project name before creating it locally`() = runTest {
		writeSyncData(emptySyncData())
		val serverId = ProjectId.randomUUID()
		val mangledName = "Alice In Wonderland (# Name clash 2026-06-07 fk6fycC #)"
		val safeName = ProjectsRepository.toLocalSafeName(mangledName)
		val serverProject = ApiProjectDefinition(name = mangledName, uuid = serverId)
		val createdDef = projectDef(safeName)

		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(projects = setOf(serverProject)))
		stubLocalProjects(emptyList())
		every { projectsRepository.findProject(safeName) } returns null
		every { projectsRepository.createProject(safeName, any(), any(), limitEncodedBytes = false) } returns CResult.success(createdDef)

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify { projectsRepository.createProject(safeName, any(), any(), limitEncodedBytes = false) }
		coVerify(exactly = 0) { projectsRepository.createProject(mangledName, any(), any(), limitEncodedBytes = any()) }
		coVerify { projectsRepository.createProject(safeName, false, serverId, limitEncodedBytes = false) }
	}

	@Test
	fun `syncProjects does not create a project in use on the server`() = runTest {
		writeSyncData(emptySyncData())
		val localId = ProjectId.randomUUID()
		val def = projectDef("LocalNovel", localId)

		stubLocalProjects(listOf(def))
		every { projectsRepository.isProjectInUse(def) } returns true

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		// The server may answer with another id, which a project in use must not take.
		coVerify(exactly = 0) { serverProjectsApi.createProject(any(), any(), any()) }
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
		val logged = strRes.calls.single { it.first == Res.string.sync_log_account_project_in_use }
		assertEquals(listOf<Any>("LocalNovel"), logged.second)
	}

	@Test
	fun `syncProjects does not adopt a same-named server project for a project in use`() = runTest {
		writeSyncData(emptySyncData())
		val serverId = ProjectId.randomUUID()
		val localId = ProjectId.randomUUID()
		val def = projectDef("MyNovel", localId)

		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("MyNovel", serverId)))
		)
		stubLocalProjects(listOf(def))
		every { projectsRepository.findProject("MyNovel") } returns def
		coEvery { projectsRepository.setProjectId(def, serverId) } throws ProjectInUseException("MyNovel")

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		// Still claimed by name, so it is not uploaded as a duplicate either.
		coVerify(exactly = 0) { serverProjectsApi.createProject(any(), any(), any()) }
		verify(exactly = 0) { projectsRepository.createProject(any(), any(), any(), limitEncodedBytes = any()) }
		val logged = strRes.calls.single { it.first == Res.string.sync_log_account_project_in_use }
		assertEquals(listOf<Any>("MyNovel"), logged.second)
	}

	@Test
	fun `syncProjects skips a project opened while its id was being settled and syncs the rest`() = runTest {
		writeSyncData(emptySyncData())
		val openedId = ProjectId.randomUUID()
		val otherId = ProjectId.randomUUID()
		val serverId = ProjectId.randomUUID()
		val opened = projectDef("Opened", openedId)
		val other = projectDef("Other", otherId)

		stubLocalProjects(listOf(opened, other))
		coEvery { serverProjectsApi.createProject("Opened", openedId, "sync-1") } returns
			Result.success(CreateProjectResponse(serverId, alreadyExisted = true))
		coEvery { serverProjectsApi.createProject("Other", otherId, "sync-1") } returns
			Result.success(CreateProjectResponse(otherId, alreadyExisted = false))
		// Opened after the in-use check, so the repository's own guard refuses the adopt.
		coEvery { projectsRepository.setProjectId(opened, serverId) } throws ProjectInUseException("Opened")

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		val logged = strRes.calls.single { it.first == Res.string.sync_log_account_project_in_use }
		assertEquals(listOf<Any>("Opened"), logged.second)
		coVerify { serverProjectsApi.createProject("Other", otherId, "sync-1") }
	}

	@Test
	fun `syncProjects renames a local project the server renamed`() = runTest {
		writeSyncData(emptySyncData())
		val id = ProjectId.randomUUID()
		val def = projectDef("OldName", id)

		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("NewName", id)))
		)
		stubLocalProjects(listOf(def))
		every { projectsRepository.renameProject(def, "NewName", limitEncodedBytes = false) } returns CResult.success(projectDef("NewName"))

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		verify { projectsRepository.renameProject(def, "NewName", limitEncodedBytes = false) }
	}

	@Test
	fun `syncProjects does not rename a project in use that the server renamed`() = runTest {
		writeSyncData(emptySyncData())
		val id = ProjectId.randomUUID()
		val def = projectDef("OldName", id)

		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("NewName", id)))
		)
		stubLocalProjects(listOf(def))
		every { projectsRepository.renameProject(def, "NewName", limitEncodedBytes = false) } returns
			CResult.failure(ProjectRenameFailed(ProjectRenameFailed.Reason.ProjectInUse))

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		val logged = strRes.calls.single { it.first == Res.string.sync_log_account_project_in_use }
		assertEquals(listOf<Any>("OldName"), logged.second)
		assertTrue(strRes.calls.none { it.first == Res.string.sync_log_account_project_rename_client_from_server_failure })
	}

	private fun exclude(def: ProjectDef) {
		every { projectsRepository.isSyncEnabled(def) } returns false
	}

	@Test
	fun `an excluded project the server deleted keeps its folder and id and is recorded deleted`() = runTest {
		writeSyncData(emptySyncData())
		val id = ProjectId.randomUUID()
		val def = projectDef("Scratch", id)
		exclude(def)
		stubLocalProjects(listOf(def))
		every { projectsRepository.findProject(id) } returns def
		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(deletedProjects = setOf(id)))

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify(exactly = 0) { projectsRepository.deleteProject(any()) }
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
		coVerify(exactly = 0) { serverProjectsApi.createProject(any(), any(), any(), any()) }
		assertEquals(setOf(id), readSyncData().deletedProjects)
		assertTrue(strRes.calls.any { it.first == Res.string.sync_log_account_project_delete_kept_excluded })
	}

	@Test
	fun `a recorded deletion is not re-minted for a project that syncs`() = runTest {
		val id = ProjectId.randomUUID()
		val def = projectDef("Scratch", id)
		writeSyncData(emptySyncData().copy(deletedProjects = setOf(id)))
		stubLocalProjects(listOf(def))
		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(deletedProjects = setOf(id)))

		createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
	}

	@Test
	fun `a recorded deletion of an excluded project is left alone`() = runTest {
		val id = ProjectId.randomUUID()
		val def = projectDef("Scratch", id)
		exclude(def)
		writeSyncData(emptySyncData().copy(deletedProjects = setOf(id)))
		stubLocalProjects(listOf(def))
		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(deletedProjects = setOf(id)))

		createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
		coVerify(exactly = 0) { projectsRepository.deleteProject(any()) }
		coVerify(exactly = 0) { serverProjectsApi.createProject(any(), any(), any(), any()) }
	}

	@Test
	fun `a resumed project the server deleted is re-minted and created instead of deleted`() = runTest {
		val id = ProjectId.randomUUID()
		val def = projectDef("Scratch", id)
		writeSyncData(emptySyncData().copy(resumedProjects = setOf(id)))
		var local = def
		every { projectsRepository.getProjectTree(any()) } answers {
			ProjectTree(emptyList(), listOf(local), mapOf(local.id to null))
		}
		every { projectsRepository.findProject(id) } returns def
		val newId = slot<ProjectId>()
		coEvery { projectsRepository.setProjectId(def, capture(newId)) } answers {
			def.copy(id = newId.captured).also { local = it }
		}
		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(deletedProjects = setOf(id)))
		coEvery { serverProjectsApi.createProject("Scratch", any(), "sync-1") } answers {
			Result.success(CreateProjectResponse(newId.captured, alreadyExisted = false))
		}

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify(exactly = 0) { projectsRepository.deleteProject(any()) }
		assertNotEquals(id, newId.captured)
		coVerify { serverProjectsApi.createProject("Scratch", newId.captured, "sync-1") }
		assertTrue(strRes.calls.any { it.first == Res.string.sync_log_account_project_delete_reminted })
		assertTrue(readSyncData().resumedProjects.isEmpty())
	}

	@Test
	fun `a resumed project not yet upgraded that the server deleted is kept and stays resumed`() = runTest {
		val id = ProjectId.randomUUID()
		val def = projectDef("Scratch", id)
		writeSyncData(emptySyncData().copy(resumedProjects = setOf(id)))
		stubLocalProjects(listOf(def))
		every { projectsRepository.findProject(id) } returns def
		every { projectsRepository.isUpgraded(def) } returns false
		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(deletedProjects = setOf(id)))

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
		coVerify(exactly = 0) { projectsRepository.deleteProject(any()) }
		assertEquals(setOf(id), readSyncData().resumedProjects)
	}

	@Test
	fun `a resumed project in use that the server deleted is kept with sync off`() = runTest {
		val id = ProjectId.randomUUID()
		val def = projectDef("Scratch", id)
		writeSyncData(emptySyncData().copy(resumedProjects = setOf(id)))
		stubLocalProjects(listOf(def))
		every { projectsRepository.findProject(id) } returns def
		coEvery { projectsRepository.setProjectId(def, any()) } throws ProjectInUseException("Scratch")
		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(deletedProjects = setOf(id)))

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify(exactly = 0) { projectsRepository.deleteProject(any()) }
		verify { projectsRepository.setSyncEnabled(def, false) }
		coVerify(exactly = 0) { serverProjectsApi.createProject(any(), any(), any(), any()) }
		val sync = readSyncData()
		assertEquals(setOf(id), sync.deletedProjects)
		assertTrue(sync.resumedProjects.isEmpty())
		assertTrue(strRes.calls.any { it.first == Res.string.sync_log_account_project_delete_kept_excluded })
	}

	@Test
	fun `a resumed project whose tombstone a running sync recorded is re-minted next sync`() = runTest {
		val id = ProjectId.randomUUID()
		val def = projectDef("Scratch", id)
		writeSyncData(emptySyncData().copy(deletedProjects = setOf(id), resumedProjects = setOf(id)))
		stubLocalProjects(listOf(def))
		every { projectsRepository.findProject(id) } returns def
		val newId = slot<ProjectId>()
		coEvery { projectsRepository.setProjectId(def, capture(newId)) } answers { def.copy(id = newId.captured) }
		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(deletedProjects = setOf(id)))

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify(exactly = 1) { projectsRepository.setProjectId(def, any()) }
		coVerify(exactly = 0) { projectsRepository.deleteProject(any()) }
	}

	@Test
	fun `a completed sync clears the resumed ids it started with`() = runTest {
		val id = ProjectId.randomUUID()
		val goneId = ProjectId.randomUUID()
		val def = projectDef("Scratch", id)
		writeSyncData(emptySyncData().copy(resumedProjects = setOf(id, goneId)))
		stubLocalProjects(listOf(def))
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("Scratch", id)))
		)

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		assertTrue(readSyncData().resumedProjects.isEmpty())
	}

	@Test
	fun `a project the server deleted after a resume was cleared is deleted`() = runTest {
		val id = ProjectId.randomUUID()
		val def = projectDef("Scratch", id)
		writeSyncData(emptySyncData().copy(resumedProjects = setOf(id)))
		stubLocalProjects(listOf(def))
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("Scratch", id)))
		)
		createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		every { projectsRepository.findProject(id) } returns def
		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse("sync-2").copy(deletedProjects = setOf(id)))
		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify { projectsRepository.deleteProject(def) }
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
	}

	@Test
	fun `an excluded local-only project is not created on the server`() = runTest {
		writeSyncData(emptySyncData())
		val def = projectDef("Scratch")
		exclude(def)
		stubLocalProjects(listOf(def))

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify(exactly = 0) { serverProjectsApi.createProject(any(), any(), any(), any()) }
	}

	@Test
	fun `a server rename of an excluded project is not applied`() = runTest {
		val id = ProjectId.randomUUID()
		val def = projectDef("OldName", id)
		writeSyncData(emptySyncData().copy(projectBaselines = mapOf(id to ProjectBaseline("OldName"))))
		exclude(def)
		stubLocalProjects(listOf(def))
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("NewName", id)))
		)

		createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		verify(exactly = 0) { projectsRepository.renameProject(any(), any(), limitEncodedBytes = any()) }
		assertEquals(ProjectBaseline("OldName"), readSyncData().projectBaselines[id])
	}

	@Test
	fun `a local rename of an excluded project is not sent`() = runTest {
		val id = ProjectId.randomUUID()
		val def = projectDef("NewName", id)
		writeSyncData(emptySyncData().copy(projectBaselines = mapOf(id to ProjectBaseline("OldName"))))
		exclude(def)
		stubLocalProjects(listOf(def))
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("OldName", id)))
		)

		createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		coVerify(exactly = 0) { serverProjectsApi.renameProject(any(), any(), any()) }
		assertEquals(ProjectBaseline("OldName"), readSyncData().projectBaselines[id])
	}

	@Test
	fun `a same-named server project is not adopted onto an excluded project`() = runTest {
		writeSyncData(emptySyncData())
		val def = projectDef("Novel")
		val serverId = ProjectId.randomUUID()
		exclude(def)
		stubLocalProjects(listOf(def))
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("Novel", serverId)))
		)

		val strRes = RecordingStrRes()
		createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
		verify(exactly = 0) { projectsRepository.createProject(any(), any(), any(), any(), limitEncodedBytes = any()) }
		assertTrue(strRes.calls.any { it.first == Res.string.sync_log_account_project_create_client_name_excluded })
	}

	@Test
	fun `a local move of an excluded project is not sent`() = runTest {
		val id = ProjectId.randomUUID()
		val groupId = GroupId.randomUUID()
		val def = projectDef("Novel", id)
		// Moved out of the group locally: the three-way rule would push the top level.
		writeSyncData(emptySyncData().copy(projectBaselines = mapOf(id to ProjectBaseline("Novel", groupId))))
		exclude(def)
		stubLocalProjects(listOf(def))
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(ApiProjectDefinition("Novel", id, groupId)))
		)

		createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		coVerify(exactly = 0) { serverProjectsApi.moveProject(any(), any(), any()) }
		assertEquals(ProjectBaseline("Novel", groupId), readSyncData().projectBaselines[id])
	}

	private val alice = ProjectOwner(7L, "Alice")

	private fun sharedServerProject(name: String, id: ProjectId, owner: ProjectOwner = alice) =
		ApiProjectDefinition(name = name, uuid = id, ownerId = owner.id, ownerName = owner.name)

	@Test
	fun `a shared server project is created locally at the top level with its owner`() = runTest {
		writeSyncData(emptySyncData())
		val serverId = ProjectId.randomUUID()
		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(projects = setOf(sharedServerProject("Shared", serverId))))
		stubLocalProjects(emptyList())
		every { projectsRepository.createProject("Shared", any(), any(), any(), any(), limitEncodedBytes = false) } returns
			CResult.success(projectDef("Shared", serverId))

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		verify { projectsRepository.createProject("Shared", false, serverId, null, alice, limitEncodedBytes = false) }
		assertEquals(ProjectBaseline("Shared"), readSyncData().projectBaselines[serverId])
	}

	@Test
	fun `account sync records the owner's current name on a shared project`() = runTest {
		writeSyncData(emptySyncData())
		val id = ProjectId.randomUUID()
		val def = projectDef("Shared", id)
		stubLocalProjects(listOf(def))
		every { projectsRepository.getOwner(def) } returns ProjectOwner(alice.id, "Old Pen Name")
		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(projects = setOf(sharedServerProject("Shared", id))))

		createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		verify { projectsRepository.setOwner(def, alice) }
	}

	@Test
	fun `a shared project is not adopted onto a same-named local project and is skipped`() = runTest {
		writeSyncData(emptySyncData())
		val local = projectDef("Novel")
		stubLocalProjects(listOf(local))
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(sharedServerProject("Novel", ProjectId.randomUUID())))
		)
		coEvery { serverProjectsApi.createProject(any(), any(), any(), any()) } returns
			Result.success(CreateProjectResponse(local.id, alreadyExisted = false))

		val strRes = RecordingStrRes()
		val result = createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
		verify(exactly = 0) { projectsRepository.createProject(any(), any(), any(), any(), any(), limitEncodedBytes = any()) }
		assertTrue(strRes.calls.any { it.first == Res.string.sync_log_account_project_create_shared_name_taken })
		// The local project is its own and still uploads under its own id.
		coVerify { serverProjectsApi.createProject("Novel", local.id, "sync-1", null) }
	}

	@Test
	fun `a shared project does not adopt an unmarked folder of its name`() = runTest {
		writeSyncData(emptySyncData())
		ffs.createDirectories(projectsDirPath / "Novel")
		stubLocalProjects(emptyList())
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			emptyServerResponse().copy(projects = setOf(sharedServerProject("Novel", ProjectId.randomUUID())))
		)

		val strRes = RecordingStrRes()
		createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		coVerify(exactly = 0) { projectsRepository.adoptUnmarkedDirectory(any(), any(), any()) }
		verify(exactly = 0) { projectsRepository.createProject(any(), any(), any(), any(), any(), limitEncodedBytes = any()) }
		assertTrue(strRes.calls.any { it.first == Res.string.sync_log_account_project_create_shared_name_taken })
	}

	@Test
	fun `a shared project the server does not list is never created on the server`() = runTest {
		writeSyncData(emptySyncData())
		val def = projectDef("Shared")
		stubLocalProjects(listOf(def))
		every { projectsRepository.getOwner(def) } returns alice

		createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		coVerify(exactly = 0) { serverProjectsApi.createProject(any(), any(), any(), any()) }
	}

	@Test
	fun `a shared project under the server's deleted projects keeps its folder and its id`() = runTest {
		writeSyncData(emptySyncData())
		val id = ProjectId.randomUUID()
		val def = projectDef("Shared", id)
		stubLocalProjects(listOf(def))
		every { projectsRepository.findProject(id) } returns def
		every { projectsRepository.getOwner(def) } returns alice
		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(deletedProjects = setOf(id)))

		createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})
		every { projectsRepository.isSyncEnabled(def) } returns false
		createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		verify(exactly = 0) { projectsRepository.deleteProject(any()) }
		coVerify(exactly = 0) { projectsRepository.setProjectId(any(), any()) }
		verify { projectsRepository.setSyncEnabled(def, false) }
	}

	@Test
	fun `an own project whose id is a stranger's project is re-minted and created`() = runTest {
		writeSyncData(emptySyncData())
		val takenId = ProjectId.randomUUID()
		val def = projectDef("LocalNovel", takenId)
		val reminted = slot<ProjectId>()
		stubLocalProjects(listOf(def))
		coEvery { projectsRepository.setProjectId(def, capture(reminted)) } answers { def.copy(id = reminted.captured) }
		coEvery { serverProjectsApi.createProject("LocalNovel", takenId, "sync-1") } returns
			Result.failure(notMember())
		coEvery { serverProjectsApi.createProject("LocalNovel", neq(takenId), "sync-1") } answers {
			Result.success(CreateProjectResponse(reminted.captured, alreadyExisted = false))
		}

		val result = createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		assertTrue(result)
		coVerify { serverProjectsApi.createProject("LocalNovel", reminted.captured, "sync-1") }
		assertEquals(ProjectBaseline("LocalNovel"), readSyncData().projectBaselines[reminted.captured])
	}

	private fun notMember() = HttpFailureException(
		statusCode = HttpStatusCode.Forbidden,
		error = HttpResponseError(error = "Forbidden", displayMessage = "nope", errorCode = ApiErrorCode.NOT_MEMBER),
	)

	@Test
	fun `a shared project the server no longer lists is parked, logged once, and left alone`() = runTest {
		val id = ProjectId.randomUUID()
		val def = projectDef("Shared", id)
		writeSyncData(emptySyncData().copy(projectBaselines = mapOf(id to ProjectBaseline("Shared"))))
		stubLocalProjects(listOf(def))
		every { projectsRepository.getOwner(def) } returns alice
		every { projectsRepository.setSyncEnabled(def, false) } answers {
			every { projectsRepository.isSyncEnabled(def) } returns false
			true
		}

		val strRes = RecordingStrRes()
		assertTrue(createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {}))
		createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		verify(exactly = 1) { projectsRepository.setSyncEnabled(def, false) }
		assertEquals(1, strRes.calls.count { it.first == Res.string.sync_log_account_project_parked })
		assertTrue(readSyncData().projectBaselines.isEmpty())
		verify(exactly = 0) { projectsRepository.deleteProject(any()) }
		coVerify(exactly = 0) { serverProjectsApi.createProject(any(), any(), any(), any()) }
		coVerify(exactly = 0) { projectsRepository.clearSyncBaseline(any()) }
	}

	@Test
	fun `a shared project with a leave queued is not parked before the leave is sent`() = runTest {
		val id = ProjectId.randomUUID()
		val def = projectDef("Shared", id)
		writeSyncData(emptySyncData().copy(projectsToDelete = setOf(id)))
		stubLocalProjects(listOf(def))
		every { projectsRepository.getOwner(def) } returns alice
		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(projects = setOf(sharedServerProject("Shared", id))))
		coEvery { serverProjectsApi.deleteProject(id, "sync-1") } returns Result.success("ok")

		createSynchronizer().syncProjects(onLog = {}, onUnauthorized = {})

		coVerify { serverProjectsApi.deleteProject(id, "sync-1") }
		verify(exactly = 0) { projectsRepository.setSyncEnabled(any(), any()) }
	}

	@Test
	fun `a parked project the server lists again resumes and syncs this session`() = runTest {
		writeSyncData(emptySyncData())
		val id = ProjectId.randomUUID()
		val def = projectDef("Shared", id)
		stubLocalProjects(listOf(def))
		every { projectsRepository.getOwner(def) } returns alice
		every { projectsRepository.isSyncEnabled(def) } returns false
		coEvery { projectsRepository.resumeSync(def) } returns true
		every { projectsRepository.renameProject(def, "Renamed", limitEncodedBytes = false) } returns CResult.success(def.copy(name = "Renamed"))
		coEvery { serverProjectsApi.beginProjectsSync() } returns
			Result.success(emptyServerResponse().copy(projects = setOf(sharedServerProject("Renamed", id))))

		val strRes = RecordingStrRes()
		createSynchronizer(strRes).syncProjects(onLog = {}, onUnauthorized = {})

		coVerify { projectsRepository.resumeSync(def) }
		assertTrue(strRes.calls.any { it.first == Res.string.sync_log_account_project_resumed })
		// No longer excluded: the owner's rename is applied in the same session.
		verify { projectsRepository.renameProject(def, "Renamed", limitEncodedBytes = false) }
	}
}
