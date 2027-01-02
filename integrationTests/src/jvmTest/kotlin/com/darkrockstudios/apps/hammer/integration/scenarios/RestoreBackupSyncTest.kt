package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.base.board.BoardProps
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectTheme
import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.ProjectMetadata
import com.darkrockstudios.apps.hammer.common.data.ClientResult
import com.darkrockstudios.apps.hammer.common.data.SceneContent
import com.darkrockstudios.apps.hammer.common.data.projectbackup.BackupRestoreResult
import com.darkrockstudios.apps.hammer.common.data.projectbackup.ProjectBackupDef
import com.darkrockstudios.apps.hammer.common.data.projectbackup.ProjectBackupService
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataRepository
import com.darkrockstudios.apps.hammer.common.data.projectmetadata.ProjectMetadataDatasource
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.ProjectSyncToggle
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.InitialSyncOperationState
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournalDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.ProjectNeedsAccountSyncException
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.e2e.util.E2eTestData
import com.darkrockstudios.apps.hammer.integration.HeadlessClient
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.koin.test.get
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A backup carries the sync journal from when it was taken, so after a restore the journal
 * describes the server as it was then. The first sync after a restore must conflict-check the
 * restored content against the server: neither the server's newer copy nor the restored one may
 * silently win. The board layout is the exception: the restored one wins on every device.
 */
class RestoreBackupSyncTest : RoundTripTestBase() {

	private suspend fun restore(client: HeadlessClient, backup: ProjectBackupDef): HeadlessClient {
		client.close()
		assertEquals(BackupRestoreResult.Restored, get<ProjectBackupService>().restoreBackup(backup, client.projectDef.path))
		return reopen(client)
	}

	private suspend fun HeadlessClient.writeScene(id: Int, markdown: String) {
		sceneEditor.storeSceneMarkdownRaw(SceneContent(requireNotNull(sceneEditor.getSceneItemFromId(id)), markdown))
	}

	private suspend fun HeadlessClient.syncRecordingConflict(): Boolean {
		var conflicted = false
		assertTrue(sync(resolveConflict = { entity -> conflicted = true; entity }), "sync should complete")
		return conflicted
	}

	/**
	 * Loses the project's `project.toml` and heals the folder at startup, under an id the server never
	 * saw. A rebuilt project comes up with sync off, so the user turns it back on.
	 */
	private suspend fun healUnderFreshId(client: HeadlessClient) {
		client.close()
		get<FileSystem>().delete(client.projectPath / ProjectMetadata.FILENAME)
		val repository = get<ProjectsRepository>()
		repository.healUnmarkedProjectDirectories()
		val healed = requireNotNull(repository.getProjects().find { it.path == client.projectDef.path })
		assertFalse(repository.isSyncEnabled(healed), "a healed folder should come up with sync off")
		assertEquals(ProjectSyncToggle.Result.Done, get<ProjectSyncToggle>().turnOn(healed))
	}

	/** Account sync adopts the same-named server project's id for the closed [client], which then reopens. */
	private suspend fun adoptByAccountSync(client: HeadlessClient, project: String): HeadlessClient {
		assertNotEquals(serverProjectId(project), localId(client), "the local id should be one the server never saw")
		assertTrue(accountSync(), "account sync should succeed")
		assertEquals(serverProjectId(project), localId(client), "account sync should adopt the server project's id")
		return reopen(client)
	}

	private fun localId(client: HeadlessClient): ProjectId =
		get<ProjectMetadataDatasource>().loadProjectId(client.projectDef.path)

	private fun serverProjectId(name: String): ProjectId = ProjectId(
		requireNotNull(database().serverDatabase.projectQueries.findProjectByName(userId, name).executeAsOneOrNull()).uuid
	)

	private fun serverProjects(): Map<String, String> =
		database().serverDatabase.projectQueries.getProjects(userId).executeAsList().associate { it.name to it.uuid }

