package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.base.timeline.TimelineKind
import com.darkrockstudios.apps.hammer.common.data.SceneContent
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaRepository
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.ImagesRepository
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournalDatasource
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineRepository
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimelineEventDraft
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.integration.HeadlessClient
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import com.darkrockstudios.apps.hammer.integration.TestImages
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.http.encodedPath
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.IOException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.koin.test.get
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A retried sync must tell the new entities it already uploaded from another device's. */
class RetryAfterFailedUploadTest : RoundTripTestBase() {

	private val project = "retry A"

	@Test
	@Timeout(value = 120)
	fun `a retry doesn't duplicate any type of uploaded entity`() = runBlocking {
		val a = syncedClient()
		val first = assertNotNull(a.sceneEditor.createScene(parent = null, sceneName = "First"))
		a.sceneEditor.storeSceneMarkdownRaw(SceneContent(first, "First"))
		assertNotNull(a.draftRepository.saveDraft(first, "Draft", "First"))
		a.createNotes("Note")
		a.scope.get<EncyclopediaRepository>().apply {
			ensureEntriesLoaded()
			createEntry("Hero", EntryType.PERSON, "brave", emptySet())
		}
		a.scope.get<TimeLineRepository>().apply {
			initialize()
			createEvent(content = "event", label = null)
		}
		assertNotNull(a.scope.get<ImagesRepository>().create("Map", TestImages.png(), "png").image)
		assertNotNull(a.sceneEditor.createScene(parent = null, sceneName = "Last"))
		failing("/upload_entity/7") { assertFalse(a.syncNoConflict()) }
		assertEquals((1..6).toSet(), serverEntityHashes(project).keys)
		val b = downloadOnSecondDevice(a)

		a.sceneEditor.storeSceneMarkdownRaw(SceneContent(first, "First, edited"))
		assertTrue(a.syncNoConflict(), "A retries")
		assertTrue(b.syncNoConflict(), "B downloads the rest")

		assertEquals((1..7).toSet(), serverEntityHashes(project).keys)
		assertEquals("First, edited", b.sceneEditor.loadSceneMarkdownRaw(first))
		assertConverged(project, a, b)
		assertResyncSilent(a)
	}

	@Test
	@Timeout(value = 60)
	fun `a new-items-only retry doesn't duplicate a note whose upload response was lost`() = runBlocking {
		val a = syncedClient()
		a.createNotes("First")
		failing("/upload_entity/1", responseOnly = true) { assertFalse(a.syncOnlyNew()) }
		val b = downloadOnSecondDevice(a)

		assertTrue(a.syncOnlyNew(), "A retries")

		assertEquals(mapOf(1 to "First"), a.notes())
		assertConverged(project, a, b)
	}

	@Test
	@Timeout(value = 60)
	fun `a retry doesn't duplicate an uploaded note that was re-IDed`() = runBlocking {
		val a = syncedClient()
		a.createNotes("First", "Second")
		takeIdsOnServer(project, 2)
		failing("/upload_entity/4") { assertFalse(a.syncNoConflict()) }
		val b = downloadOnSecondDevice(a)

		assertTrue(a.syncNoConflict(), "A retries")
		assertTrue(b.syncNoConflict(), "B downloads the rest")

		assertEquals(mapOf(3 to "First", 4 to "Second"), a.notes())
		assertConverged(project, a, b)
	}

	@Test
	@Timeout(value = 60)
	fun `a retry deletes an uploaded note that was deleted before it`() = runBlocking {
		val a = syncedClient()
		a.createNotes("First", "Second")
		failing("/upload_entity/2") { assertFalse(a.syncNoConflict()) }
		assertEquals(setOf(1), serverEntityHashes(project).keys)
		a.scope.get<NotesRepository>().deleteNote(1)

		assertTrue(a.syncNoConflict(), "A retries")
		val b = downloadOnSecondDevice(a)

		assertEquals(mapOf(2 to "Second"), a.notes())
		assertEquals(mapOf(2 to "Second"), b.notes())
		assertConverged(project, a, b)
	}

