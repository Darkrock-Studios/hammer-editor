package com.darkrockstudios.apps.hammer.project.repository

import com.darkrockstudios.apps.hammer.account.AccountsRepository
import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.base.board.BoardDef
import com.darkrockstudios.apps.hammer.base.http.createJsonSerializer
import com.darkrockstudios.apps.hammer.base.http.createTokenBase64
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectTheme
import com.darkrockstudios.apps.hammer.base.http.projectdata.WordCountGoal
import com.darkrockstudios.apps.hammer.base.http.synchronizer.ProjectDataHasher
import com.darkrockstudios.apps.hammer.base.timeline.CalendarDef
import com.darkrockstudios.apps.hammer.base.timeline.CalendarPreset
import com.darkrockstudios.apps.hammer.base.timeline.TimelineDef
import com.darkrockstudios.apps.hammer.base.timeline.TimelineMode
import com.darkrockstudios.apps.hammer.database.ProjectDao
import com.darkrockstudios.apps.hammer.database.ProjectDataDao
import com.darkrockstudios.apps.hammer.e2e.util.SharedPostgresTestDatabase
import com.darkrockstudios.apps.hammer.project.OwnerId
import com.darkrockstudios.apps.hammer.project.ProjectDataSaveResult
import com.darkrockstudios.apps.hammer.project.ProjectDefinition
import com.darkrockstudios.apps.hammer.project.ProjectNotFound
import com.darkrockstudios.apps.hammer.project.ServerProjectDataRepository
import com.darkrockstudios.apps.hammer.utilities.SecureTokenGenerator
import com.darkrockstudios.apps.hammer.utilities.isSuccess
import com.darkrockstudios.apps.hammer.utils.BaseTest
import io.ktor.util.logging.KtorSimpleLogger
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

class ServerProjectDataRepositoryTest : BaseTest() {

	private lateinit var testDatabase: SharedPostgresTestDatabase
	private lateinit var repository: ServerProjectDataRepository

	private val json = createJsonSerializer()

	private val userId = 1L
	private val owner = OwnerId.unchecked(userId)
	private val projectDef = ProjectDefinition("Test Project", ProjectId("11111111-1111-1111-1111-111111111111"))
	private val unknownProjectDef = ProjectDefinition("Other Project", ProjectId("22222222-2222-2222-2222-222222222222"))

	private val sampleData = ProjectData(
		authorName = "Pat",
		theme = ProjectTheme("#FF000000", "#FFFFFFFF"),
		wordCountGoal = WordCountGoal(WordCountGoal.Cadence.DAY, 500),
	)
	private val sampleJson: JsonElement
		get() = json.encodeToJsonElement(
			ProjectData.serializer(),
			sampleData
		)
	private val sampleHash: String get() = ProjectDataHasher.hash(sampleData)

	@BeforeEach
	override fun setup() {
		super.setup()
		setupKoin()

		testDatabase = SharedPostgresTestDatabase()
		testDatabase.initialize()

		seedAccountAndProject()

		repository = ServerProjectDataRepository(
			projectDataDao = ProjectDataDao(testDatabase),
			projectDao = ProjectDao(testDatabase),
			json = json,
			clock = Clock.System,
			log = KtorSimpleLogger("ServerProjectDataRepositoryTest"),
		)
	}

	@Test
	fun `load returns null when no row exists`() = runTest {
		val result = repository.load(owner, projectDef)
		assertTrue(isSuccess(result))
		assertNull(result.data)
	}

	@Test
	fun `save with null originalHash succeeds when no existing row`() = runTest {
		val result = repository.save(
			owner,
			projectDef,
			sampleJson,
			originalHash = null,
			clientHash = sampleHash
		)
		assertTrue(isSuccess(result))
		val saved = assertIs<ProjectDataSaveResult.Saved>(result.data)
		assertEquals(sampleJson, saved.dto.data)
		assertEquals(sampleHash, saved.dto.hash)
	}

	@Test
	fun `save then load roundtrips`() = runTest {
		repository.save(
			owner,
			projectDef,
			sampleJson,
			originalHash = null,
			clientHash = sampleHash
		)

		val loaded = repository.load(owner, projectDef)
		assertTrue(isSuccess(loaded))
		val dto = loaded.data!!
		assertEquals(sampleJson, dto.data)
		assertEquals(sampleHash, dto.hash)
	}