	/** Runs a project sync that must fail, returning why. */
	private suspend fun HeadlessClient.projectSyncFailure(): Throwable? {
		val result = synchronizer.execute(
			InitialSyncOperationState(onlyNew = false),
			onProgress = { _, _ -> },
			onLog = { },
			onConflict = { error("unexpected conflict") },
			onComplete = { },
		)
		return assertIs<ClientResult.Failure<*>>(result, "project sync should fail").exception
	}

	@Test
	@Timeout(value = 60)
	fun `a scene the server moved on from conflicts instead of reverting the restore`() = runBlocking {
		val project = "restore server newer"
		val client = newClient(project)
		val scene = assertNotNull(client.sceneEditor.createScene(parent = null, sceneName = "Scene"))
		client.writeScene(scene.id, "backed up")
		assertTrue(client.sync())
		val backup = assertNotNull(get<ProjectBackupService>().createBackup(client.projectDef))

		// Work after the backup reaches the server.
		client.writeScene(scene.id, "after the backup")
		assertTrue(client.sync())

		val restored = restore(client, backup)
		assertTrue(restored.syncRecordingConflict(), "the server's newer copy must not silently replace the restore")
	}

	@Test
	@Timeout(value = 60)
	fun `a restored edit conflicts with a newer server copy instead of overwriting it`() = runBlocking {
		val project = "restore local edit"
		val client = newClient(project)
		val scene = assertNotNull(client.sceneEditor.createScene(parent = null, sceneName = "Scene"))
		client.writeScene(scene.id, "v1")
		assertTrue(client.sync())

		client.writeScene(scene.id, "unsynced edit in the backup")
		val backup = assertNotNull(get<ProjectBackupService>().createBackup(client.projectDef))

		mutateServerEntity(
			requireNotNull(serverNumericProjectIdFor(project)),
			E2eTestData.createTestScene(id = scene.id).copy(content = "another device's version"),
		)

		val restored = restore(client, backup)
		assertTrue(restored.syncRecordingConflict(), "the restored edit must not silently overwrite the server")
	}

	@Test
	@Timeout(value = 60)
	fun `a backup from before the first sync conflicts with the newer server copy`() = runBlocking {
		val project = "restore no journal"
		val client = newClient(project)
		val scene = assertNotNull(client.sceneEditor.createScene(parent = null, sceneName = "Scene"))
		client.writeScene(scene.id, "backed up")
		assertTrue(client.sync())

		// Stand in for a backup taken before the project ever synced: it carries no journal.
		val fileSystem = get<FileSystem>()
		val journal = client.projectDef.path.toOkioPath() / SyncJournalDatasource.SYNC_FILE_NAME
		val aside = journal.parent!! / "sync.json.aside"
		fileSystem.atomicMove(journal, aside)
		val backup = assertNotNull(get<ProjectBackupService>().createBackup(client.projectDef))
		fileSystem.atomicMove(aside, journal)

		client.writeScene(scene.id, "after the backup")
		assertTrue(client.sync())

		val restored = restore(client, backup)
		assertTrue(restored.syncRecordingConflict(), "the server's copy must not silently replace the restore")
	}

	@Test
	@Timeout(value = 60)
	fun `a restore the server never moved past resyncs without a conflict`() = runBlocking {
		val project = "restore unchanged"
		val client = newClient(project)
		val scene = assertNotNull(client.sceneEditor.createScene(parent = null, sceneName = "Scene"))
		client.writeScene(scene.id, "backed up")
		assertTrue(client.sync())
		val backup = assertNotNull(get<ProjectBackupService>().createBackup(client.projectDef))

		val restored = restore(client, backup)
		assertTrue(restored.syncNoConflict())
		assertEquals(
			"backed up",
			restored.sceneEditor.loadSceneMarkdownRaw(requireNotNull(restored.sceneEditor.getSceneItemFromId(scene.id))),
		)
		assertConverged(project, restored)
	}

