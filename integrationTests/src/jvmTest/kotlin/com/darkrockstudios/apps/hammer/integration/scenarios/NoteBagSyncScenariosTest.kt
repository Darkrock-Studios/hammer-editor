package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.base.board.BoardDef
import com.darkrockstudios.apps.hammer.base.http.ClientEntityState
import com.darkrockstudios.apps.hammer.base.http.EntityHash
import com.darkrockstudios.apps.hammer.base.http.HAMMER_PROTOCOL_HEADER
import com.darkrockstudios.apps.hammer.base.http.HAMMER_PROTOCOL_VERSION
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectTheme
import com.darkrockstudios.apps.hammer.base.props.MAX_OWNER_BYTES
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataRepository
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.ProjectSyncOutcome
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.SyncAccountListener
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.SyncAccountUseCase
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogMessage
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers.ClientNoteSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.updateProjectSyncData
import com.darkrockstudios.apps.hammer.common.server.ProjectDataApi
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import com.darkrockstudios.apps.hammer.integration.HeadlessClient
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import com.darkrockstudios.apps.hammer.integration.ServerWithoutBags
import com.darkrockstudios.apps.hammer.project.RawProjectDataUploadRequest
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.encodedPath
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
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
	private val theme = ProjectTheme(primary = "#3A5A40", secondary = "#DAD7CD")
	private val serverWithoutBags = ServerWithoutBags()

	override val serverPlugins = super.serverPlugins + serverWithoutBags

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

	@ParameterizedTest
	@ValueSource(booleans = [true, false])
	@Timeout(value = 60)
	fun `a card moved here and text edited there both survive whichever syncs first`(cardFirst: Boolean) = runBlocking {
		val (a, b, note) = twoDevicesWithNote()
		a.setProperty(note, "place:0a1b2c3d", "1,2,0")
		b.editText(note, "From B")

		val order = if (cardFirst) listOf(a, b) else listOf(b, a)
		(order + order).forEach { assertTrue(it.syncNoConflict()) }

		for (device in listOf(a, b)) {
			assertEquals("From B", device.text(note))
			assertEquals(mapOf<String, String?>("place:0a1b2c3d" to "1,2,0"), device.bag(note))
		}
		assertConverged(project, a, b)
		assertResyncMovesNothing(a)
		assertResyncMovesNothing(b)
	}

	@Test
	@Timeout(value = 60)
	fun `the same edit made on two devices merges their bags without a conflict`() = runBlocking {
		val (a, b, note) = twoDevicesWithNote()
		a.editText(note, "The same edit")
		a.setProperty(note, "color", "teal")
		b.editText(note, "The same edit")
		b.setProperty(note, "place:0a1b2c3d", "1,2,0")

		listOf(a, b, a, b).forEach { assertTrue(it.syncNoConflict()) }

		val both = mapOf<String, String?>("color" to "teal", "place:0a1b2c3d" to "1,2,0")
		assertEquals(both, a.bag(note))
		assertEquals(both, b.bag(note))
		assertConverged(project, a, b)
		assertResyncMovesNothing(a)
		assertResyncMovesNothing(b)
	}

	@Test
	@Timeout(value = 60)
	fun `two bags that merge past 16 KB settle after one more sync`() = runBlocking {
		val (a, b, note) = twoDevicesWithNote()
		val value = "x".repeat(MAX_OWNER_BYTES / 2 + 1)
		a.setProperty(note, "a", value)
		b.setProperty(note, "b", value)

		assertTrue(a.syncNoConflict(), "A pushes its half")
		assertTrue(b.syncNoConflict(), "B merges and pushes both")
		assertTrue(a.syncNoConflict(), "A downloads B's half")

		for (device in listOf(a, b)) assertEquals(setOf("a", "b"), device.bag(note).keys)
		assertConverged(project, a, b)
		assertResyncMovesNothing(a)
		assertResyncMovesNothing(b)
	}

	@Test
	@Timeout(value = 60)
	fun `an old app's upload keeps the bag`() = runBlocking {
		val (a, b, note) = twoDevicesWithNote()
		a.setProperty(note, "color", "teal")
		assertTrue(a.syncNoConflict(), "A pushes the bag")
		assertTrue(b.syncNoConflict(), "B downloads the bag")
		val bagHash = serverBagHashes(project).getValue(note)
		val held = b.scope.get<ClientNoteSynchronizer>().createEntityForId(note)

		val api = get<ServerProjectApi>()
		val projectId = a.projectDef.id
		val oldState = ClientEntityState(serverEntityHashes(project).map { (id, hash) -> EntityHash(id, hash) }.toSet())
		val session = api.beginProjectSync(userId, projectId, oldState, lite = false).getOrThrow()
		assertEquals(emptyList(), session.idSequence, "a colored note looks unchanged to an old app")
		val edited = held.copy(content = "Edited in an old app", props = null)
		api.uploadEntity(projectId, edited, originalHash = held.hash(), session.syncId).getOrThrow()
		assertEquals(bagHash, serverBagHashes(project)[note])
		val resolved = edited.copy(content = "Resolved in an old app")
		api.uploadEntity(projectId, resolved, originalHash = null, session.syncId, force = true).getOrThrow()
		assertEquals(bagHash, serverBagHashes(project)[note])
		api.endProjectSync(userId, projectId, session.syncId, lastId = null, syncEnd = null).getOrThrow()

		for (device in listOf(a, b)) {
			assertTrue(device.syncNoConflict(), "downloads the old app's text")
			assertEquals("Resolved in an old app", device.text(note))
			assertEquals(mapOf<String, String?>("color" to "teal"), device.bag(note))
		}
		assertConverged(project, a, b)
		assertResyncMovesNothing(a)
		assertResyncMovesNothing(b)
	}

	@Test
	@Timeout(value = 60)
	fun `cards stay on their device until an old server is updated`() = runBlocking {
		serverWithoutBags.active = true
		val (a, b, note) = twoDevicesWithNote()
		val card = mapOf<String, String?>("place:0a1b2c3d" to "1,2,0")
		a.setBoard("0a1b2c3d", "Plot")
		a.setProperty(note, "place:0a1b2c3d", "1,2,0")

		assertTrue(a.syncNoConflict(), "A syncs its board")
		assertTrue(b.syncNoConflict(), "B downloads the board")
		assertEquals(mapOf<String, String?>("0a1b2c3d" to "Plot"), b.boards())
		assertEquals(emptyMap(), b.bag(note))
		assertResyncMovesNothing(a)

		b.editText(note, "From B")
		assertTrue(b.syncNoConflict(), "B pushes its text")
		val wire = tapWire()
		assertTrue(a.syncNoConflict(), "A downloads the text")
		assertEquals(listOf(note), wire.entitiesPulled())
		assertEquals(emptyList(), wire.entitiesUploaded(), "an old server would drop the bag again on every sync")
		assertEquals("From B", a.text(note))
		assertEquals(card, a.bag(note))

		serverWithoutBags.active = false
		assertTrue(a.syncNoConflict(), "A pushes its cards to the updated server")
		assertTrue(b.syncNoConflict(), "B downloads them")
		assertEquals(card, b.bag(note))
		assertConverged(project, a, b)
		assertResyncMovesNothing(a)
		assertResyncMovesNothing(b)
	}

	@Test
	@Timeout(value = 60)
	fun `an old app dropping boards from settings gets them back from an updated app`() = runBlocking {
		val a = newClient(project)
		a.setBoard("0a1b2c3d", "Plot")
		a.setBoard("4e5f6a7b", null)
		assertTrue(a.syncNoConflict(), "A uploads its boards")
		val b = secondDeviceFor(a, "note bag B")
		assertTrue(b.syncNoConflict(), "B downloads the boards")
		val boards = mapOf("0a1b2c3d" to "Plot", "4e5f6a7b" to null)

		val api = get<ProjectDataApi>()
		val projectId = a.projectDef.id
		val held = assertNotNull(api.getProjectData(userId, projectId).getOrThrow())
		val edited = held.data.copy(theme = theme, boards = emptyList())
		api.uploadProjectData(userId, projectId, edited, originalHash = held.hash).getOrThrow()

		assertEquals(emptyList(), b.syncResolvingProjectData())
		val restored = assertNotNull(api.getProjectData(userId, projectId).getOrThrow()).data
		assertEquals(boards, restored.boards.associate { it.id to it.name })
		assertEquals(theme, restored.theme)

		assertEquals(emptyList(), a.syncResolvingProjectData())
		for (device in listOf(a, b)) {
			assertEquals(boards, device.boards())
			assertEquals(theme, device.projectData().theme)
		}
		assertResyncMovesNothing(a)
		assertResyncMovesNothing(b)
	}

	@Test
	@Timeout(value = 60)
	fun `boards added on two devices and one deleted reach both without a conflict`() = runBlocking {
		val a = newClient(project)
		a.setBoard("0a1b2c3d", "Shared")
		assertTrue(a.syncNoConflict(), "A creates the project")
		val b = secondDeviceFor(a, "note bag B")
		assertTrue(b.syncNoConflict(), "B downloads the project")
		a.setBoard("0a1b2c3d", null)
		a.setBoard("1a1b2c3d", "From A")
		b.setBoard("2a1b2c3d", "From B")

		val conflicts = listOf(a, b, a).flatMap { it.syncResolvingProjectData() }

		assertEquals(emptyList(), conflicts)
		for (device in listOf(a, b)) {
			assertEquals(mapOf("0a1b2c3d" to null, "1a1b2c3d" to "From A", "2a1b2c3d" to "From B"), device.boards())
		}
		assertResyncMovesNothing(a)
		assertResyncMovesNothing(b)
	}

	@Test
	@Timeout(value = 60)
	fun `a board added here waits while the settings hold a field from a newer app`() = runBlocking {
		val a = newClient(project)
		assertTrue(a.syncNoConflict(), "A creates the project")
		val api = get<ProjectDataApi>()
		val projectId = a.projectDef.id
		val held = assertNotNull(api.getProjectData(userId, projectId).getOrThrow())
		val newer = JsonObject(
			Json.encodeToJsonElement(ProjectData.serializer(), held.data).jsonObject + ("fromTheFuture" to JsonPrimitive(1))
		)
		val uploaded = client().post(api("project/$userId/${projectId.id}/project_data")) {
			header(HAMMER_PROTOCOL_HEADER, HAMMER_PROTOCOL_VERSION)
			bearerAuth(authToken.auth)
			contentType(ContentType.Application.Json)
			setBody(RawProjectDataUploadRequest(newer, originalHash = held.hash, hash = "newer"))
		}
		assertEquals(HttpStatusCode.OK, uploaded.status)
		a.setBoard("0a1b2c3d", "Plot")

		repeat(2) { assertResyncMovesNothing(a) }

		assertEquals(mapOf<String, String?>("0a1b2c3d" to "Plot"), a.boards())
		assertEquals("newer", api.getProjectData(userId, projectId).getOrThrow()?.hash)
	}

	@Test
	@Timeout(value = 60)
	fun `notes without bags transfer nothing after the upgrade`() = runBlocking {
		val onA = newClient(project)
		onA.createNote("Text")
		val projectDef = onA.projectDef
		onA.close()
		assertEquals(ProjectSyncOutcome.Success, syncAccountOn(currentInstall), "A uploads the project")
		forgetBags(projectDef)
		database().execute("UPDATE story_entity SET bag_hash = NULL;")

		val wire = tapWire()
		assertEquals(ProjectSyncOutcome.Success, syncAccountOn(currentInstall), "a project without a bag hash is synced")
		// Not even asked for: a note the server lists would answer 304.
		assertEquals(emptyList(), wire.calls.filter { "_entity/" in it.path })
		assertEquals(emptyList(), wire.projectDataUploads())
		assertEquals(ProjectSyncOutcome.Unchanged, syncAccountOn(currentInstall))
	}

	@Test
	@Timeout(value = 60)
	fun `an app updated after a card moved elsewhere downloads the card`() = runBlocking {
		val installA = currentInstall
		val installB = ClientInstall("/clientB/projects".toPath(), installId, makeServerSettings())
		val onA = newClient(project)
		val note = onA.createNote("Text")
		onA.close()
		assertEquals(ProjectSyncOutcome.Success, syncAccountOn(installA), "A uploads the project")
		assertEquals(ProjectSyncOutcome.Success, syncAccountOn(installB), "B downloads the project")
		forgetBags(openClient(project).also { it.close() }.projectDef)
		switchInstall(installA)
		openClient(project).apply { setProperty(note, "place:0a1b2c3d", "1,2,0") }.close()
		assertEquals(ProjectSyncOutcome.Success, syncAccountOn(installA), "A pushes the card")

		assertEquals(ProjectSyncOutcome.Success, syncAccountOn(installB), "B downloads the card")

		assertEquals(ProjectSyncOutcome.Unchanged, syncAccountOn(installB))
		assertEquals(mapOf<String, String?>("place:0a1b2c3d" to "1,2,0"), openClient(project).bag(note))
	}

	/** Leaves the journal of a synced project as an app that doesn't know about bags would. */
	private fun forgetBags(projectDef: ProjectDef) {
		updateProjectSyncData(projectDef, fileSystem, get()) { assertNotNull(it).copy(cachedBagHash = null) }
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
}