	@Test
	fun `save preserves unknown fields verbatim`() = runTest {
		// A payload from a client newer than this server: extra field the server has never heard of.
		val futuristic =
			JsonObject(sampleJson.jsonObject + ("someFutureField" to JsonPrimitive("kept")))
		val futureHash = "future-client-hash"

		val saved = repository.save(
			owner,
			projectDef,
			futuristic,
			originalHash = null,
			clientHash = futureHash
		)
		assertTrue(isSuccess(saved))
		assertEquals(futuristic, (saved.data as ProjectDataSaveResult.Saved).dto.data)

		val loaded = repository.load(owner, projectDef)
		assertTrue(isSuccess(loaded))
		assertEquals(
			futuristic,
			loaded.data!!.data,
			"unknown fields must survive the round-trip untouched"
		)
		assertEquals(
			futureHash,
			loaded.data!!.hash,
			"the client-supplied hash must be stored verbatim"
		)
	}

	@Test
	fun `timelines with a calendar save and load back verbatim`() = runTest {
		val data = sampleData.copy(
			timelines = listOf(
				TimelineDef.DEFAULT.copy(
					mode = TimelineMode.DATED,
					calendar = CalendarDef(CalendarPreset.STORY, epochName = "Landing", coarsestUnit = "hour"),
					laneOrder = listOf("Alice", "Bob"),
				),
				TimelineDef(id = "b2c3d4e5", name = "Real world", calendar = CalendarDef(CalendarPreset.GREGORIAN)),
			)
		)
		val dataJson = json.encodeToJsonElement(ProjectData.serializer(), data)
		val hash = ProjectDataHasher.hash(data)

		val saved = repository.save(owner, projectDef, dataJson, originalHash = null, clientHash = hash)
		assertTrue(isSuccess(saved))
		assertIs<ProjectDataSaveResult.Saved>(saved.data)

		val loaded = repository.load(owner, projectDef)
		assertTrue(isSuccess(loaded))
		assertEquals(dataJson, loaded.data!!.data)
		assertEquals(hash, loaded.data!!.hash)
		assertEquals(data, json.decodeFromJsonElement(ProjectData.serializer(), loaded.data!!.data))
	}

	@Test
	fun `timeline tombstones save and load back verbatim`() = runTest {
		val data = sampleData.copy(
			timelines = listOf(TimelineDef.DEFAULT),
			deletedTimelines = setOf("5be210d4", "a3f09c1e"),
		)
		val dataJson = json.encodeToJsonElement(ProjectData.serializer(), data)
		val hash = ProjectDataHasher.hash(data)

		val saved = repository.save(owner, projectDef, dataJson, originalHash = null, clientHash = hash)
		assertTrue(isSuccess(saved))
		assertIs<ProjectDataSaveResult.Saved>(saved.data)

		val loaded = repository.load(owner, projectDef)
		assertTrue(isSuccess(loaded))
		assertEquals(hash, loaded.data!!.hash)
		assertEquals(data, json.decodeFromJsonElement(ProjectData.serializer(), loaded.data!!.data))
	}

	@Test
	fun `save rejects a payload that does not decode as ProjectData`() = runTest {
		// Well-formed JSON, wrong shape: tags must be an array.
		val wrongShape = JsonObject(mapOf("tags" to JsonPrimitive(5)))

		val result = repository.save(
			owner,
			projectDef,
			wrongShape,
			originalHash = null,
			clientHash = "some-hash"
		)

		assertTrue(
			!isSuccess(result),
			"structurally invalid project data must be rejected, not stored"
		)
		val loaded = repository.load(owner, projectDef)
		assertTrue(isSuccess(loaded))
		assertNull(loaded.data, "the rejected payload must not have been persisted")
	}