	@Test
	@Timeout(value = 60)
	fun `a restore under a fresh id that adopts the same-named server project still conflicts`() = runBlocking {
		val project = "restore adopt by name"
		val client = newClient(project)
		val scene = assertNotNull(client.sceneEditor.createScene(parent = null, sceneName = "Scene"))
		client.writeScene(scene.id, "backed up")
		assertTrue(client.sync())
		val backup = assertNotNull(get<ProjectBackupService>().createBackup(client.projectDef))

		client.writeScene(scene.id, "after the backup")
		assertTrue(client.sync())

		// No live project at the target, so the restore mints a fresh id.
		client.close()
		get<FileSystem>().delete(client.projectPath / ProjectMetadata.FILENAME)
		assertEquals(BackupRestoreResult.Restored, get<ProjectBackupService>().restoreBackup(backup, client.projectDef.path))

		val restored = adoptByAccountSync(client, project)
		assertTrue(restored.syncRecordingConflict(), "the restore must not silently overwrite the server")
	}

	@Test
	@Timeout(value = 60)
	fun `a healed folder that adopts the same-named server project conflicts with its newer copy`() = runBlocking {
		val project = "heal adopt by name"
		val client = newClient(project)
		val scene = assertNotNull(client.sceneEditor.createScene(parent = null, sceneName = "Scene"))
		client.writeScene(scene.id, "v1")
		assertTrue(client.sync())

		client.writeScene(scene.id, "unsynced local edit")
		mutateServerEntity(
			requireNotNull(serverNumericProjectIdFor(project)),
			E2eTestData.createTestScene(id = scene.id).copy(content = "another device's version"),
		)

		healUnderFreshId(client)
		val healed = adoptByAccountSync(client, project)
		assertTrue(healed.syncRecordingConflict(), "the healed copy must not silently overwrite the server")
	}

	@Test
	@Timeout(value = 60)
	fun `a healed folder's pending edit uploads to the same-named server project without a conflict`() = runBlocking {
		val project = "heal adopt pending edit"
		val client = newClient(project)
		val scene = assertNotNull(client.sceneEditor.createScene(parent = null, sceneName = "Scene"))
		client.writeScene(scene.id, "v1")
		assertTrue(client.sync())
		client.writeScene(scene.id, "unsynced local edit")

		healUnderFreshId(client)
		val healed = adoptByAccountSync(client, project)
		assertTrue(healed.syncNoConflict())
		assertEquals(
			"unsynced local edit",
			healed.sceneEditor.loadSceneMarkdownRaw(requireNotNull(healed.sceneEditor.getSceneItemFromId(scene.id))),
		)
		assertConverged(project, healed)
	}

	@Test
	@Timeout(value = 60)
	fun `project sync leaves a healed folder's id to account sync`() = runBlocking {
		val project = "heal needs account sync"
		val client = newClient(project)
		val scene = assertNotNull(client.sceneEditor.createScene(parent = null, sceneName = "Scene"))
		client.writeScene(scene.id, "v1")
		assertTrue(client.sync())
		client.writeScene(scene.id, "unsynced local edit")

		healUnderFreshId(client)
		val healed = reopen(client)
		val healedId = localId(healed)
		val serverProjects = serverProjects()
		val serverHashes = serverEntityHashes(project)

		assertIs<ProjectNeedsAccountSyncException>(healed.projectSyncFailure())
		assertEquals(healedId, localId(healed))
		assertEquals(serverProjects, serverProjects())
		assertEquals(serverHashes, serverEntityHashes(project))

		healed.close()
		val adopted = adoptByAccountSync(healed, project)
		assertTrue(adopted.syncNoConflict())
		assertEquals(
			"unsynced local edit",
			adopted.sceneEditor.loadSceneMarkdownRaw(requireNotNull(adopted.sceneEditor.getSceneItemFromId(scene.id))),
		)
		assertConverged(project, adopted)
	}

