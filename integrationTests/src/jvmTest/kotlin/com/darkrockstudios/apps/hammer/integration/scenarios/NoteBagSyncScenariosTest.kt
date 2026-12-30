package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.base.board.BoardDef
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectTheme
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataRepository
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.ProjectSyncOutcome
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.SyncAccountListener
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.SyncAccountUseCase
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogMessage
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers.ClientNoteSynchronizer
import com.darkrockstudios.apps.hammer.integration.HeadlessClient
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.http.encodedPath
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okio.IOException
import okio.Path.Companion.toPath
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.koin.test.get
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** A note's property bag between two devices: it syncs beside the text, and never raises a conflict. */
class NoteBagSyncScenariosTest : RoundTripTestBase() {

	private val project = "note bag A"

	@Test
	@Timeout(value = 60)
	fun `a card moved on one device reaches the other`() = runBlocking {
		val (a, b, note) = twoDevicesWithNote()

		a.setProperty(note, "color", "teal")
		assertTrue(a.syncNoConflict(), "A pushes the bag")
		assertTrue(b.syncNoConflict(), "B downloads the bag")

		assertEquals(mapOf<String, String?>("color" to "teal"), b.bag(note))
		assertConverged(project, a, b)
		assertResyncMovesNothing(b)
		assertResyncMovesNothing(a)
	}

	@ParameterizedTest
	@ValueSource(booleans = [true, false])
	@Timeout(value = 60)
	fun `both bags survive a text conflict whichever side is picked`(pickLocal: Boolean) = runBlocking {
		val (a, b, note) = twoDevicesWithNote()
		a.setProperty(note, "color", "teal")
		a.editText(note, "From A")
		assertTrue(a.syncNoConflict(), "A pushes")
		b.setProperty(note, "place:0a1b2c3d", "1,2,0")
		b.editText(note, "From B")
		val local = b.scope.get<ClientNoteSynchronizer>().createEntityForId(note)

		assertTrue(b.sync(resolveConflict = { server -> if (pickLocal) local else server }), "B resolves")
		assertTrue(b.syncNoConflict(), "B sends or fetches what its choice left out")
		assertTrue(a.syncNoConflict(), "A catches up")

		val both = mapOf<String, String?>("color" to "teal", "place:0a1b2c3d" to "1,2,0")
		assertEquals(both, a.bag(note))
		assertEquals(both, b.bag(note))
		assertEquals(if (pickLocal) "From B" else "From A", a.text(note))
		assertConverged(project, a, b)
		assertResyncMovesNothing(a)
		assertResyncMovesNothing(b)
	}

	@Test
	@Timeout(value = 60)
	fun `a bag changed while its note is transferred or in conflict is not lost`() = runBlocking {
		val (a, b, note) = twoDevicesWithNote()
		a.setProperty(note, "color", "teal")

		beforeSending("/download_entity/$note") { a.setProperty(note, "during", "download") }
		assertTrue(a.syncNoConflict(), "A syncs its bag")
		a.setProperty(note, "k", "v")
		beforeSending("/upload_entity/$note") { a.setProperty(note, "during", "upload") }
		assertTrue(a.syncNoConflict(), "A syncs its bag again")
		assertTrue(a.syncNoConflict(), "A sends what the upload missed")
		assertTrue(b.syncNoConflict(), "B downloads")
		assertEquals(mapOf<String, String?>("color" to "teal", "k" to "v", "during" to "upload"), b.bag(note))

		a.editText(note, "From A")
		assertTrue(a.syncNoConflict(), "A pushes its text")
		b.editText(note, "From B")
		assertTrue(b.sync(resolveConflict = { server ->
			runBlocking { b.setProperty(note, "during", "conflict") }
			server
		}), "B resolves")
		assertTrue(b.syncNoConflict(), "B sends the change made during the conflict")
		assertTrue(a.syncNoConflict(), "A downloads it")

		assertEquals("conflict", a.bag(note)["during"])
		assertEquals("conflict", b.bag(note)["during"])
		assertResyncMovesNothing(a)
		assertResyncMovesNothing(b)
	}

	@Test
	@Timeout(value = 60)
	fun `a card move the server did not take keeps the project in need of a sync`() = runBlocking {
		val (a, b, note) = twoDevicesWithNote()
		val journal = a.scope.get<SyncJournal>()
		a.setProperty(note, "color", "teal")

		failing("/upload_entity/$note") { assertTrue(a.syncNoConflict(), "A syncs without its bag") }
		assertTrue(journal.needsSync())
		assertNull(journal.loadSyncData().cachedProjectHash)

		assertTrue(a.syncNoConflict(), "A pushes its bag")
		assertFalse(journal.needsSync())
		assertTrue(b.syncNoConflict(), "B downloads the bag")
		assertEquals(mapOf<String, String?>("color" to "teal"), b.bag(note))
	}

