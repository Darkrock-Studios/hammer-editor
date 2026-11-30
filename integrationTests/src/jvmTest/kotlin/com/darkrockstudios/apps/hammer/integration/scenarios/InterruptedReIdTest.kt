package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ApiSceneType
import com.darkrockstudios.apps.hammer.common.data.SceneContent
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A sync that stops after a re-ID must leave the entity recorded as new under its new id. */
class InterruptedReIdTest : RoundTripTestBase() {

	@Test
	@Timeout(value = 60)
	fun `another device taking the new id doesn't overwrite the re-IDed scene`() = runBlocking {
		val project = "interrupted reid"
		val client = newClient(project)
		assertTrue(client.syncNoConflict(), "initial sync")
		val (first, second) = listOf("First", "Second").map { name ->
			val scene = assertNotNull(client.sceneEditor.createScene(parent = null, sceneName = name))
			client.sceneEditor.storeSceneMarkdownRaw(SceneContent(scene, name))
			scene
		}
		takeIdsOnServer(project, second.id)
		client.syncCancelledWhen { client.sceneEditor.getSceneItemFromId(first.id) == null }
		val newId = second.id + 1
		assertEquals("First", client.sceneEditor.getSceneItemFromId(newId)?.name)

		seedServerEntity(
			assertNotNull(serverNumericProjectIdFor(project)),
			ApiProjectEntity.SceneEntity(
				id = newId,
				sceneType = ApiSceneType.Scene,
				order = 2,
				name = "Theirs",
				path = listOf(0),
				content = "Theirs",
			),
		)
		takeIdsOnServer(project, newId)
		assertTrue(client.syncNoConflict(), "the next sync")

		val texts = client.sceneEditor.getScenes().associate { it.name to client.sceneEditor.loadSceneMarkdownRaw(it) }
		assertEquals(mapOf("First" to "First", "Second" to "Second", "Theirs" to "Theirs"), texts)
		assertConverged(project, client)
		assertResyncSilent(client)
	}
}
