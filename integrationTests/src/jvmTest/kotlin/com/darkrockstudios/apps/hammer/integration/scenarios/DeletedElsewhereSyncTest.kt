package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.common.data.SceneContent
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.projectbackup.BackupRestoreResult
import com.darkrockstudios.apps.hammer.common.data.projectbackup.ProjectBackupService
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.e2e.util.E2eTestData
import com.darkrockstudios.apps.hammer.integration.HeadlessClient
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.koin.test.get
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Entities the server has deleted that this device still holds. */
class DeletedElsewhereSyncTest : RoundTripTestBase() {

	private suspend fun HeadlessClient.scene(name: String, text: String, parent: SceneItem? = null): SceneItem {
		val scene = assertNotNull(sceneEditor.createScene(parent = parent, sceneName = name))
		sceneEditor.storeSceneMarkdownRaw(SceneContent(scene, text))
		return scene
	}

	private suspend fun HeadlessClient.group(name: String, parent: SceneItem? = null): SceneItem =
		assertNotNull(sceneEditor.createGroup(parent = parent, groupName = name))

	private suspend fun HeadlessClient.item(id: Int): SceneItem? = sceneEditor.getSceneItemFromId(id)

	private suspend fun HeadlessClient.scenes(): List<SceneItem> =
		clientEntityHashes(this).keys.mapNotNull { item(it) }

	private suspend fun HeadlessClient.sceneText(): Set<String> = scenes()
		.filter { it.type == SceneItem.Type.Scene }
		.map { sceneEditor.loadSceneMarkdownRaw(it) }
		.toSet()

	private fun deleteOnServer(project: String, vararg ids: Int) {
		val projectId = assertNotNull(serverNumericProjectIdFor(project))
		ids.forEach { id ->
			database().execute("DELETE FROM story_entity WHERE project_id = $projectId AND id = $id;")
			seedServerEntityDeletion(projectId, id.toLong())
		}
	}

	@Test
	@Timeout(60)
	fun `a restored scene deleted since the backup is kept`() = runBlocking {
		val project = "deleted restore"
		var client = newClient(project)
		client.scene("Kept", "kept")
		val scene = client.scene("Restored", "restored")
		assertTrue(client.sync())
		val backup = assertNotNull(get<ProjectBackupService>().createBackup(client.projectDef))
		assertTrue(client.sceneEditor.deleteScene(assertNotNull(client.item(scene.id))))
		assertTrue(client.sync())

		client.close()
		assertEquals(BackupRestoreResult.Restored, get<ProjectBackupService>().restoreBackup(backup, client.projectDef.path))
		client = reopen(client)

		assertTrue(client.syncNoConflict())
		assertEquals(setOf("kept", "restored"), client.sceneText())
		assertConverged(project, client)
		assertResyncSilent(client)
	}

	@Test
	@Timeout(60)
	fun `a restored group deleted with its scenes is kept with them inside it`() = runBlocking {
		val project = "deleted restore group"
		var client = newClient(project)
		val group = client.group("Chapter")
		val scene = client.scene("Restored", "restored", group)
		assertTrue(client.sync())
		val backup = assertNotNull(get<ProjectBackupService>().createBackup(client.projectDef))
		deleteOnServer(project, group.id, scene.id)

		client.close()
		assertEquals(BackupRestoreResult.Restored, get<ProjectBackupService>().restoreBackup(backup, client.projectDef.path))
		client = reopen(client)

		assertTrue(client.syncNoConflict())
		val restoredGroup = client.scenes().single { it.type == SceneItem.Type.Group }
		val restoredScene = client.scenes().single { it.type == SceneItem.Type.Scene }
		assertEquals(listOf(0, restoredGroup.id), client.sceneEditor.getPathSegments(restoredScene))
		assertConverged(project, client)
	}

	@Test
	@Timeout(60)
	fun `nested groups another device deleted are deleted with their scenes`() = runBlocking {
		val project = "deleted groups"
		val client = newClient(project)
		client.scene("Kept", "kept")
		val outer = client.group("Outer")
		val inner = client.group("Inner", outer)
		val scene = client.scene("Doomed", "doomed", inner)
		assertTrue(client.sync())
		deleteOnServer(project, outer.id, inner.id, scene.id)

		assertTrue(client.syncNoConflict())
		assertNull(client.item(outer.id))
		assertNull(client.item(inner.id))
		assertEquals(setOf("kept"), client.sceneText())
		assertConverged(project, client)
	}