	@Test
	@Timeout(value = 60)
	fun `text edited while a bag syncs is not replaced by the server's`() = runBlocking {
		val (a, b, note) = twoDevicesWithNote()
		a.setProperty(note, "color", "teal")

		beforeSending("/download_entity/$note") { a.editText(note, "Edited during the sync") }
		assertTrue(a.syncNoConflict(), "A syncs its bag")
		assertEquals("Edited during the sync", a.text(note))

		assertTrue(a.syncNoConflict(), "A syncs its text")
		assertTrue(b.syncNoConflict(), "B downloads both")
		assertEquals("Edited during the sync", b.text(note))
		assertEquals(mapOf<String, String?>("color" to "teal"), b.bag(note))
		assertConverged(project, a, b)
	}

	@Test
	@Timeout(value = 60)
	fun `a new note given another id keeps its bag and leaves the other note's alone`() = runBlocking {
		val a = newClient(project)
		assertTrue(a.syncNoConflict(), "A creates the project")
		val b = secondDeviceFor(a, "note bag B")
		val theirs = b.createNote("Theirs")
		b.setProperty(theirs, "color", "red")
		assertTrue(b.syncNoConflict(), "B uploads its note")
		val ours = a.createNote("Ours")
		assertEquals(theirs, ours)
		a.setProperty(ours, "color", "teal")

		assertTrue(a.syncNoConflict(), "A gives its note another id")
		assertTrue(b.syncNoConflict(), "B downloads A's note")

		for (device in listOf(a, b)) {
			val notes = device.notes.getNotes().associate { it.note.content to device.bag(it.note.id) }
			assertEquals(
				mapOf("Theirs" to mapOf<String, String?>("color" to "red"), "Ours" to mapOf<String, String?>("color" to "teal")),
				notes,
			)
		}
		assertResyncMovesNothing(a)
		assertResyncMovesNothing(b)
	}

	@Test
	@Timeout(value = 60)
	fun `a note uploaded over another device's note with its id does not take its bag`() = runBlocking {
		val a = newClient(project)
		assertTrue(a.syncNoConflict(), "A creates the project")
		val b = secondDeviceFor(a, "note bag B")
		b.createNote("Theirs")
		// Notes with one id made in the same second count as the same note.
		delay(1.seconds)
		a.setProperty(a.createNote("First"), "color", "teal")
		val second = a.createNote("Second")
		failing("/upload_entity/$second") { assertFalse(a.syncNoConflict()) }

		assertTrue(b.syncNoConflict(), "B uploads over A's note")
		assertTrue(a.syncNoConflict(), "A gives its note another id")
		assertTrue(b.syncNoConflict(), "B downloads A's notes")

		for (device in listOf(a, b)) {
			assertEquals(
				mapOf("Theirs" to emptyMap(), "First" to mapOf<String, String?>("color" to "teal"), "Second" to emptyMap()),
				device.notes.getNotes().associate { it.note.content to device.bag(it.note.id) },
			)
		}
		assertConverged(project, a, b)
		assertResyncMovesNothing(a)
		assertResyncMovesNothing(b)
	}

	@Test
	@Timeout(value = 60)
	fun `a note recolored here and deleted there stays deleted`() = runBlocking {
		val (a, b, note) = twoDevicesWithNote()
		b.notes.deleteNote(note)
		assertTrue(b.syncNoConflict(), "B deletes the note")
		a.setProperty(note, "color", "teal")

		assertTrue(a.syncNoConflict(), "A takes the deletion")

		assertEquals(emptyList(), a.notes.getNotes())
		assertConverged(project, a, b)
		assertResyncMovesNothing(a)
	}

	@Test
	@Timeout(value = 60)
	fun `a note deleted while its new text downloads stays deleted`() = runBlocking {
		val (a, b, note) = twoDevicesWithNote()
		b.editText(note, "From B")
		assertTrue(b.syncNoConflict(), "B pushes its text")

		beforeSending("/download_entity/$note") { a.notes.deleteNote(note) }
		assertTrue(a.syncNoConflict(), "A downloads around its deletion")
		assertEquals(emptyList(), a.notes.getNotes())

		assertTrue(a.syncNoConflict(), "A sends its deletion")
		assertTrue(b.syncNoConflict(), "B takes the deletion")
		assertEquals(emptyList(), b.notes.getNotes())
		assertConverged(project, a, b)
	}

