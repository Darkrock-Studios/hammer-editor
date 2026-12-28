package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.common.data.SceneContent
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.e2e.util.E2eTestData
import com.darkrockstudios.apps.hammer.integration.HeadlessClient
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Entities whose ids the journal lists as deleted. Versions that ignored the journal while signed out
 * could give a deleted id to a new entity.
 */
class ReusedDeletedIdSyncTest : RoundTripTestBase() {

	private suspend fun HeadlessClient.scene(name: String, text: String, parent: SceneItem? = null): SceneItem {
		val scene = assertNotNull(sceneEditor.createScene(parent = parent, sceneName = name))
		sceneEditor.storeSceneMarkdownRaw(SceneContent(scene, text))
		return scene
	}

	private suspend fun HeadlessClient.allText(): Set<String> =
		clientEntityHashes(this).keys
			.mapNotNull { sceneEditor.getSceneItemFromId(it) }
			.filter { it.type == SceneItem.Type.Scene }
			.map { sceneEditor.loadSceneMarkdownRaw(it) }
			.toSet()

	/** Leaves the journal as it is when [ids] were deleted and then reused without being recorded. */
	private suspend fun HeadlessClient.journalAsDeleted(vararg ids: Int, restored: Boolean = false) {
		scope.get<SyncJournal>().update {
			it.copy(
				newIds = it.newIds - ids.toSet(),
				dirty = it.dirty.filter { entry -> entry.id !in ids },
				syncedHashes = it.syncedHashes - ids.toSet(),
				deletedIds = it.deletedIds + ids.toSet(),
				lastId = maxOf(it.lastId, ids.max()),
				verifyAllEntities = restored,
			)
		}
	}

	private fun serverId(project: String): Long = assertNotNull(serverNumericProjectIdFor(project))

	private suspend fun syncedClient(project: String): HeadlessClient {
		val client = newClient(project)
		client.scene("Synced", "synced")
		assertTrue(client.sync())
		return client
	}

	@Test
	@Timeout(60)
	fun `a scene uploads when the server also has its id as deleted`() = runBlocking {
		val project = "reused tombstoned"
		val client = syncedClient(project)
		val reused = client.scene("Reused", "reused")
		client.journalAsDeleted(reused.id)
		takeIdsOnServer(project, reused.id)
		seedServerEntityDeletion(serverId(project), reused.id.toLong())

		assertTrue(client.syncNoConflict())

		assertEquals(setOf("synced", "reused"), client.allText())
		assertConverged(project, client)
		assertResyncSilent(client)
	}

	@Test
	@Timeout(60)
	fun `a scene uploads when the server has never seen its id`() = runBlocking {
		val project = "reused unknown"
		val client = syncedClient(project)
		val reused = client.scene("Reused", "reused")
		client.journalAsDeleted(reused.id)

		assertTrue(client.syncNoConflict())

		assertEquals(setOf("synced", "reused"), client.allText())
		assertConverged(project, client)
		assertResyncSilent(client)
	}

	@Test
	@Timeout(60)
	fun `a scene in a restored project uploads when the server has never seen its id`() = runBlocking {
		val project = "reused restored"
		val client = syncedClient(project)
		val reused = client.scene("Reused", "reused")
		client.journalAsDeleted(reused.id, restored = true)

		assertTrue(client.syncNoConflict())

		assertEquals(setOf("synced", "reused"), client.allText())
		assertConverged(project, client)
	}

	@Test
	@Timeout(60)
	fun `a scene uploads and the deleted one it took the id of is deleted`() = runBlocking {
		val project = "reused pending delete"
		val client = syncedClient(project)
		val reused = client.scene("Reused", "reused")
		client.journalAsDeleted(reused.id)
		takeIdsOnServer(project, reused.id)
		seedServerEntity(serverId(project), E2eTestData.createTestScene(id = reused.id).copy(content = "deleted"))

		assertTrue(client.syncNoConflict())

		assertEquals(setOf("synced", "reused"), client.allText())
		assertFalse(reused.id in serverEntityHashes(project))
		assertConverged(project, client)
	}

	@Test
	@Timeout(60)
	fun `a group uploads with the scene in it`() = runBlocking {
		val project = "reused group"
		val client = syncedClient(project)
		val group = assertNotNull(client.sceneEditor.createGroup(parent = null, groupName = "Group"))
		val inside = client.scene("Inside", "inside", parent = group)
		client.journalAsDeleted(group.id, inside.id)
		takeIdsOnServer(project, inside.id)
		seedServerEntityDeletion(serverId(project), group.id.toLong())
		seedServerEntityDeletion(serverId(project), inside.id.toLong())

		assertTrue(client.syncNoConflict())

		assertEquals(setOf("synced", "inside"), client.allText())
		assertConverged(project, client)
		assertResyncSilent(client)
	}

	@Test
	@Timeout(60)
	fun `a group uploads when the scene in it has already synced`() = runBlocking {
		val project = "reused group synced scene"
		val client = syncedClient(project)
		val group = assertNotNull(client.sceneEditor.createGroup(parent = null, groupName = "Group"))
		client.scene("Inside", "inside", parent = group)
		assertTrue(client.sync())
		client.journalAsDeleted(group.id)
		database().execute("DELETE FROM story_entity WHERE project_id = ${serverId(project)} AND id = ${group.id};")
		seedServerEntityDeletion(serverId(project), group.id.toLong())

		assertTrue(client.syncNoConflict())

		assertEquals(setOf("synced", "inside"), client.allText())
		assertConverged(project, client)
		assertResyncSilent(client)
	}
}
