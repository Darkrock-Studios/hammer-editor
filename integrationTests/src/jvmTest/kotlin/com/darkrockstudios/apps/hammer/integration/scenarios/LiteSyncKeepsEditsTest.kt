package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.common.data.SceneContent
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A new-items-only sync (the widget's quick note) must leave other unsynced edits for the next sync. */
class LiteSyncKeepsEditsTest : RoundTripTestBase() {

	private val project = "lite sync edits"

	@Test
	@Timeout(value = 60)
	fun `a scene edited before a new-items-only sync is uploaded by the next full sync`() = runBlocking {
		val client = newClient(project)
		val scene = assertNotNull(client.sceneEditor.createScene(parent = null, sceneName = "Scene"))
		client.sceneEditor.storeSceneMarkdownRaw(SceneContent(scene, "Original"))
		assertTrue(client.syncNoConflict(), "first sync")
		client.sceneEditor.storeSceneMarkdownRaw(SceneContent(scene, "Edited"))
		client.scope.get<NotesRepository>().createNote("Quick note")

		assertTrue(
			client.synchronizer.sync(
				onProgress = { _, _ -> },
				onLog = { },
				onConflict = { },
				onComplete = { },
				onlyNew = true,
				onUnauthorized = { },
			),
			"new-items-only sync",
		)
		assertTrue(client.syncNoConflict(), "full sync")

		assertEquals("Edited", client.sceneEditor.loadSceneMarkdownRaw(scene))
		assertConverged(project, client)
	}
}