	@Test
	@Timeout(value = 60)
	fun `a board created here and a theme changed there reach both devices without a conflict`() = runBlocking {
		val a = newClient(project)
		assertTrue(a.syncNoConflict(), "A creates the project")
		val b = secondDeviceFor(a, "note bag B")
		assertTrue(b.syncNoConflict(), "B downloads the project")
		val board = BoardDef(id = "0a1b2c3d", name = "Plot", at = 1)
		val theme = ProjectTheme(primary = "#3A5A40", secondary = "#DAD7CD")
		a.scope.get<ProjectDataRepository>().updateData { it.copy(boards = listOf(board)) }
		b.scope.get<ProjectDataRepository>().updateData { it.copy(theme = theme) }

		val conflicts = listOf(a, b, a).flatMap { it.syncResolvingProjectData() }

		assertEquals(emptyList(), conflicts)
		for (device in listOf(a, b)) {
			assertEquals(listOf(board), device.projectData().boards)
			assertEquals(theme, device.projectData().theme)
		}
		assertResyncMovesNothing(a)
		assertResyncMovesNothing(b)
	}

	@Test
	@Timeout(value = 120)
	fun `account sync skips a project until a card moves on one device`() = runBlocking {
		val installA = currentInstall
		val installB = ClientInstall("/clientB/projects".toPath(), installId, makeServerSettings())
		val onA = newClient(project)
		val note = onA.createNote("Text")
		onA.close()
		assertEquals(ProjectSyncOutcome.Success, syncAccountOn(installA), "A uploads the project")
		assertEquals(ProjectSyncOutcome.Success, syncAccountOn(installB), "B downloads the project")
		assertEquals(ProjectSyncOutcome.Unchanged, syncAccountOn(installB))
		assertEquals(ProjectSyncOutcome.Unchanged, syncAccountOn(installA))

		openClient(project).apply { setProperty(note, "place:0a1b2c3d", "1,2,0") }.close()

		assertEquals(ProjectSyncOutcome.Success, syncAccountOn(installA), "A pushes the bag")
		assertEquals(ProjectSyncOutcome.Unchanged, syncAccountOn(installA))
		assertEquals(ProjectSyncOutcome.Success, syncAccountOn(installB), "B downloads the bag")
		assertEquals(ProjectSyncOutcome.Unchanged, syncAccountOn(installB))
		assertEquals(mapOf<String, String?>("place:0a1b2c3d" to "1,2,0"), openClient(project).bag(note))
	}

	/** Syncs [install]'s account as the project list does, and returns what became of the project. */
	private suspend fun syncAccountOn(install: ClientInstall): ProjectSyncOutcome {
		switchInstall(install)
		val listener = object : SyncAccountListener {
			override suspend fun onLog(message: SyncLogMessage) = Unit
			override suspend fun onProjectsDiscovered(projects: List<ProjectDef>) = Unit
			override suspend fun onProjectProgress(projectDef: ProjectDef, progress: Float?) = Unit
			override suspend fun onProjectOutcome(projectDef: ProjectDef, outcome: ProjectSyncOutcome) = Unit
			override suspend fun onUnauthorized() = Unit
		}
		return get<SyncAccountUseCase>().execute(listener).projects.getValue(project)
	}

	private suspend fun twoDevicesWithNote(): Triple<HeadlessClient, HeadlessClient, Int> {
		val a = newClient(project)
		val note = a.createNote("Text")
		assertTrue(a.syncNoConflict(), "A uploads the note")
		val b = secondDeviceFor(a, "note bag B")
		assertTrue(b.syncNoConflict(), "B downloads the note")
		return Triple(a, b, note)
	}

	private val HeadlessClient.notes: NotesRepository get() = scope.get()

	private suspend fun HeadlessClient.createNote(text: String): Int {
		val created = notes.createNote(text)
		assertTrue(isSuccess(created))
		return created.data.id
	}

	private suspend fun HeadlessClient.setProperty(note: Int, key: String, value: String?) =
		assertTrue(isSuccess(notes.setProperty(note, "board", key, value)))

	private suspend fun HeadlessClient.editText(note: Int, text: String) =
		notes.updateNote(assertNotNull(notes.findNoteForId(note)).copy(content = text))

	private fun HeadlessClient.text(note: Int): String = assertNotNull(notes.findNoteForId(note)).content

	private fun HeadlessClient.bag(note: Int): Map<String, String?> =
		assertNotNull(notes.findNoteForId(note)).props["board"].orEmpty().mapValues { it.value.value }

	/** Runs [action] once, just before the next request to a path that ends with [path] goes out. */
	private fun beforeSending(path: String, action: suspend () -> Unit) {
		var done = false
		get<HttpClient>().plugin(HttpSend).intercept { request ->
			if (!done && request.url.encodedPath.endsWith(path)) {
				done = true
				action()
			}
			execute(request)
		}
	}

	/** Fails every request to a path that ends with [path] during [block], retries included. */
	private suspend fun failing(path: String, block: suspend () -> Unit) {
		var active = true
		get<HttpClient>().plugin(HttpSend).intercept { request ->
			if (active && request.url.encodedPath.endsWith(path)) throw IOException("Request failed")
			execute(request)
		}
		block()
		active = false
	}
}