	/** Two synced devices, [a] and [b], and a [backup] of [a]'s boards and notes. */
	private class BackedUpBoards(
		val a: HeadlessClient,
		val b: HeadlessClient,
		val backup: ProjectBackupDef,
		/** On the Plot board. */
		val placed: Int,
		/** Red, and on the Ideas board. */
		val colored: Int,
		/** On no board, without a color. */
		val plain: Int,
	)

	private suspend fun backUpBoards(project: String): BackedUpBoards {
		val a = newClient(project)
		a.setBoard(PLOT, "Plot")
		a.setBoard(IDEAS, "Ideas")
		val placed = a.createNote("Placed")
		a.setProperty(placed, BoardProps.place(PLOT), "0,0,0")
		val colored = a.createNote("Colored")
		a.setProperty(colored, BoardProps.COLOR, "red")
		a.setProperty(colored, BoardProps.place(IDEAS), "2,2,0")
		val plain = a.createNote("Plain")
		assertTrue(a.syncNoConflict(), "A uploads the project")
		val b = secondDeviceFor(a, "$project B")
		assertTrue(b.syncNoConflict(), "B downloads the project")
		val backup = assertNotNull(get<ProjectBackupService>().createBackup(a.projectDef))
		return BackedUpBoards(a, b, backup, placed, colored, plain)
	}

	@ParameterizedTest
	@ValueSource(booleans = [false, true])
	@Timeout(value = 60)
	fun `a restored layout reaches a second device`(interrupted: Boolean) = runBlocking {
		val project = "restore layout"
		with(backUpBoards(project)) {
			a.setBoard(PLOT, "Renamed")
			a.setBoard(IDEAS, null)
			a.setProperty(placed, BoardProps.place(PLOT), "5,5,0")
			a.setProperty(colored, BoardProps.COLOR, "blue")
			a.setProperty(colored, BoardProps.place(IDEAS), null)
			a.setProperty(plain, BoardProps.COLOR, "green")
			a.setProperty(plain, BoardProps.place(PLOT), "1,1,0")
			assertTrue(a.syncNoConflict(), "A uploads the changes")
			assertTrue(b.syncNoConflict(), "B downloads the changes")

			val restored = restore(a, backup)
			if (interrupted) failing("/upload_entity/$placed") { assertFalse(restored.syncNoConflict()) }
			assertEquals(emptyList(), restored.syncResolvingProjectData())
			assertEquals(emptyList(), b.syncResolvingProjectData())
			assertEquals(emptyList(), restored.syncResolvingProjectData(), "takes the server's additions to its bags")

			for (device in listOf(restored, b)) {
				assertEquals(mapOf<String, String?>(PLOT to "Plot", IDEAS to "Ideas"), device.boards())
				assertEquals(mapOf<String, String?>(BoardProps.place(PLOT) to "0,0,0"), device.bag(placed))
				assertEquals(
					mapOf<String, String?>(BoardProps.COLOR to "red", BoardProps.place(IDEAS) to "2,2,0"),
					device.bag(colored),
				)
				// Added since the backup, so kept.
				assertEquals(
					mapOf<String, String?>(BoardProps.COLOR to "green", BoardProps.place(PLOT) to "1,1,0"),
					device.bag(plain),
				)
			}
			assertConverged(project, restored, b)
			assertResyncMovesNothing(restored)
			assertResyncMovesNothing(b)
		}
	}