	@Test
	@Timeout(60)
	fun `a deleted group holding a new scene is kept for it`() = runBlocking {
		val project = "deleted group new scene"
		val client = newClient(project)
		val group = client.group("Chapter")
		val doomed = client.scene("Doomed", "doomed", group)
		assertTrue(client.sync())
		client.scene("New", "new", assertNotNull(client.item(group.id)))
		deleteOnServer(project, group.id, doomed.id)

		assertTrue(client.syncNoConflict())
		assertEquals(setOf("new"), client.sceneText())
		val keptGroup = client.scenes().single { it.type == SceneItem.Type.Group }
		val newScene = client.scenes().single { it.type == SceneItem.Type.Scene }
		assertEquals(listOf(0, keptGroup.id), client.sceneEditor.getPathSegments(newScene))
		assertConverged(project, client)
		assertResyncSilent(client)

		val other = secondDeviceFor(client, "$project B")
		assertTrue(other.syncNoConflict())
		assertConverged(project, client, other)
	}

	@Test
	@Timeout(60)
	fun `a deleted group whose scene was moved out is deleted once the scene has left`() = runBlocking {
		val project = "deleted group moved scene"
		val client = newClient(project)
		val group = client.group("Chapter")
		val scene = client.scene("Moved", "moved", group)
		assertTrue(client.sync())

		mutateServerEntity(
			assertNotNull(serverNumericProjectIdFor(project)),
			E2eTestData.createTestScene(id = scene.id).copy(content = "moved", path = listOf(0)),
		)
		deleteOnServer(project, group.id)

		assertTrue(client.syncNoConflict())
		assertNull(client.item(group.id))
		assertEquals(listOf(0), client.sceneEditor.getPathSegments(assertNotNull(client.item(scene.id))))
		// Removing the group renumbers the scene, which the next sync uploads.
		assertTrue(client.syncNoConflict())
		assertConverged(project, client)
	}

	@Test
	@Timeout(60)
	fun `a group an earlier version failed to delete is kept for a new scene`() = runBlocking {
		val project = "lingering group"
		val client = newClient(project)
		client.scene("Kept", "kept")
		val group = client.group("Chapter")
		assertTrue(client.sync())
		deleteOnServer(project, group.id)
		// The failed delete was still recorded as done.
		client.scope.get<SyncJournal>().update { it.copy(deletedIds = it.deletedIds + group.id) }
		client.scene("New", "new", assertNotNull(client.item(group.id)))

		assertTrue(client.syncNoConflict())
		val keptGroup = client.scenes().single { it.type == SceneItem.Type.Group }
		assertNotEquals(group.id, keptGroup.id)
		assertEquals(setOf("kept", "new"), client.sceneText())
		assertConverged(project, client)
	}

	@Test
	@Timeout(60)
	fun `an empty group an earlier version failed to delete is deleted`() = runBlocking {
		val project = "lingering empty group"
		val client = newClient(project)
		client.scene("Kept", "kept")
		val group = client.group("Chapter")
		assertTrue(client.sync())
		deleteOnServer(project, group.id)
		client.scope.get<SyncJournal>().update { it.copy(deletedIds = it.deletedIds + group.id) }

		assertTrue(client.syncNoConflict())
		assertNull(client.item(group.id))
		assertConverged(project, client)
	}

	@Test
	@Timeout(60)
	fun `a scene deleted after a first sync stopped partway stays deleted`() = runBlocking {
		val project = "stopped first sync"
		val client = newClient(project)
		val doomed = client.scene("Doomed", "doomed")
		client.scene("Kept", "kept")
		client.scene("Last", "last")
		assertTrue(client.sync())

		val other = secondDeviceFor(client, "$project B")
		other.syncCancelledWhen { doomed.id in other.scope.get<SyncJournal>().loadSyncData().syncedHashes }
		assertNotNull(other.item(doomed.id))
		assertTrue(client.sceneEditor.deleteScene(assertNotNull(client.item(doomed.id))))
		assertTrue(client.sync())

		assertTrue(other.syncNoConflict())
		assertEquals(setOf("kept", "last"), other.sceneText())
	}
}