	@Test
	@Timeout(value = 60)
	fun `another device's note doesn't replace one a failed sync uploaded`() = runBlocking {
		val a = syncedClient()
		val b = secondDeviceFor(a, "retry B")
		b.createNotes("Theirs")
		a.createNotes("First", "Second")
		failing("/upload_entity/2") { assertFalse(a.syncNoConflict()) }

		assertTrue(b.syncNoConflict(), "B re-IDs its note")
		assertEquals(mapOf(1 to "First", 2 to "Theirs"), b.notes())
		assertTrue(a.syncNoConflict(), "A retries")
		assertTrue(b.syncNoConflict(), "B downloads the rest")

		assertEquals(mapOf(1 to "First", 2 to "Theirs", 3 to "Second"), a.notes())
		assertConverged(project, a, b)
	}

	@Test
	@Timeout(value = 60)
	fun `an uploaded note deleted before the retry doesn't take another device's with it`() = runBlocking {
		val a = syncedClient()
		val b = secondDeviceFor(a, "retry B")
		b.createNotes("Theirs")
		a.createNotes("First", "Second")
		failing("/upload_entity/2") { assertFalse(a.syncNoConflict()) }
		assertTrue(b.syncNoConflict(), "B re-IDs its note")
		a.scope.get<NotesRepository>().deleteNote(1)

		assertTrue(a.syncNoConflict(), "A retries")
		assertTrue(b.syncNoConflict(), "B downloads A's note")

		assertEquals(setOf("Theirs", "Second"), a.notes().values.toSet())
		assertConverged(project, a, b)
	}

	@Test
	@Timeout(value = 60)
	fun `a retry uploads a note that failed even if the journal doesn't list it as new`() = runBlocking {
		val a = syncedClient()
		a.createNotes("First", "Second", "Third")
		// The rebuilt journal lists nothing as new.
		get<FileSystem>().delete(a.projectDef.path.toOkioPath() / SyncJournalDatasource.SYNC_FILE_NAME)
		failing("/upload_entity/1") { assertFalse(a.syncNoConflict()) }
		assertEquals(setOf(2, 3), serverEntityHashes(project).keys)

		assertTrue(a.syncNoConflict(), "A retries")

		assertEquals(setOf(1, 2, 3), serverEntityHashes(project).keys)
		assertConverged(project, a)
	}

	@Test
	@Timeout(value = 60)
	fun `a retry doesn't duplicate a scene whose folder failed to upload`() = runBlocking {
		val a = syncedClient()
		uploadSceneWithoutItsFolder(a)

		assertTrue(a.syncNoConflict(), "A retries")
		val b = downloadOnSecondDevice(a)

		assertEquals(listOf("Child"), a.scenesIn("Folder"))
		assertEquals(listOf("Child"), b.scenesIn("Folder"))
		assertEquals(2, serverEntityHashes(project).size)
		assertConverged(project, a, b)
	}

	@Test
	@Timeout(value = 60)
	fun `a new-items-only retry doesn't duplicate a scene whose folder failed to upload`() = runBlocking {
		val a = syncedClient()
		uploadSceneWithoutItsFolder(a)

		assertTrue(a.syncOnlyNew(), "A retries")
		assertTrue(a.syncNoConflict(), "A syncs in full")
		val b = downloadOnSecondDevice(a)

		assertEquals(listOf("Child"), b.scenesIn("Folder"))
		assertEquals(2, serverEntityHashes(project).size)
		assertConverged(project, a, b)
	}

