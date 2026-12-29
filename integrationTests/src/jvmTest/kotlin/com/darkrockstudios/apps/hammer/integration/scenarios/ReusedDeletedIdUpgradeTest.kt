package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.common.data.SceneContent
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.migrator.Migration6_7
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.e2e.util.E2eTestData
import com.darkrockstudios.apps.hammer.integration.HeadlessClient
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.koin.test.get
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Projects upgraded with entities whose ids the journal lists as deleted. Versions that ignored the
 * journal while signed out could give a deleted id to a new entity.
 */
class ReusedDeletedIdUpgradeTest : RoundTripTestBase() {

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

	/** Restarts the app in the version that has the migration. */
	private suspend fun upgrade(client: HeadlessClient): HeadlessClient {
		client.close()
		get<Migration6_7>().migrate(client.projectDef)
		return reopen(client)
	}

	private fun HeadlessClient.assertInsideGroup() {
		val inside = assertNotNull(sceneEditor.rawTree.root().find { it.name == "Inside" })
		assertEquals("Group", inside.parent?.value?.name)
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

		val upgraded = upgrade(client)
		assertTrue(upgraded.syncNoConflict())

		assertEquals(setOf("synced", "reused"), upgraded.allText())
		assertConverged(project, upgraded)
		assertResyncSilent(upgraded)
	}

	@Test
	@Timeout(60)
	fun `a scene uploads when the server has never seen its id`() = runBlocking {
		val project = "reused unknown"
		val client = syncedClient(project)
		val reused = client.scene("Reused", "reused")
		client.journalAsDeleted(reused.id)

		val upgraded = upgrade(client)
		assertTrue(upgraded.syncNoConflict())

		assertEquals(setOf("synced", "reused"), upgraded.allText())
		assertConverged(project, upgraded)
		assertResyncSilent(upgraded)
	}

	@Test
	@Timeout(60)
	fun `a scene in a restored project uploads when the server has never seen its id`() = runBlocking {
		val project = "reused restored"
		val client = syncedClient(project)
		val reused = client.scene("Reused", "reused")
		client.journalAsDeleted(reused.id, restored = true)

		val upgraded = upgrade(client)
		assertTrue(upgraded.syncNoConflict())

		assertEquals(setOf("synced", "reused"), upgraded.allText())
		assertConverged(project, upgraded)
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

		val upgraded = upgrade(client)
		assertTrue(upgraded.syncNoConflict())

		assertEquals(setOf("synced", "reused"), upgraded.allText())
		assertFalse(reused.id in serverEntityHashes(project))
		assertConverged(project, upgraded)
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

		val upgraded = upgrade(client)
		assertTrue(upgraded.syncNoConflict())

		assertEquals(setOf("synced", "inside"), upgraded.allText())
		upgraded.assertInsideGroup()
		assertConverged(project, upgraded)
		assertResyncSilent(upgraded)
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

		val upgraded = upgrade(client)
		assertTrue(upgraded.syncNoConflict())

		assertEquals(setOf("synced", "inside"), upgraded.allText())
		upgraded.assertInsideGroup()
		assertConverged(project, upgraded)
		assertResyncSilent(upgraded)
	}

	@Test
	@Timeout(60)
	fun `a scene uploads with its group when another device deleted the group`() = runBlocking {
		val project = "reused in deleted group"
		val client = syncedClient(project)
		val group = assertNotNull(client.sceneEditor.createGroup(parent = null, groupName = "Group"))
		assertTrue(client.sync())
		val inside = client.scene("Inside", "inside", parent = group)
		client.journalAsDeleted(inside.id)
		takeIdsOnServer(project, inside.id)
		database().execute("DELETE FROM story_entity WHERE project_id = ${serverId(project)} AND id = ${group.id};")
		seedServerEntityDeletion(serverId(project), group.id.toLong())
		seedServerEntityDeletion(serverId(project), inside.id.toLong())

		val upgraded = upgrade(client)
		assertTrue(upgraded.syncNoConflict())

		assertEquals(setOf("synced", "inside"), upgraded.allText())
		upgraded.assertInsideGroup()
		assertConverged(project, upgraded)
		assertResyncSilent(upgraded)
	}

	@Test
	@Timeout(60)
	fun `another device's scene is kept when it replaced the deleted one`() = runBlocking {
		val project = "reused replaced"
		val client = syncedClient(project)
		val reused = client.scene("Reused", "reused")
		client.journalAsDeleted(reused.id)
		// A sync that didn't finish uploaded the deleted scene, so its hash was kept with the deletion.
		client.scope.get<SyncJournal>().recordSyncedHash(reused.id, "hash-of-the-deleted-scene")
		takeIdsOnServer(project, reused.id)
		seedServerEntity(serverId(project), E2eTestData.createTestScene(id = reused.id).copy(content = "other device"))

		val upgraded = upgrade(client)
		assertTrue(upgraded.syncNoConflict())
		assertEquals(setOf("synced", "reused", "other device"), upgraded.allText())
		// Fitting both into the scene order renumbers one, which the next sync uploads.
		assertTrue(upgraded.syncNoConflict())
		assertConverged(project, upgraded)
	}

	@Test
	@Timeout(60)
	fun `a scene uploads with the draft of it that has already synced`() = runBlocking {
		val project = "reused with draft"
		val client = syncedClient(project)
		val reused = client.scene("Reused", "reused")
		val draft = assertNotNull(client.draftRepository.saveDraft(reused, "Draft", "draft text"))
		assertTrue(client.sync())
		client.journalAsDeleted(reused.id)
		database().execute("DELETE FROM story_entity WHERE project_id = ${serverId(project)} AND id = ${reused.id};")
		seedServerEntityDeletion(serverId(project), reused.id.toLong())

		val upgraded = upgrade(client)
		assertTrue(upgraded.syncNoConflict())

		val synced = assertNotNull(upgraded.draftRepository.getDraftDef(draft.id))
		assertEquals("Reused", upgraded.sceneEditor.getSceneItemFromId(synced.sceneId)?.name)
		assertEquals("draft text", upgraded.draftRepository.loadDraftContent(synced))
		assertConverged(project, upgraded)
		assertResyncSilent(upgraded)
	}

	@Test
	@Timeout(60)
	fun `another device moves its copy of the draft to the scene's new id`() = runBlocking {
		val project = "reused with draft elsewhere"
		val client = syncedClient(project)
		val reused = client.scene("Reused", "reused")
		val draft = assertNotNull(client.draftRepository.saveDraft(reused, "Draft", "draft text"))
		assertTrue(client.sync())
		val other = secondDeviceFor(client, "$project b")
		assertTrue(other.sync())
		client.journalAsDeleted(reused.id)
		database().execute("DELETE FROM story_entity WHERE project_id = ${serverId(project)} AND id = ${reused.id};")
		seedServerEntityDeletion(serverId(project), reused.id.toLong())

		val upgraded = upgrade(client)
		assertTrue(upgraded.syncNoConflict())
		assertTrue(other.syncNoConflict())

		val copies = other.draftRepository.getAllDrafts().filter { it.id == draft.id }
		assertEquals(listOf("Reused"), copies.map { other.sceneEditor.getSceneItemFromId(it.sceneId)?.name })
		assertConverged(project, upgraded, other)
	}
}
