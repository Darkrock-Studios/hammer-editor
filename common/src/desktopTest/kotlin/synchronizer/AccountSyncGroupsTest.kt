package synchronizer

import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.base.GroupId
import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.base.http.ApiErrorCode
import com.darkrockstudios.apps.hammer.base.http.ApiGroupDefinition
import com.darkrockstudios.apps.hammer.base.http.ApiProjectDefinition
import com.darkrockstudios.apps.hammer.base.http.BeginProjectsSyncResponse
import com.darkrockstudios.apps.hammer.base.http.CreateProjectResponse
import com.darkrockstudios.apps.hammer.base.http.UpsertGroupResponse
import com.darkrockstudios.apps.hammer.base.http.HttpResponseError
import com.darkrockstudios.apps.hammer.common.server.HttpFailureException
import com.darkrockstudios.apps.hammer.common.data.createProjectScope
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.AccountSessionLock
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.ClientAccountSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.ProjectAttributeSyncPhase
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.groups.GroupSyncPhase
import com.darkrockstudios.apps.hammer.common.data.sync.ideassync.ClientIdeasSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.GroupBaseline
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectBaseline
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectCreateResolver
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectsSynchronizationData
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.RenamedProject
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.sync_log_account_project_in_use
import com.darkrockstudios.apps.hammer.sync_log_session_invalid
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogLevel
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogMessage
import io.ktor.http.HttpStatusCode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okio.IOException
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testGroupId
import testProjectId
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Groups and project placement through the whole account sync session. */
class AccountSyncGroupsTest : ProjectsDirSyncTest() {

	@BeforeEach
	override fun setup() {
		super.setup()
		coEvery { serverProjectsApi.endProjectsSync(any()) } returns Result.success("ok")
	}

	private fun synchronizer(syncIdeas: suspend () -> Boolean = { true }): ClientAccountSynchronizer {
		val ideas = mockk<ClientIdeasSynchronizer>()
		coEvery { ideas.syncIdeas(any(), any(), any(), any()) } coAnswers { syncIdeas() }
		val sessionLock = AccountSessionLock()
		return ClientAccountSynchronizer(
			fileSystem = ffs,
			globalSettingsStore = globalSettingsStore,
			projectsRepository = repo,
			serverProjectsApi = serverProjectsApi,
			accountSyncDatasource = accountSyncDatasource,
			groupSyncPhase = GroupSyncPhase(repo, serverProjectsApi, strRes),
			projectAttributeSyncPhase = ProjectAttributeSyncPhase(repo, serverProjectsApi, strRes),
			projectCreateResolver = ProjectCreateResolver(serverProjectsApi, repo, accountSyncDatasource, sessionLock),
			sessionLock = sessionLock,
			ideasSynchronizer = ideas,
			dataMigrator = mockk(relaxed = true),
			networkConnectivity = mockk(relaxed = true),
			json = json,
			toml = toml,
			strRes = strRes,
		)
	}