	@Test
	@Timeout(value = 60)
	fun `a failed check stops the sync before any re-ID`() = runBlocking {
		val a = syncedClient()
		a.createNotes("First", "Second")
		takeIdsOnServer(project, 2)

		failing("/download_entity/2") { assertFalse(a.syncNoConflict()) }
		assertEquals(mapOf(1 to "First", 2 to "Second"), a.notes())

		assertTrue(a.syncNoConflict(), "A retries")
		assertEquals(mapOf(3 to "First", 4 to "Second"), a.notes())
		assertConverged(project, a)
	}

	@Test
	@Timeout(value = 60)
	fun `a first sync keeps another device's placement that looks the same as its own`() = runBlocking {
		val a = syncedClient()
		val b = secondDeviceFor(a, "retry B")
		a.createPlacedScene("Ours")
		b.createPlacedScene("Theirs")
		assertEquals(a.events(), b.events(), "The placements should look the same")
		assertTrue(b.syncNoConflict(), "B uploads its scene and placement")

		assertTrue(a.syncNoConflict(), "A syncs for the first time since")
		assertTrue(b.syncNoConflict(), "B downloads A's scene and placement")

		assertEquals(listOf("Ours", "Theirs"), b.placedSceneTexts())
	}

	@Test
	@Timeout(value = 60)
	fun `a retry leaves an uploaded scene in its folder when another device renamed the folder`() = runBlocking {
		val a = syncedClient()
		val b = renameUploadedFolderElsewhere(a)

		assertTrue(a.syncNoConflict(), "A retries")
		assertTrue(b.syncNoConflict(), "B downloads the rest")

		assertEquals(listOf("Child"), b.scenesIn("Renamed"))
	}

	@Test
	@Timeout(value = 60)
	fun `a retry cancelled after re-IDing a renamed folder still leaves its scene there`() = runBlocking {
		val a = syncedClient()
		val b = renameUploadedFolderElsewhere(a)
		a.syncCancelledWhen { a.sceneEditor.getSceneItemFromId(1) == null }

		assertTrue(a.syncNoConflict(), "A retries again")
		assertTrue(b.syncNoConflict(), "B downloads the rest")

		assertEquals(listOf("Child"), b.scenesIn("Renamed"))
	}

	@Test
	@Timeout(value = 60)
	fun `a retry doesn't duplicate an edited note whose second upload's response was lost`() = runBlocking {
		val a = syncedClient()
		a.createNotes("First", "Second")
		failing("/upload_entity/2") { assertFalse(a.syncNoConflict()) }
		val b = downloadOnSecondDevice(a)
		a.scope.get<NotesRepository>().apply {
			updateNote(assertNotNull(getNoteById(1)).note.copy(content = "First, edited"))
		}
		failing("/upload_entity/1", responseOnly = true) { assertFalse(a.syncNoConflict()) }

		assertTrue(a.syncNoConflict(), "A retries")
		assertTrue(b.syncNoConflict(), "B downloads the rest")

		assertEquals(mapOf(1 to "First, edited", 2 to "Second"), a.notes())
		assertConverged(project, a, b)
	}

	@Test
	@Timeout(value = 60)
	fun `a new note still uploads when the server can't read its entity with the same id`() = runBlocking {
		val a = syncedClient()
		val b = secondDeviceFor(a, "retry B")
		assertNotNull(b.sceneEditor.createScene(parent = null, sceneName = "Unreadable"))
		assertTrue(b.syncNoConflict(), "B uploads its scene")
		makeUnreadableOnServer(1)
		a.createNotes("Ours")

		assertTrue(a.syncNoConflict(), "A syncs despite the unreadable scene")

		assertEquals(mapOf(2 to "Ours"), a.notes())
		assertEquals(setOf(1, 2), serverEntityHashes(project).keys)
	}

	private suspend fun syncedClient(): HeadlessClient =
		newClient(project).also { assertTrue(it.syncNoConflict(), "A syncs the empty project") }

	private suspend fun downloadOnSecondDevice(a: HeadlessClient): HeadlessClient =
		secondDeviceFor(a, "retry B").also { b -> assertTrue(b.syncNoConflict(), "B downloads") }