	@Test
	@Timeout(value = 60)
	fun `a board and a note added since the backup stay`() = runBlocking {
		val project = "restore keeps additions"
		with(backUpBoards(project)) {
			val newBoard = "8c9d0e1f"
			a.setBoard(newBoard, "New")
			a.setProperty(placed, BoardProps.place(newBoard), "3,3,0")
			val newNote = a.createNote("New")
			a.setProperty(newNote, BoardProps.COLOR, "teal")
			a.setProperty(newNote, BoardProps.place(PLOT), "4,4,0")
			assertTrue(a.syncNoConflict(), "A uploads the additions")

			val restored = restore(a, backup)
			assertEquals(emptyList(), restored.syncResolvingProjectData())
			assertEquals(emptyList(), b.syncResolvingProjectData())
			assertEquals(emptyList(), restored.syncResolvingProjectData(), "takes the server's additions to its bags")

			for (device in listOf(restored, b)) {
				assertEquals(mapOf<String, String?>(PLOT to "Plot", IDEAS to "Ideas", newBoard to "New"), device.boards())
				assertEquals(
					mapOf<String, String?>(BoardProps.place(PLOT) to "0,0,0", BoardProps.place(newBoard) to "3,3,0"),
					device.bag(placed),
				)
				assertEquals(
					mapOf<String, String?>(BoardProps.COLOR to "teal", BoardProps.place(PLOT) to "4,4,0"),
					device.bag(newNote),
				)
			}
			assertConverged(project, restored, b)
			assertResyncMovesNothing(restored)
			assertResyncMovesNothing(b)
		}
	}

	@Test
	@Timeout(value = 60)
	fun `a card moved after the restore wins`() = runBlocking {
		val project = "restore then move"
		with(backUpBoards(project)) {
			val restored = restore(a, backup)
			b.setProperty(placed, BoardProps.place(PLOT), "9,9,0")
			b.setProperty(plain, BoardProps.COLOR, "violet")
			b.setBoard(PLOT, "Renamed")
			assertTrue(b.syncNoConflict(), "B uploads what it changed after the restore")

			assertEquals(emptyList(), restored.syncResolvingProjectData())
			assertEquals(emptyList(), b.syncResolvingProjectData())
			assertEquals(emptyList(), restored.syncResolvingProjectData(), "takes the server's changes to its bags")

			for (device in listOf(restored, b)) {
				assertEquals(mapOf<String, String?>(PLOT to "Renamed", IDEAS to "Ideas"), device.boards())
				assertEquals(mapOf<String, String?>(BoardProps.place(PLOT) to "9,9,0"), device.bag(placed))
				assertEquals(mapOf<String, String?>(BoardProps.COLOR to "violet"), device.bag(plain))
			}
			assertConverged(project, restored, b)
			assertResyncMovesNothing(restored)
			assertResyncMovesNothing(b)
		}
	}

	@Test
	@Timeout(value = 60)
	fun `restored settings still conflict with newer server settings`() = runBlocking {
		val backedUp = ProjectTheme(primary = "#3A5A40", secondary = "#DAD7CD")
		val newer = ProjectTheme(primary = "#6B2737", secondary = "#F2E3BC")
		val a = newClient("restore settings")
		a.setBoard(PLOT, "Plot")
		a.scope.get<ProjectDataRepository>().updateData { it.copy(theme = backedUp) }
		assertTrue(a.syncNoConflict(), "A uploads its settings")
		val backup = assertNotNull(get<ProjectBackupService>().createBackup(a.projectDef))
		a.setBoard(PLOT, "Renamed")
		a.scope.get<ProjectDataRepository>().updateData { it.copy(theme = newer) }
		assertTrue(a.syncNoConflict(), "A uploads its newer settings")

		val restored = restore(a, backup)
		val conflict = restored.syncResolvingProjectData().single()

		assertEquals(backedUp, conflict.local.theme)
		assertEquals(newer, conflict.server.theme)
		assertEquals(backedUp, restored.projectData().theme)
		assertEquals(mapOf<String, String?>(PLOT to "Plot"), restored.boards())
		assertResyncMovesNothing(restored)
	}

	private companion object {
		const val PLOT = "0a1b2c3d"
		const val IDEAS = "4e5f6a7b"
	}
}