	@Test
	fun `save refuses boards that a settings file can't hold and keeps the stored row`() = runTest {
		repository.save(owner, projectDef, sampleJson, originalHash = null, clientHash = sampleHash)
		val bad = listOf(
			BoardDef("a", "Plot", at = Long.MIN_VALUE),
			BoardDef("a", "Plot", at = -1),
			BoardDef("a", "Plot", at = 253_402_300_800_000),
			BoardDef("a\u0001", "Plot", at = 1),
			BoardDef("a\uD800", "Plot", at = 1),
		)

		for (board in bad) {
			val data = sampleData.copy(boards = listOf(BoardDef("b", "Cast", at = 1), board))
			val result = repository.save(
				owner,
				projectDef,
				json.encodeToJsonElement(ProjectData.serializer(), data),
				originalHash = sampleHash,
				clientHash = ProjectDataHasher.hash(data),
			)

			assertFalse(isSuccess(result), "$board")
			assertIs<IllegalArgumentException>(result.exception, "$board")
			val loaded = repository.load(owner, projectDef)
			assertTrue(isSuccess(loaded))
			assertEquals(sampleJson, loaded.data!!.data)
			assertEquals(sampleHash, loaded.data!!.hash)
		}
	}

	@Test
	fun `save takes a board whose name has a control character`() = runTest {
		val data = sampleData.copy(boards = listOf(BoardDef("a", "Pasted\u0001", at = 1), BoardDef("b", null, at = 0)))
		val dataJson = json.encodeToJsonElement(ProjectData.serializer(), data)

		val result = repository.save(owner, projectDef, dataJson, originalHash = null, clientHash = "hash")

		assertTrue(isSuccess(result))
		assertEquals(dataJson, assertIs<ProjectDataSaveResult.Saved>(result.data).dto.data)
	}

	@Test
	fun `load treats a wrong-shape row as missing so a fresh upload can heal it`() = runTest {
		// Bypass save()'s validation to simulate a poisoned row (e.g. written by other means).
		val projectId = testDatabase.serverDatabase.projectQueries
			.getProjectId(userId = userId, uuid = projectDef.uuid.id).executeAsOne()
		ProjectDataDao(testDatabase).upsert(
			userId = userId,
			projectId = projectId,
			content = """{"tags": 5}""",
			hash = "poisoned-hash",
			updatedAt = Instant.parse("2026-04-28T09:00:00Z"),
		)

		val loaded = repository.load(owner, projectDef)

		assertTrue(isSuccess(loaded))
		assertNull(
			loaded.data,
			"an undecodable row must be treated as missing, not served to clients"
		)
	}

	@Test
	fun `save with matching originalHash overwrites`() = runTest {
		val first = repository.save(
			owner,
			projectDef,
			sampleJson,
			originalHash = null,
			clientHash = sampleHash
		)
		assertTrue(isSuccess(first))
		val firstHash = (first.data as ProjectDataSaveResult.Saved).dto.hash

		val updated = sampleData.copy(authorName = "Sam")
		val updatedJson = json.encodeToJsonElement(ProjectData.serializer(), updated)
		val second = repository.save(
			owner, projectDef, updatedJson,
			originalHash = firstHash,
			clientHash = ProjectDataHasher.hash(updated),
		)
		assertTrue(isSuccess(second))
		val saved = assertIs<ProjectDataSaveResult.Saved>(second.data)
		assertEquals(updatedJson, saved.dto.data)
	}

	@Test
	fun `save with mismatched originalHash returns Conflict`() = runTest {
		repository.save(
			owner,
			projectDef,
			sampleJson,
			originalHash = null,
			clientHash = sampleHash
		)

		val updated = sampleData.copy(authorName = "Sam")
		val result = repository.save(
			owner, projectDef,
			json.encodeToJsonElement(ProjectData.serializer(), updated),
			originalHash = "wrong-hash",
			clientHash = ProjectDataHasher.hash(updated),
		)
		assertTrue(isSuccess(result))
		val conflict = assertIs<ProjectDataSaveResult.Conflict>(result.data)
		assertEquals(sampleJson, conflict.conflict.server)
		assertEquals(sampleHash, conflict.conflict.serverHash)
	}

	@Test
	fun `save with null originalHash on existing row returns Conflict`() = runTest {
		repository.save(
			owner,
			projectDef,
			sampleJson,
			originalHash = null,
			clientHash = sampleHash
		)

		val updated = sampleData.copy(authorName = "Sam")
		val result = repository.save(
			owner, projectDef,
			json.encodeToJsonElement(ProjectData.serializer(), updated),
			originalHash = null,
			clientHash = ProjectDataHasher.hash(updated),
		)
		assertTrue(isSuccess(result))
		assertIs<ProjectDataSaveResult.Conflict>(result.data)
	}

	@Test
	fun `verified hash is the default data hash when no row exists`() = runTest {
		assertEquals(ProjectDataHasher.hash(ProjectData()), repository.loadVerifiedDataHash(owner, projectDef))
	}

