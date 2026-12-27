package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.common.data.SceneContent
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournalDatasource
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.e2e.util.E2eTestData
import com.darkrockstudios.apps.hammer.integration.HeadlessClient
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.koin.test.get
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Work done after removing the server from a project that has synced, then synced after signing in again. */
class SignedOutWorkSyncTest : RoundTripTestBase() {

	private suspend fun HeadlessClient.scene(name: String, text: String, parent: SceneItem? = null): SceneItem {
		val scene = assertNotNull(sceneEditor.createScene(parent = parent, sceneName = name))
		sceneEditor.storeSceneMarkdownRaw(SceneContent(scene, text))
		return scene
	}

	private suspend fun HeadlessClient.write(id: Int, text: String) =
		sceneEditor.storeSceneMarkdownRaw(SceneContent(assertNotNull(sceneEditor.getSceneItemFromId(id)), text))

	private suspend fun HeadlessClient.text(id: Int): String? =
		sceneEditor.getSceneItemFromId(id)?.let { sceneEditor.loadSceneMarkdownRaw(it) }

	private suspend fun HeadlessClient.allText(): Set<String> =
		clientEntityHashes(this).keys.mapNotNull { text(it) }.toSet()

	/** Syncs, returning how many conflicts it raised. The local side wins each. */
	private suspend fun HeadlessClient.syncCountingConflicts(): Int {
		var conflicts = 0
		assertTrue(sync(resolveConflict = { conflicts++; it }), "sync should complete")
		return conflicts
	}

	private suspend fun signOut(client: HeadlessClient): HeadlessClient {
		client.close()
		get<GlobalSettingsStore>().deleteServerSettings()
		get<ProjectsRepository>().clearAllSyncBaselines()
		return reopen(client)
	}

	private suspend fun signIn(client: HeadlessClient): HeadlessClient {
		client.close()
		get<GlobalSettingsStore>().updateServerSettings(makeServerSettings())
		get<ProjectsRepository>().clearAllSyncBaselines()
		return reopen(client)
	}

	private fun serverId(project: String): Long = assertNotNull(serverNumericProjectIdFor(project))

	private fun deleteOnServer(project: String, id: Int) {
		database().execute("DELETE FROM story_entity WHERE project_id = ${serverId(project)} AND id = $id;")
		seedServerEntityDeletion(serverId(project), id.toLong())
	}

	@Test
	@Timeout(60)
	fun `a new scene survives when another device used and deleted its id`() = runBlocking {
		val project = "signed out tombstone"
		var client = newClient(project)
		client.scene("Synced", "synced")
		assertTrue(client.sync())

		client = signOut(client)
		val offline = client.scene("Offline", "written signed out")
		takeIdsOnServer(project, offline.id)
		deleteOnServer(project, offline.id)

		client = signIn(client)
		assertTrue(client.syncNoConflict())
		assertEquals(setOf("synced", "written signed out"), client.allText())
		assertConverged(project, client)
		assertResyncSilent(client)
	}

	@Test
	@Timeout(60)
	fun `a new scene survives after a failed sign-in dropped the server`() = runBlocking {
		val project = "failed sign in"
		var client = newClient(project)
		client.scene("Synced", "synced")
		assertTrue(client.sync())

		// A failed sign-in deletes the server settings and nothing else.
		get<GlobalSettingsStore>().deleteServerSettings()
		val offline = client.scene("Offline", "written signed out")
		takeIdsOnServer(project, offline.id)
		deleteOnServer(project, offline.id)

		client = signIn(client)
		assertTrue(client.syncNoConflict())
		assertEquals(setOf("synced", "written signed out"), client.allText())
		assertConverged(project, client)
	}

	@Test
	@Timeout(60)
	fun `a new scene survives a deleted id above the server's last id`() = runBlocking {
		val project = "signed out high tombstone"
		var client = newClient(project)
		client.scene("Synced", "synced")
		assertTrue(client.sync())

		client = signOut(client)
		val offline = client.scene("Offline", "written signed out")
		deleteOnServer(project, offline.id)

		client = signIn(client)
		assertTrue(client.syncNoConflict())
		assertEquals(setOf("synced", "written signed out"), client.allText())
		assertConverged(project, client)
	}