	private fun serverState(
		projects: Set<ApiProjectDefinition> = emptySet(),
		groups: Set<ApiGroupDefinition> = emptySet(),
	) {
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			BeginProjectsSyncResponse(
				syncId = "sync-1",
				projects = projects,
				deletedProjects = emptySet(),
				groups = groups,
			)
		)
	}

	private suspend fun stored(data: ProjectsSynchronizationData) = accountSyncDatasource.save(data)

	private suspend fun sync(syncIdeas: suspend () -> Boolean = { true }): Boolean =
		synchronizer(syncIdeas).syncProjects(onLog = {}, onUnauthorized = {})

	private suspend fun baselines() = accountSyncDatasource.load()

	private class LoggedSync(val success: Boolean, val logs: List<SyncLogMessage>, val ideasResults: List<Boolean>)

	private suspend fun loggedSync(syncIdeas: suspend () -> Boolean = { true }): LoggedSync {
		val logs = mutableListOf<SyncLogMessage>()
		val ideasResults = mutableListOf<Boolean>()
		val success = synchronizer(syncIdeas).syncProjects(
			onLog = { logs += it },
			onUnauthorized = {},
			onIdeasSyncResult = { ideasResults += it },
		)
		return LoggedSync(success, logs, ideasResults)
	}

	/** The run failed with one error line, the dead session's, and ended its server session once. */
	private fun assertStoppedOnDeadSession(run: LoggedSync) {
		assertFalse(run.success)
		assertEquals(1, run.logs.count { it.level == SyncLogLevel.ERROR })
		assertEquals(1, strRes.requested.count { it == Res.string.sync_log_session_invalid })
		coVerify(exactly = 1) { serverProjectsApi.endProjectsSync("sync-1") }
	}

	private fun acceptCreate(id: ProjectId, groupId: GroupId? = null) {
		coEvery { serverProjectsApi.createProject(any(), id, "sync-1", groupId) } returns
			Result.success(CreateProjectResponse(id, alreadyExisted = false, groupId = groupId))
	}

	@Test
	fun `the session runs deletes, groups, renames, moves, creates, then group deletes`() = runTest {
		val doomed = ProjectId("doomed")
		val goneGroup = ApiGroupDefinition(GroupId("gone"), "Gone")
		val newGroup = group("Shelf")
		val renamed = project("Renamed")
		val moved = project("Moved", newGroup)
		val fresh = project("Fresh")
		stored(
			ProjectsSynchronizationData(
				projectsToDelete = setOf(doomed),
				groupBaselines = mapOf(goneGroup.uuid to GroupBaseline("Gone")),
				projectBaselines = mapOf(
					renamed.id to ProjectBaseline("Original"),
					moved.id to ProjectBaseline("Moved"),
				),
			)
		)
		serverState(
			projects = setOf(
				ApiProjectDefinition("Doomed", doomed),
				ApiProjectDefinition("Original", renamed.id),
				ApiProjectDefinition("Moved", moved.id),
			),
			groups = setOf(goneGroup),
		)
		coEvery { serverProjectsApi.deleteProject(doomed, "sync-1") } returns Result.success("ok")
		acceptUpserts()
		coEvery { serverProjectsApi.renameProject(renamed.id, "sync-1", "Renamed") } returns Result.success("ok")
		coEvery { serverProjectsApi.moveProject(moved.id, testGroupId("Shelf"), "sync-1") } returns Result.success("ok")
		acceptCreate(fresh.id)
		coEvery { serverProjectsApi.deleteGroup(goneGroup.uuid, "sync-1") } returns Result.success("ok")

		assertTrue(sync())

		coVerifyOrder {
			serverProjectsApi.deleteProject(doomed, "sync-1")
			serverProjectsApi.upsertGroup(ApiGroupDefinition(testGroupId("Shelf"), "Shelf"), "sync-1")
			serverProjectsApi.renameProject(renamed.id, "sync-1", "Renamed")
			serverProjectsApi.moveProject(moved.id, testGroupId("Shelf"), "sync-1")
			serverProjectsApi.createProject("Fresh", fresh.id, "sync-1", null)
			serverProjectsApi.deleteGroup(goneGroup.uuid, "sync-1")
			serverProjectsApi.endProjectsSync("sync-1")
		}
		val after = baselines()
		assertEquals(ProjectBaseline("Renamed"), after.projectBaselines[renamed.id])
		assertEquals(ProjectBaseline("Moved", testGroupId("Shelf")), after.projectBaselines[moved.id])
		assertEquals(ProjectBaseline("Fresh"), after.projectBaselines[fresh.id])
		assertEquals(mapOf(testGroupId("Shelf") to GroupBaseline("Shelf")), after.groupBaselines)
	}

	@Test
	fun `a project renamed on both sides takes the server's name`() = runTest {
		val def = project("Mine")
		stored(ProjectsSynchronizationData(projectBaselines = mapOf(def.id to ProjectBaseline("Original"))))
		serverState(projects = setOf(ApiProjectDefinition("Theirs", def.id)))

		sync()

		assertEquals("Theirs", repo.findProject(def.id)?.name)
		assertEquals(ProjectBaseline("Theirs"), baselines().projectBaselines[def.id])
	}

	@Test
	fun `a project in use keeps its baseline when the server renamed it`() = runTest {
		val def = project("Mine")
		stored(ProjectsSynchronizationData(projectBaselines = mapOf(def.id to ProjectBaseline("Mine"))))
		serverState(projects = setOf(ApiProjectDefinition("Theirs", def.id)))
		val scope = createProjectScope(def)

		try {
			sync()
		} finally {
			scope.close()
		}

		assertEquals("Mine", repo.findProject(def.id)?.name)
		assertEquals(ProjectBaseline("Mine"), baselines().projectBaselines[def.id])
		assertEquals(listOf(listOf<Any>("Mine")), strRes.argsOf(Res.string.sync_log_account_project_in_use))
	}

	@Test
	fun `an in-use project renamed and moved on the server logs in-use once and is not moved after the rename fails`() = runTest {
		val shelf = group("Shelf")
		val def = project("Mine")
		stored(
			ProjectsSynchronizationData(
				groupBaselines = mapOf(testGroupId("Shelf") to GroupBaseline("Shelf")),
				projectBaselines = mapOf(def.id to ProjectBaseline("Mine")),
			)
		)
		serverState(
			projects = setOf(ApiProjectDefinition("Theirs", def.id, testGroupId("Shelf"))),
			groups = setOf(ApiGroupDefinition(testGroupId("Shelf"), "Shelf")),
		)
		val scope = createProjectScope(def)

		try {
			sync()
		} finally {
			scope.close()
		}

		assertEquals("Mine", repo.findProject(def.id)?.name)
		assertNull(tree().placement[def.id])
		assertEquals(ProjectBaseline("Mine"), baselines().projectBaselines[def.id])
		// The failed rename skips the move, so the in-use message is logged only once.
		assertEquals(listOf(listOf<Any>("Mine")), strRes.argsOf(Res.string.sync_log_account_project_in_use))
		assertFalse(ffs.exists(shelf / "Mine"))
	}

	@Test
	fun `a project moved on the server moves into its group locally`() = runTest {
		val shelf = group("Shelf")
		val def = project("Book")
		stored(
			ProjectsSynchronizationData(
				groupBaselines = mapOf(testGroupId("Shelf") to GroupBaseline("Shelf")),
				projectBaselines = mapOf(def.id to ProjectBaseline("Book")),
			)
		)
		serverState(
			projects = setOf(ApiProjectDefinition("Book", def.id, testGroupId("Shelf"))),
			groups = setOf(ApiGroupDefinition(testGroupId("Shelf"), "Shelf")),
		)

		sync()

		assertTrue(ffs.exists(shelf / "Book"))
		assertEquals(ProjectBaseline("Book", testGroupId("Shelf")), baselines().projectBaselines[def.id])
	}

	@Test
	fun `a project dragged into a group outside the app moves on the server`() = runTest {
		val shelf = group("Shelf")
		val def = project("Book", shelf)
		stored(
			ProjectsSynchronizationData(
				groupBaselines = mapOf(testGroupId("Shelf") to GroupBaseline("Shelf")),
				projectBaselines = mapOf(def.id to ProjectBaseline("Book")),
			)
		)
		serverState(
			projects = setOf(ApiProjectDefinition("Book", def.id)),
			groups = setOf(ApiGroupDefinition(testGroupId("Shelf"), "Shelf")),
		)
		coEvery { serverProjectsApi.moveProject(def.id, testGroupId("Shelf"), "sync-1") } returns Result.success("ok")

		sync()

		coVerify { serverProjectsApi.moveProject(def.id, testGroupId("Shelf"), "sync-1") }
		assertEquals(ProjectBaseline("Book", testGroupId("Shelf")), baselines().projectBaselines[def.id])
	}

	private fun projectSyncInProgress() = HttpFailureException(
		statusCode = HttpStatusCode.Conflict,
		error = HttpResponseError(
			error = "Conflict",
			displayMessage = "busy",
			errorCode = ApiErrorCode.PROJECT_SYNC_IN_PROGRESS,
		),
	)

	@Test
	fun `a rename refused while the project syncs is sent again next session`() = runTest {
		val def = project("Renamed")
		stored(ProjectsSynchronizationData(projectBaselines = mapOf(def.id to ProjectBaseline("Original"))))
		serverState(projects = setOf(ApiProjectDefinition("Original", def.id)))
		coEvery { serverProjectsApi.renameProject(def.id, "sync-1", "Renamed") } returnsMany listOf(
			Result.failure(projectSyncInProgress()),
			Result.success("ok"),
		)

		sync()

		assertEquals("Renamed", repo.findProject(def.id)?.name)
		assertEquals(ProjectBaseline("Original"), baselines().projectBaselines[def.id])

		sync()

		coVerify(exactly = 2) { serverProjectsApi.renameProject(def.id, "sync-1", "Renamed") }
		assertEquals(ProjectBaseline("Renamed"), baselines().projectBaselines[def.id])
	}

	@Test
	fun `a move refused while the project syncs is sent again next session`() = runTest {
		val shelf = group("Shelf")
		val def = project("Book", shelf)
		stored(
			ProjectsSynchronizationData(
				groupBaselines = mapOf(testGroupId("Shelf") to GroupBaseline("Shelf")),
				projectBaselines = mapOf(def.id to ProjectBaseline("Book")),
			)
		)
		serverState(
			projects = setOf(ApiProjectDefinition("Book", def.id)),
			groups = setOf(ApiGroupDefinition(testGroupId("Shelf"), "Shelf")),
		)
		coEvery { serverProjectsApi.moveProject(def.id, testGroupId("Shelf"), "sync-1") } returnsMany listOf(
			Result.failure(projectSyncInProgress()),
			Result.success("ok"),
		)

		sync()

		assertTrue(ffs.exists(shelf / "Book"))
		assertEquals(ProjectBaseline("Book"), baselines().projectBaselines[def.id])

		sync()

		coVerify(exactly = 2) { serverProjectsApi.moveProject(def.id, testGroupId("Shelf"), "sync-1") }
		assertEquals(ProjectBaseline("Book", testGroupId("Shelf")), baselines().projectBaselines[def.id])
	}

	@Test
	fun `a project in a group that failed to reach the server is neither moved nor settled`() = runTest {
		val def = project("Book", group("Shelf"))
		stored(ProjectsSynchronizationData(projectBaselines = mapOf(def.id to ProjectBaseline("Book"))))
		serverState(projects = setOf(ApiProjectDefinition("Book", def.id)))
		coEvery { serverProjectsApi.upsertGroup(any(), any()) } returns Result.failure(serverError())

		sync()

		coVerify(exactly = 0) { serverProjectsApi.moveProject(any(), any(), any()) }
		assertEquals(ProjectBaseline("Book"), baselines().projectBaselines[def.id])
	}

	@Test
	fun `a server project is created inside its group`() = runTest {
		val shelf = group("Shelf")
		val id = testProjectId("Book")
		serverState(
			projects = setOf(ApiProjectDefinition("Book", id, testGroupId("Shelf"))),
			groups = setOf(ApiGroupDefinition(testGroupId("Shelf"), "Shelf")),
		)

		sync()

		assertTrue(ffs.exists(shelf / "Book"))
		assertEquals(testGroupId("Shelf"), tree().placement[id])
		assertEquals(ProjectBaseline("Book", testGroupId("Shelf")), baselines().projectBaselines[id])
	}

	@Test
	fun `a server project whose group is missing here lands in the nearest ancestor, unsettled`() = runTest {
		val top = group("Top")
		val id = testProjectId("Book")
		// Deleted here since it last synced, so it is not recreated locally.
		val deletedHere = ApiGroupDefinition(GroupId("deleted-here"), "Deleted", testGroupId("Top"))
		stored(ProjectsSynchronizationData(groupBaselines = mapOf(deletedHere.uuid to GroupBaseline("Deleted", testGroupId("Top")))))
		serverState(
			projects = setOf(ApiProjectDefinition("Book", id, deletedHere.uuid)),
			groups = setOf(ApiGroupDefinition(testGroupId("Top"), "Top"), deletedHere),
		)
		coEvery { serverProjectsApi.deleteGroup(deletedHere.uuid, "sync-1") } returns Result.success("ok")

		sync()

		assertTrue(ffs.exists(top / "Book"))
		assertNull(baselines().projectBaselines[id])
	}

	@Test
	fun `a local project in a server group is created there and the resolver records its placement`() = runTest {
		val def = project("Book", group("Shelf"))
		stored(ProjectsSynchronizationData(groupBaselines = mapOf(testGroupId("Shelf") to GroupBaseline("Shelf"))))
		serverState(groups = setOf(ApiGroupDefinition(testGroupId("Shelf"), "Shelf")))
		acceptCreate(def.id, testGroupId("Shelf"))

		sync()

		coVerify { serverProjectsApi.createProject("Book", def.id, "sync-1", testGroupId("Shelf")) }
		assertEquals(ProjectBaseline("Book", testGroupId("Shelf")), baselines().projectBaselines[def.id])
	}

	@Test
	fun `a group deleted here moves its projects on the server before the group goes`() = runTest {
		val def = project("Book")
		val gone = ApiGroupDefinition(GroupId("gone"), "Gone")
		stored(
			ProjectsSynchronizationData(
				groupBaselines = mapOf(gone.uuid to GroupBaseline("Gone")),
				projectBaselines = mapOf(def.id to ProjectBaseline("Book", gone.uuid)),
			)
		)
		serverState(projects = setOf(ApiProjectDefinition("Book", def.id, gone.uuid)), groups = setOf(gone))
		coEvery { serverProjectsApi.moveProject(def.id, null, "sync-1") } returns Result.success("ok")
		coEvery { serverProjectsApi.deleteGroup(gone.uuid, "sync-1") } returns Result.success("ok")

		sync()

		coVerifyOrder {
			serverProjectsApi.moveProject(def.id, null, "sync-1")
			serverProjectsApi.deleteGroup(gone.uuid, "sync-1")
		}
		val after = baselines()
		assertTrue(after.groupBaselines.isEmpty())
		assertEquals(ProjectBaseline("Book"), after.projectBaselines[def.id])
	}

	private suspend fun moveOutOfDeletedGroup(): Pair<ProjectId, ApiGroupDefinition> {
		val def = project("Book", group("Shelf"))
		val gone = ApiGroupDefinition(GroupId("gone"), "Gone")
		stored(
			ProjectsSynchronizationData(
				groupBaselines = mapOf(gone.uuid to GroupBaseline("Gone"), testGroupId("Shelf") to GroupBaseline("Shelf")),
				projectBaselines = mapOf(def.id to ProjectBaseline("Book", gone.uuid)),
			)
		)
		serverState(
			projects = setOf(ApiProjectDefinition("Book", def.id, gone.uuid)),
			groups = setOf(gone, ApiGroupDefinition(testGroupId("Shelf"), "Shelf")),
		)
		coEvery { serverProjectsApi.deleteGroup(gone.uuid, "sync-1") } returns Result.success("ok")
		return def.id to gone
	}

	@Test
	fun `a group whose project was refused its move out waits for the next session to be deleted`() = runTest {
		val (id, gone) = moveOutOfDeletedGroup()
		coEvery { serverProjectsApi.moveProject(id, testGroupId("Shelf"), "sync-1") } returnsMany listOf(
			Result.failure(projectSyncInProgress()),
			Result.success("ok"),
		)

		sync()

		coVerify(exactly = 0) { serverProjectsApi.deleteGroup(any(), any()) }
		assertEquals(ProjectBaseline("Book", gone.uuid), baselines().projectBaselines[id])
		assertEquals(GroupBaseline("Gone"), baselines().groupBaselines[gone.uuid])

		sync()

		coVerifyOrder {
			serverProjectsApi.moveProject(id, testGroupId("Shelf"), "sync-1")
			serverProjectsApi.deleteGroup(gone.uuid, "sync-1")
		}
		val after = baselines()
		assertNull(after.groupBaselines[gone.uuid])
		assertEquals(ProjectBaseline("Book", testGroupId("Shelf")), after.projectBaselines[id])
	}

	@Test
	fun `a group whose project failed to move out is not deleted on the server`() = runTest {
		val (id, gone) = moveOutOfDeletedGroup()
		coEvery { serverProjectsApi.moveProject(id, testGroupId("Shelf"), "sync-1") } returns Result.failure(serverError())

		sync()

		coVerify(exactly = 0) { serverProjectsApi.deleteGroup(any(), any()) }
		assertEquals(ProjectBaseline("Book", gone.uuid), baselines().projectBaselines[id])
	}

	@Test
	fun `the final write keeps a failed item's old baseline, updates agreed ones and drops retired ones`() = runTest {
		val failed = project("Failed")
		val agreed = project("Agreed")
		val tombstoned = ProjectId("tombstoned")
		stored(
			ProjectsSynchronizationData(
				projectBaselines = mapOf(
					failed.id to ProjectBaseline("Failed"),
					agreed.id to ProjectBaseline("Old"),
					tombstoned to ProjectBaseline("Tombstoned"),
				),
			)
		)
		coEvery { serverProjectsApi.beginProjectsSync() } returns Result.success(
			BeginProjectsSyncResponse(
				syncId = "sync-1",
				projects = setOf(
					ApiProjectDefinition("Failed Server", failed.id),
					ApiProjectDefinition("Agreed", agreed.id),
				),
				deletedProjects = setOf(tombstoned),
			)
		)
		ffs.createDirectories(root / "Failed Server")

		sync()

		assertEquals(
			mapOf(failed.id to ProjectBaseline("Failed"), agreed.id to ProjectBaseline("Agreed")),
			baselines().projectBaselines,
		)
	}

	@Test
	fun `a group rename made here after a session that failed late is pushed, not reverted`() = runTest {
		val id = testGroupId("Draft")
		group("Draft")
		stored(ProjectsSynchronizationData(groupBaselines = mapOf(id to GroupBaseline("Draft"))))
		serverState(groups = setOf(ApiGroupDefinition(id, "Final")))
		acceptUpserts()
		assertFalse(sync(syncIdeas = { throw IOException("disk full") }))
		repo.renameGroup(groupNamed("Final"), "Revised")

		sync()

		assertEquals(listOf("Revised"), tree().groups.map { it.name })
		coVerify { serverProjectsApi.upsertGroup(ApiGroupDefinition(id, "Revised"), "sync-1") }
	}

	@Test
	fun `a cancelled session stores the baselines it settled and ends its server session`() = runTest {
		val def = project("Old")
		stored(ProjectsSynchronizationData(projectBaselines = mapOf(def.id to ProjectBaseline("Old"))))
		serverState(projects = setOf(ApiProjectDefinition("New", def.id)))

		assertFailsWith<CancellationException> {
			sync(syncIdeas = { throw CancellationException("cancelled") })
		}

		assertEquals("New", repo.findProject(def.id)?.name)
		assertEquals(ProjectBaseline("New"), baselines().projectBaselines[def.id])
		coVerify { serverProjectsApi.endProjectsSync("sync-1") }
	}

	@Test
	fun `a session that fails before the legacy renames are seeded keeps the rename queue`() = runTest {
		val def = project("Local Name")
		group("Unsynced")
		val queued = RenamedProject(def.id, "Local Name")
		stored(ProjectsSynchronizationData(projectsToRename = setOf(queued)))
		serverState(projects = setOf(ApiProjectDefinition("Server Name", def.id)))
		coEvery { serverProjectsApi.upsertGroup(any(), any()) } throws IllegalStateException("boom")

		assertFalse(sync())

		assertEquals(setOf(queued), baselines().projectsToRename)
		assertNull(baselines().projectBaselines[def.id])
		coVerify { serverProjectsApi.endProjectsSync("sync-1") }
	}

	@Test
	fun `a session that fails after seeding the legacy renames stores the seeds and clears the queue`() = runTest {
		val def = project("Local Name")
		stored(ProjectsSynchronizationData(projectsToRename = setOf(RenamedProject(def.id, "Local Name"))))
		serverState(projects = setOf(ApiProjectDefinition("Server Name", def.id)))
		coEvery { serverProjectsApi.renameProject(def.id, "sync-1", "Local Name") } returns Result.failure(serverError())

		assertFalse(sync(syncIdeas = { throw IOException("disk full") }))

		val after = baselines()
		assertTrue(after.projectsToRename.isEmpty())
		assertEquals(ProjectBaseline("Server Name"), after.projectBaselines[def.id])
	}

	@Test
	fun `a failed session keeps the projects resumed since the last completed sync`() = runTest {
		val def = project("Book")
		stored(ProjectsSynchronizationData(resumedProjects = setOf(def.id)))
		serverState(projects = setOf(ApiProjectDefinition("Book", def.id)))

		assertFalse(sync(syncIdeas = { throw IOException("disk full") }))

		assertEquals(setOf(def.id), baselines().resumedProjects)
		assertEquals(ProjectBaseline("Book"), baselines().projectBaselines[def.id])
	}

	@Test
	fun `a dead session stops the account sync at its first refused request`() = runTest {
		val doomed = ProjectId("doomed")
		group("Shelf")
		val def = project("Renamed")
		stored(
			ProjectsSynchronizationData(
				projectsToDelete = setOf(doomed),
				projectBaselines = mapOf(def.id to ProjectBaseline("Original")),
			)
		)
		serverState(projects = setOf(ApiProjectDefinition("Doomed", doomed), ApiProjectDefinition("Original", def.id)))
		coEvery { serverProjectsApi.deleteProject(doomed, "sync-1") } returns Result.failure(sessionGone())
		var ideasRan = false

		val run = loggedSync(syncIdeas = { ideasRan = true; true })

		assertStoppedOnDeadSession(run)
		coVerify(exactly = 0) { serverProjectsApi.upsertGroup(any(), any()) }
		coVerify(exactly = 0) { serverProjectsApi.renameProject(any(), any(), any()) }
		assertFalse(ideasRan)
		assertEquals(setOf(doomed), baselines().projectsToDelete)
	}

	@Test
	fun `a dead session in the group phase stops the sync and keeps the groups it settled`() = runTest {
		val shelf = group("Shelf")
		group("Inner", shelf)
		val def = project("Renamed")
		stored(ProjectsSynchronizationData(projectBaselines = mapOf(def.id to ProjectBaseline("Original"))))
		serverState(projects = setOf(ApiProjectDefinition("Original", def.id)))
		coEvery { serverProjectsApi.upsertGroup(match { it.name == "Shelf" }, "sync-1") } returns
			Result.success(UpsertGroupResponse(testGroupId("Shelf"), alreadyExisted = false))
		coEvery { serverProjectsApi.upsertGroup(match { it.name == "Inner" }, "sync-1") } returns
			Result.failure(sessionGone())

		val run = loggedSync()

		assertStoppedOnDeadSession(run)
		coVerify(exactly = 0) { serverProjectsApi.renameProject(any(), any(), any()) }
		assertEquals(setOf(testGroupId("Shelf")), baselines().groupBaselines.keys)
		assertEquals(ProjectBaseline("Original"), baselines().projectBaselines[def.id])
	}

	@Test
	fun `a dead session reported to a cancelled caller still keeps the groups it settled`() = runTest {
		val shelf = group("Shelf")
		group("Inner", shelf)
		stored(ProjectsSynchronizationData())
		serverState()
		coEvery { serverProjectsApi.upsertGroup(match { it.name == "Shelf" }, "sync-1") } returns
			Result.success(UpsertGroupResponse(testGroupId("Shelf"), alreadyExisted = false))
		coEvery { serverProjectsApi.upsertGroup(match { it.name == "Inner" }, "sync-1") } returns
			Result.failure(sessionGone())

		assertFailsWith<CancellationException> {
			synchronizer().syncProjects(
				onLog = { if (it.level == SyncLogLevel.ERROR) throw CancellationException("cancelled") },
				onUnauthorized = {},
			)
		}

		coVerify(exactly = 1) { serverProjectsApi.endProjectsSync("sync-1") }
		assertEquals(setOf(testGroupId("Shelf")), baselines().groupBaselines.keys)
	}

	@Test
	fun `a dead session in the attribute phase stops the sync and keeps the baselines settled before it`() = runTest {
		group("Shelf")
		val def = project("Renamed")
		project("Fresh")
		stored(ProjectsSynchronizationData(projectBaselines = mapOf(def.id to ProjectBaseline("Original"))))
		serverState(projects = setOf(ApiProjectDefinition("Original", def.id)))
		acceptUpserts()
		coEvery { serverProjectsApi.renameProject(def.id, "sync-1", "Renamed") } returns Result.failure(sessionGone())

		val run = loggedSync()

		assertStoppedOnDeadSession(run)
		coVerify(exactly = 0) { serverProjectsApi.createProject(any(), any(), any(), any()) }
		assertEquals(setOf(testGroupId("Shelf")), baselines().groupBaselines.keys)
		assertEquals(ProjectBaseline("Original"), baselines().projectBaselines[def.id])
	}

	@Test
	fun `a dead session on a rename keeps the baselines of the renames the server already took`() = runTest {
		val shelf = group("Shelf")
		val renamed = project("Alpha")
		val awaitingMove = project("Charlie", shelf)
		val refused = project("Beta")
		stored(
			ProjectsSynchronizationData(
				groupBaselines = mapOf(testGroupId("Shelf") to GroupBaseline("Shelf")),
				projectBaselines = mapOf(
					renamed.id to ProjectBaseline("OldAlpha"),
					awaitingMove.id to ProjectBaseline("OldCharlie"),
					refused.id to ProjectBaseline("OldBeta"),
				),
			)
		)
		serverState(
			projects = setOf(
				ApiProjectDefinition("OldAlpha", renamed.id),
				ApiProjectDefinition("OldCharlie", awaitingMove.id),
				ApiProjectDefinition("OldBeta", refused.id),
			),
			groups = setOf(ApiGroupDefinition(testGroupId("Shelf"), "Shelf")),
		)
		coEvery { serverProjectsApi.renameProject(renamed.id, "sync-1", "Alpha") } returns Result.success("ok")
		coEvery { serverProjectsApi.renameProject(awaitingMove.id, "sync-1", "Charlie") } returns Result.success("ok")
		coEvery { serverProjectsApi.renameProject(refused.id, "sync-1", "Beta") } returns Result.failure(sessionGone())

		val run = loggedSync()

		assertStoppedOnDeadSession(run)
		coVerify(exactly = 0) { serverProjectsApi.moveProject(any(), any(), any()) }
		val after = baselines().projectBaselines
		assertEquals(ProjectBaseline("Alpha"), after[renamed.id])
		assertEquals(ProjectBaseline("OldCharlie"), after[awaitingMove.id])
		assertEquals(ProjectBaseline("OldBeta"), after[refused.id])
	}

	@Test
	fun `a dead session on a move keeps the baselines of the moves the server already took`() = runTest {
		val shelf = group("Shelf")
		val moved = project("Alpha", shelf)
		val refused = project("Beta", shelf)
		stored(
			ProjectsSynchronizationData(
				groupBaselines = mapOf(testGroupId("Shelf") to GroupBaseline("Shelf")),
				projectBaselines = mapOf(moved.id to ProjectBaseline("Alpha"), refused.id to ProjectBaseline("Beta")),
			)
		)
		serverState(
			projects = setOf(ApiProjectDefinition("Alpha", moved.id), ApiProjectDefinition("Beta", refused.id)),
			groups = setOf(ApiGroupDefinition(testGroupId("Shelf"), "Shelf")),
		)
		coEvery { serverProjectsApi.moveProject(moved.id, testGroupId("Shelf"), "sync-1") } returns Result.success("ok")
		coEvery { serverProjectsApi.moveProject(refused.id, testGroupId("Shelf"), "sync-1") } returns
			Result.failure(sessionGone())

		val run = loggedSync()

		assertStoppedOnDeadSession(run)
		val after = baselines().projectBaselines
		assertEquals(ProjectBaseline("Alpha", testGroupId("Shelf")), after[moved.id])
		assertEquals(ProjectBaseline("Beta"), after[refused.id])
	}

	@Test
	fun `a dead session in the ideas phase stops the account sync and fails the ideas`() = runTest {
		group("Shelf")
		serverState()
		acceptUpserts()

		val run = loggedSync(syncIdeas = { throw sessionGone() })

		assertStoppedOnDeadSession(run)
		assertEquals(listOf(false), run.ideasResults)
		assertEquals(setOf(testGroupId("Shelf")), baselines().groupBaselines.keys)
	}

	@Test
	fun `a corrupt sync file starts over and the sync still succeeds`() = runTest {
		val path = accountSyncDatasource.getSyncDataPath().toOkioPath()
		ffs.write(path) { writeUtf8("not json") }
		serverState()

		assertTrue(sync())

		assertEquals(ProjectsSynchronizationData(), baselines())
	}
}