	@Test
	fun `verified hash is the stored hash for a readable row`() = runTest {
		val data = ProjectData(authorName = "Pat")
		val hash = ProjectDataHasher.hash(data)
		repository.save(owner, projectDef, json.encodeToJsonElement(ProjectData.serializer(), data), null, hash)

		assertEquals(hash, repository.loadVerifiedDataHash(owner, projectDef))
	}

	@Test
	fun `verified hash is null for a row that can't be decoded`() = runTest {
		val projectId = testDatabase.serverDatabase.projectQueries
			.getProjectId(userId = userId, uuid = projectDef.uuid.id).executeAsOne()
		ProjectDataDao(testDatabase).upsert(
			userId = userId,
			projectId = projectId,
			content = """{"tags": 5}""",
			hash = "poisoned-hash",
			updatedAt = Instant.parse("2026-04-28T09:00:00Z"),
		)

		assertNull(repository.loadVerifiedDataHash(owner, projectDef))
	}

	@Test
	fun `verified hash is null for an unknown project`() = runTest {
		val unknown = projectDef.copy(uuid = ProjectId.randomUUID())
		assertNull(repository.loadVerifiedDataHash(owner, unknown))
	}

	@Test
	fun `load fails ProjectNotFound for unknown project`() = runTest {
		val result = repository.load(owner, unknownProjectDef)
		assertTrue(!isSuccess(result))
		assertTrue(result.exception is ProjectNotFound)
	}

	@Test
	fun `save fails ProjectNotFound for unknown project`() = runTest {
		val result = repository.save(
			owner,
			unknownProjectDef,
			sampleJson,
			originalHash = null,
			clientHash = sampleHash
		)
		assertTrue(!isSuccess(result))
		assertTrue(result.exception is ProjectNotFound)
	}

	private fun coverOf(content: String): Int? =
		ServerProjectDataRepository.coverImageIdOf(json.parseToJsonElement(content))

	@Test
	fun `cover id is read from an integer field`() {
		assertEquals(7, coverOf("""{"authorName":"Pat","coverImageId":7}"""))
	}

	@Test
	fun `cover id is null when the field is absent, null or not an integer`() {
		assertNull(coverOf("""{"authorName":"Pat"}"""))
		assertNull(coverOf("""{"coverImageId":null}"""))
		assertNull(coverOf("""{"coverImageId":"7"}"""))
		assertNull(coverOf("""{"coverImageId":7.5}"""))
		assertNull(coverOf("""{"coverImageId":true}"""))
		assertNull(coverOf("""{"coverImageId":{"id":7}}"""))
		assertNull(coverOf("""{"coverImageId":9999999999}"""))
		assertNull(coverOf("""[7]"""))
	}

	@Test
	fun `cover id is read without decoding the rest of the data`() = runTest {
		val projectId = testDatabase.serverDatabase.projectQueries
			.getProjectId(userId = userId, uuid = projectDef.uuid.id).executeAsOne()
		ProjectDataDao(testDatabase).upsert(
			userId = userId,
			projectId = projectId,
			content = """{"tags": 5, "coverImageId": 7}""",
			hash = "some-hash",
			updatedAt = Instant.parse("2026-04-28T09:00:00Z"),
		)

		assertEquals(7, repository.loadCoverImageId(owner, projectDef))
	}

	@Test
	fun `cover id is null without a row or a project`() = runTest {
		assertNull(repository.loadCoverImageId(owner, projectDef))
		assertNull(repository.loadCoverImageId(owner, unknownProjectDef))
	}

	private fun seedAccountAndProject() {
		val base64 = createTokenBase64()
		val cipherSecretGenerator =
			SecureTokenGenerator(AccountsRepository.CIPHER_SALT_LENGTH, base64)
		testDatabase.serverDatabase.accountQueries.createAccount(
			email = "test@test.com",
			password_hash = "hash",
			cipher_secret = cipherSecretGenerator.generateToken(),
			is_admin = false,
		)
		testDatabase.serverDatabase.projectQueries.insertProject(
			uuid = projectDef.uuid.id,
			name = projectDef.name,
			userId = userId,
			lastSync = Instant.parse("2026-04-28T09:00:00Z"),
			lastId = 0,
		)
	}
}