	@Test
	@Timeout(60)
	fun `a new scene and another device's entity with its id are both kept`() = runBlocking {
		val project = "signed out live clash"
		var client = newClient(project)
		client.scene("Synced", "synced")
		assertTrue(client.sync())

		client = signOut(client)
		val offline = client.scene("Offline", "written signed out")
		takeIdsOnServer(project, offline.id)
		seedServerEntity(serverId(project), E2eTestData.createTestScene(id = offline.id).copy(content = "other device"))

		client = signIn(client)
		assertTrue(client.syncNoConflict())
		assertEquals(setOf("synced", "written signed out", "other device"), client.allText())
		// Fitting both into the scene order renumbers one, which the next sync uploads.
		assertTrue(client.syncNoConflict())
		assertConverged(project, client)
	}

	@Test
	@Timeout(60)
	fun `a new scene the journal never recorded survives`() = runBlocking {
		val project = "signed out unrecorded"
		var client = newClient(project)
		client.scene("Synced", "synced")
		assertTrue(client.sync())

		client = signOut(client)
		val fileSystem = get<FileSystem>()
		val journal = client.projectDef.path.toOkioPath() / SyncJournalDatasource.SYNC_FILE_NAME
		val before = fileSystem.read(journal) { readUtf8() }
		val offline = client.scene("Offline", "written signed out")
		// What a version that journaled nothing while signed out leaves behind.
		fileSystem.write(journal) { writeUtf8(before) }
		takeIdsOnServer(project, offline.id)
		deleteOnServer(project, offline.id)

		client = signIn(client)
		assertTrue(client.syncNoConflict())
		assertEquals(setOf("synced", "written signed out"), client.allText())
		assertConverged(project, client)
	}

	@Test
	@Timeout(60)
	fun `an edit uploads without a conflict when the server has not changed`() = runBlocking {
		val project = "signed out edit"
		var client = newClient(project)
		val scene = client.scene("Synced", "v1")
		assertTrue(client.sync())

		client = signOut(client)
		client.write(scene.id, "edited signed out")

		client = signIn(client)
		assertEquals(0, client.syncCountingConflicts())
		assertEquals("edited signed out", client.text(scene.id))
		assertConverged(project, client)
	}

	@Test
	@Timeout(60)
	fun `an edit conflicts with another device's edit`() = runBlocking {
		val project = "signed out edit clash"
		var client = newClient(project)
		val scene = client.scene("Synced", "v1")
		assertTrue(client.sync())

		client = signOut(client)
		client.write(scene.id, "edited signed out")
		mutateServerEntity(serverId(project), E2eTestData.createTestScene(id = scene.id).copy(content = "other device"))

		client = signIn(client)
		assertEquals(1, client.syncCountingConflicts())
	}

	@Test
	@Timeout(60)
	fun `an untouched scene takes another device's edit without a conflict`() = runBlocking {
		val project = "signed out untouched"
		var client = newClient(project)
		val scene = client.scene("Synced", "v1")
		assertTrue(client.sync())

		client = signOut(client)
		mutateServerEntity(serverId(project), E2eTestData.createTestScene(id = scene.id).copy(content = "other device"))

		client = signIn(client)
		assertEquals(0, client.syncCountingConflicts())
		assertEquals("other device", client.text(scene.id))
	}

	@Test
	@Timeout(60)
	fun `a deletion reaches the server`() = runBlocking {
		val project = "signed out delete"
		var client = newClient(project)
		client.scene("Kept", "kept")
		val doomed = client.scene("Doomed", "doomed")
		assertTrue(client.sync())

		client = signOut(client)
		assertTrue(client.sceneEditor.deleteScene(assertNotNull(client.sceneEditor.getSceneItemFromId(doomed.id))))

		client = signIn(client)
		assertTrue(client.syncNoConflict())
		assertEquals(setOf("kept"), client.allText())
		assertFalse(doomed.id in serverEntityHashes(project))
	}

	@Test
	@Timeout(60)
	fun `a synced scene another device deleted is still deleted`() = runBlocking {
		val project = "signed out deleted elsewhere"
		var client = newClient(project)
		client.scene("Kept", "kept")
		val doomed = client.scene("Doomed", "doomed")
		assertTrue(client.sync())

		client = signOut(client)
		deleteOnServer(project, doomed.id)

		client = signIn(client)
		assertTrue(client.syncNoConflict())
		assertNull(client.sceneEditor.getSceneItemFromId(doomed.id))
		assertEquals(setOf("kept"), client.allText())
	}
}
