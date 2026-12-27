package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.common.data.SceneContent
import com.darkrockstudios.apps.hammer.integration.HeadlessClient
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.koin.test.get
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Files under a pre-v3 name, and everything in a folder with one, are ignored: sync must leave them alone. */
class OldNamedFilesSyncTest : RoundTripTestBase() {

	private fun read(path: Path) = get<FileSystem>().read(path) { readUtf8() }

	private fun HeadlessClient.write(relative: String, text: String): Path {
		val path = projectPath / relative
		get<FileSystem>().createDirectories(path.parent!!)
		get<FileSystem>().write(path) { writeUtf8(text) }
		return path
	}

	@Test
	@Timeout(value = 60)
	fun `a synced scene moved into an old-named folder keeps its text and downloads again`() = runBlocking {
		val project = "old folder"
		val a = newClient(project)
		val scene = assertNotNull(a.sceneEditor.createScene(parent = null, sceneName = "Scene"))
		a.sceneEditor.storeSceneMarkdownRaw(SceneContent(scene, "server text"))
		assertTrue(a.syncNoConflict())
		a.close()
		val fileSystem = get<FileSystem>()
		val file = fileSystem.list(a.projectPath / "scenes").single { it.name.endsWith("~${scene.id}.md") }
		fileSystem.delete(file)
		val hidden = a.write("scenes/5-Old Part-99/${file.name}", "newer local text")
		val fresh = a.write("scenes/5-Old Part-99/1~Fresh~40.md", "never uploaded")

		val b = reopen(a)
		assertTrue(b.syncNoConflict())
		assertTrue(b.syncNoConflict())

		assertEquals("newer local text", read(hidden))
		assertEquals("never uploaded", read(fresh))
		val visible = assertNotNull(b.sceneEditor.getSceneItemFromId(scene.id))
		assertEquals("server text", b.sceneEditor.loadSceneMarkdownRaw(visible))
		assertEquals(setOf(scene.id), serverEntityHashes(project).keys)
	}

	@Test
	@Timeout(value = 60)
	fun `old-named files are neither uploaded nor changed`() = runBlocking {
		val project = "old files"
		val a = newClient(project)
		val first = assertNotNull(a.sceneEditor.createScene(parent = null, sceneName = "First"))
		a.close()
		val ignored = listOf(
			"scenes/0-First-${first.id}.md",
			"scenes/3-Lost-40.md",
			"scenes/.archived/Gone-41.md",
			"scenes/.drafts/${first.id}/${first.id}-42-Take-1700000000.md",
			"encyclopedia/person/person-43-Bob.toml",
		).map { a.write(it, "ignored") }

		val b = reopen(a)
		assertNotNull(b.sceneEditor.createScene(parent = null, sceneName = "Second"))
		b.sceneEditor.cleanupSceneOrder()
		assertTrue(b.syncNoConflict())
		assertTrue(b.syncNoConflict())

		ignored.forEach { assertEquals("ignored", read(it), it.name) }
		assertEquals(2, serverEntityHashes(project).size)
	}
}
