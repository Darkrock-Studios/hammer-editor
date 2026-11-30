package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.common.data.SceneContent
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaRepository
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.ImagesRepository
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineRepository
import com.darkrockstudios.apps.hammer.integration.HeadlessClient
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import com.darkrockstudios.apps.hammer.integration.TestImages
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.http.encodedPath
import kotlinx.coroutines.runBlocking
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
	fun `a retry keeps both notes when another device replaced the uploaded one`() = runBlocking {
		val a = syncedClient()
		val b = secondDeviceFor(a, "retry B")
		b.createNotes("Theirs")
		a.createNotes("First", "Second")
		failing("/upload_entity/2") { assertFalse(a.syncNoConflict()) }
		assertTrue(b.syncNoConflict(), "B uploads over A's note")

		assertTrue(a.syncNoConflict(), "A retries")
		assertTrue(b.syncNoConflict(), "B downloads A's notes")

		assertEquals(mapOf(1 to "Theirs", 2 to "Second", 3 to "First"), a.notes())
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

	private suspend fun syncedClient(): HeadlessClient =
		newClient(project).also { assertTrue(it.syncNoConflict(), "A syncs the empty project") }

	/** The second sync raises the server's last id to cover what the first one downloaded. */
	private suspend fun downloadOnSecondDevice(a: HeadlessClient): HeadlessClient =
		secondDeviceFor(a, "retry B").also { b -> repeat(2) { assertTrue(b.syncNoConflict()) } }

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
}