	/** [a] creates folder 1 with scene 2 in it, and only the scene uploads. */
	private suspend fun uploadSceneWithoutItsFolder(a: HeadlessClient) {
		val folder = assertNotNull(a.sceneEditorService.createGroup(parent = null, groupName = "Folder"))
		assertNotNull(a.sceneEditor.createScene(parent = folder, sceneName = "Child"))
		failing("/upload_entity/1") { assertFalse(a.syncNoConflict()) }
		assertEquals(setOf(2), serverEntityHashes(project).keys)
	}

	/** [a] uploads folder 1 and its scene 2 in a sync that then fails; the returned device renames the folder. */
	private suspend fun renameUploadedFolderElsewhere(a: HeadlessClient): HeadlessClient {
		val folder = assertNotNull(a.sceneEditorService.createGroup(parent = null, groupName = "Folder"))
		assertNotNull(a.sceneEditor.createScene(parent = folder, sceneName = "Child"))
		a.createNotes("Last")
		failing("/upload_entity/3") { assertFalse(a.syncNoConflict()) }

		val b = downloadOnSecondDevice(a)
		val folderOnB = assertNotNull(b.sceneEditor.getSceneItemFromId(folder.id))
		assertTrue(b.sceneEditorService.renameScene(folderOnB, "Renamed"))
		assertTrue(b.syncNoConflict(), "B uploads the rename")
		return b
	}

	/** Fails requests to [path] during [block]: before they are sent, or once answered if [responseOnly]. */
	private suspend fun failing(path: String, responseOnly: Boolean = false, block: suspend () -> Unit) {
		var active = true
		get<HttpClient>().plugin(HttpSend).intercept { request ->
			val fail = active && request.url.encodedPath.endsWith(path)
			if (fail && !responseOnly) throw IOException("Request failed")
			execute(request).also { if (fail) throw IOException("Response lost") }
		}
		block()
		active = false
	}

	private suspend fun HeadlessClient.syncOnlyNew(): Boolean = synchronizer.sync(
		onProgress = { _, _ -> },
		onLog = { },
		onConflict = { },
		onComplete = { },
		onlyNew = true,
		onUnauthorized = { },
	)

	private suspend fun HeadlessClient.createNotes(vararg contents: String) =
		contents.forEach { scope.get<NotesRepository>().createNote(it) }

	private suspend fun HeadlessClient.notes(): Map<Int, String> =
		scope.get<NotesRepository>().loadNotesImperative().associate { it.note.id to it.note.content }

	/** Creates a scene containing [text], and a timeline placement that doesn't include it. */
	private suspend fun HeadlessClient.createPlacedScene(text: String) {
		val scene = assertNotNull(sceneEditor.createScene(parent = null, sceneName = "Battle"))
		sceneEditor.storeSceneMarkdownRaw(SceneContent(scene, text))
		scope.get<TimeLineRepository>().createEvent(
			TimelineEventDraft(kind = TimelineKind.SCENE, subject = scene.id, cachedTitle = scene.name)
		)
	}

	private suspend fun HeadlessClient.placedSceneTexts(): List<String> = events().map {
		val scene = assertNotNull(sceneEditor.getSceneItemFromId(assertNotNull(it.subject)))
		sceneEditor.loadSceneMarkdownRaw(scene)
	}.sorted()

	private fun HeadlessClient.scenesIn(folderName: String): List<String> =
		sceneEditorService.getSceneTree().single { it.value.name == folderName }.children.map { it.value.name }

	private fun makeUnreadableOnServer(id: Int) {
		val projectId = assertNotNull(serverNumericProjectIdFor(project))
		// Neither valid Base64 nor JSON, so it can't be read whether or not it's encrypted.
		database().execute("UPDATE story_entity SET content = '!' WHERE project_id = $projectId AND id = $id;")
	}
}
