package com.darkrockstudios.apps.hammer.project.datasource

import com.darkrockstudios.apps.hammer.account.AccountsRepository
import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ApiSceneType
import com.darkrockstudios.apps.hammer.base.http.createJsonSerializer
import com.darkrockstudios.apps.hammer.base.http.createTokenBase64
import com.darkrockstudios.apps.hammer.base.http.synchronizer.PropertyBagHasher
import com.darkrockstudios.apps.hammer.base.props.PropertyBag
import com.darkrockstudios.apps.hammer.base.props.PropertyEntry
import com.darkrockstudios.apps.hammer.database.*
import com.darkrockstudios.apps.hammer.e2e.util.SharedPostgresTestDatabase
import com.darkrockstudios.apps.hammer.encryption.AesGcmContentEncryptor
import com.darkrockstudios.apps.hammer.encryption.ContentEncryptor
import com.darkrockstudios.apps.hammer.encryption.ContentEncryptorRegistry
import com.darkrockstudios.apps.hammer.encryption.PlaintextContentEncryptor
import com.darkrockstudios.apps.hammer.encryption.SimpleFileBasedAesGcmKeyProvider
import com.darkrockstudios.apps.hammer.project.*
import com.darkrockstudios.apps.hammer.project.OwnerId
import com.darkrockstudios.apps.hammer.secret.KeyringCodec
import com.darkrockstudios.apps.hammer.secret.KeyringManager
import com.darkrockstudios.apps.hammer.secret.ServerSecretProvider
import com.darkrockstudios.apps.hammer.utilities.*
import com.darkrockstudios.apps.hammer.utils.BaseTest
import com.darkrockstudios.apps.hammer.utils.TestClock
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.security.SecureRandom
import kotlin.io.encoding.Base64
import kotlin.test.*
import kotlin.time.Clock
import kotlin.time.Instant

class ProjectEntityDatabaseDatasourceTest : BaseTest() {

	private lateinit var fileSystem: FakeFileSystem
	private lateinit var testDatabase: SharedPostgresTestDatabase
	private lateinit var json: Json
	private lateinit var clock: TestClock
	private lateinit var contentEncryptor: ContentEncryptor
	private lateinit var plaintextEncryptor: PlaintextContentEncryptor
	private lateinit var encryptorRegistry: ContentEncryptorRegistry
	private lateinit var cipherSecretGenerator: SecureTokenGenerator
	private lateinit var base64: Base64

	private val userId = 1L
	private val owner = OwnerId.unchecked(userId)
	private val projectDef = ProjectDefinition("Test Project", ProjectId("11111111-1111-1111-1111-111111111111"))

	@BeforeEach
	override fun setup() {
		super.setup()
		json = createJsonSerializer()
		clock = TestClock(Clock.System)
		fileSystem = FakeFileSystem()
		base64 = createTokenBase64()
		val secureRandom = SecureRandom()
		val codec = KeyringCodec(secureRandom, base64)
		val keyringJson = codec.serialize(codec.generate())
		val keyringManager = KeyringManager(
			object : ServerSecretProvider { override fun loadKeyring() = keyringJson },
			codec,
		)
		contentEncryptor = AesGcmContentEncryptor(
			keyringManager.activeContentKey(),
			keyringManager.activeContentKeyId(),
			SimpleFileBasedAesGcmKeyProvider(base64),
			secureRandom,
		)
		plaintextEncryptor = PlaintextContentEncryptor()
		encryptorRegistry = ContentEncryptorRegistry(listOf(contentEncryptor, plaintextEncryptor))
		cipherSecretGenerator = SecureTokenGenerator(AccountsRepository.CIPHER_SALT_LENGTH, base64)

		testDatabase = SharedPostgresTestDatabase()
		testDatabase.initialize()

		setupKoin()
	}

	private fun createDatasource(
		maxContentLength: Int = ProjectEntityDatabaseDatasource.MAX_ENTITY_CONTENT_LENGTH,
		activeEncryptor: ContentEncryptor = contentEncryptor,
	): ProjectEntityDatabaseDatasource {
		return ProjectEntityDatabaseDatasource(
			accountDao = AccountDao(testDatabase),
			projectDao = ProjectDao(testDatabase),
			deletedProjectDao = DeletedProjectDao(testDatabase),
			storyEntityDao = StoryEntityDao(testDatabase),
			deletedEntityDao = DeletedEntityDao(testDatabase),
			encryptor = activeEncryptor,
			encryptorRegistry = encryptorRegistry,
			json = json,
			maxContentLength = maxContentLength,
		)
	}

	@Test
	fun `Check Project Exists`() = runTest {
		setupEntities(testDatabase, contentEncryptor)
		val datasource = createDatasource()
		val result = datasource.checkProjectExists(owner, projectDef)
		assertTrue(result)
	}

	@Test
	fun `Check Project Exists - No Project`() = runTest {
		setupAccount(testDatabase)
		val datasource = createDatasource()
		val result = datasource.checkProjectExists(owner, projectDef)
		assertFalse(result)
	}

	@Test
	fun `Create Project`() = runTest {
		setupAccount(testDatabase)
		val datasource = createDatasource()

		var result = testDatabase.serverDatabase.projectQueries
			.findProjectByName(1, projectDef.name)
			.executeAsOneOrNull()
		assertNull(result)

		val created = datasource.createProject(owner, projectDef.name, projectDef.uuid)
		assertEquals(projectDef, created)

		result = testDatabase.serverDatabase.projectQueries
			.findProjectByName(1, projectDef.name)
			.executeAsOneOrNull()
		assertNotNull(result)
		assertEquals(projectDef.uuid.id, result.uuid)
	}

	@Test
	fun `Create Project - id held by another account`() = runTest {
		setupAccount(testDatabase)
		testDatabase.serverDatabase.accountQueries.createAccount(
			email = "other@test.com",
			password_hash = "hash",
			cipher_secret = cipherSecretGenerator.generateToken(),
			is_admin = false,
		)
		val otherUserId = testDatabase.serverDatabase.accountQueries
			.findAccount("other@test.com").executeAsOne().id
		val datasource = createDatasource()
		datasource.createProject(OwnerId.unchecked(otherUserId), "Their Project", projectDef.uuid)

		assertNull(datasource.createProject(owner, projectDef.name, projectDef.uuid))
		assertNull(datasource.findProjectByName(owner, projectDef.name))
	}

	@Test
	fun `Create Project - repeating a create inserts nothing`() = runTest {
		setupAccount(testDatabase)
		val datasource = createDatasource()
		datasource.createProject(owner, projectDef.name, projectDef.uuid)

		assertNull(datasource.createProject(owner, projectDef.name, projectDef.uuid))
		assertEquals(projectDef, datasource.getProject(owner, projectDef.uuid))
	}

	@Test
	fun `Create Project - duplicate name is not an id clash`() = runTest {
		setupAccount(testDatabase)
		val datasource = createDatasource()
		datasource.createProject(owner, projectDef.name, projectDef.uuid)

		val failure = assertFails {
			datasource.createProject(owner, projectDef.name, ProjectId("22222222-2222-2222-2222-222222222222"))
		}
		assertFalse(failure is ProjectIdTakenException)
	}

	@Test
	fun `Delete Project`() = runTest {
		setupEntities(testDatabase, contentEncryptor)
		val datasource = createDatasource()

		val result = datasource.deleteProject(owner, projectDef.uuid)
		assertTrue(isSuccess(result))

		val projectExists = testDatabase.serverDatabase.projectQueries
			.hasProjectById(userId, projectDef.uuid.id)
			.executeAsOne()
		assertFalse(projectExists)

		val entities = testDatabase.serverDatabase.storyEntityQueries
			.getAllEntities(userId, 1)
			.executeAsList()
		assertEquals(0, entities.size)
	}

	@Test
	fun `Load Project Sync Data`() = runTest {
		val syncData = ProjectSyncData(
			lastSync = Instant.parse("2023-10-03T17:08:13Z"),
			lastId = 20,
			deletedIds = setOf(3, 8, 9, 11, 13, 17, 18, 19)
		)

		setupEntities(testDatabase, contentEncryptor)
		val datasource = createDatasource()

		val result = datasource.loadProjectSyncData(owner, projectDef)
		assertEquals(syncData, result)
	}

	@Test
	fun `Find Last ID`() = runTest {
		setupEntities(testDatabase, contentEncryptor)
		val datasource = createDatasource()

		val lastId = datasource.findLastId(owner, projectDef)
		assertEquals(20, lastId)
	}

	@Test
	fun `Find Entity Types`() = runTest {
		setupEntities(testDatabase, contentEncryptor)
		val datasource = createDatasource()

		var entityType = datasource.findEntityType(1, owner, projectDef)
		assertEquals(ApiProjectEntity.Type.SCENE, entityType)

		entityType = datasource.findEntityType(6, owner, projectDef)
		assertEquals(ApiProjectEntity.Type.SCENE_DRAFT, entityType)

		entityType = datasource.findEntityType(10, owner, projectDef)
		assertEquals(ApiProjectEntity.Type.TIMELINE_EVENT, entityType)

		entityType = datasource.findEntityType(14, owner, projectDef)
		assertEquals(ApiProjectEntity.Type.ENCYCLOPEDIA_ENTRY, entityType)

		entityType = datasource.findEntityType(16, owner, projectDef)
		assertEquals(ApiProjectEntity.Type.NOTE, entityType)
	}

	@Test
	fun `Load Entity Hash - Typed Lookup Matches Only Its Type`() = runTest {
		setupEntities(testDatabase, contentEncryptor)
		val datasource = createDatasource()

		val untyped = assertIs<ServerResult.Success<String>>(datasource.loadEntityHash(owner, projectDef, 1))
		val typed = assertIs<ServerResult.Success<String>>(
			datasource.loadEntityHash(owner, projectDef, 1, ApiProjectEntity.Type.SCENE)
		)
		assertEquals(untyped.data, typed.data)

		val wrongType = datasource.loadEntityHash(owner, projectDef, 1, ApiProjectEntity.Type.IMAGE)
		assertIs<EntityNotFound>(assertIs<ServerResult.Failure<String>>(wrongType).exception)

		val missing = datasource.loadEntityHash(owner, projectDef, 999, ApiProjectEntity.Type.SCENE)
		assertIs<EntityNotFound>(assertIs<ServerResult.Failure<String>>(missing).exception)
	}

	@Test
	fun `Find Entity Defs`() = runTest {
		setupEntities(testDatabase, contentEncryptor)
		val datasource = createDatasource()

		val entityDefs = datasource.getEntityDefs(owner, projectDef) { true }
		val expectedDefs = listOf(
			EntityDefinition(1, ApiProjectEntity.Type.SCENE),
			EntityDefinition(2, ApiProjectEntity.Type.SCENE),
			EntityDefinition(4, ApiProjectEntity.Type.SCENE),
			EntityDefinition(5, ApiProjectEntity.Type.SCENE),
			EntityDefinition(6, ApiProjectEntity.Type.SCENE_DRAFT),
			EntityDefinition(7, ApiProjectEntity.Type.SCENE_DRAFT),
			EntityDefinition(10, ApiProjectEntity.Type.TIMELINE_EVENT),
			EntityDefinition(12, ApiProjectEntity.Type.ENCYCLOPEDIA_ENTRY),
			EntityDefinition(14, ApiProjectEntity.Type.ENCYCLOPEDIA_ENTRY),
			EntityDefinition(15, ApiProjectEntity.Type.SCENE),
			EntityDefinition(16, ApiProjectEntity.Type.NOTE),
			EntityDefinition(20, ApiProjectEntity.Type.NOTE),
		)

		assertEquals(expectedDefs, entityDefs.sortedBy { it.id })
	}

	@Test
	fun `Load Entity - Decode Scene JSON - SerializationException`() = runTest {
		val userId = 1L
		val entityId = 1

		json = mockk()

		val exception = SerializationException("test")
		every { json.decodeFromString<ApiProjectEntity.SceneEntity>(any(), any()) } answers {
			throw exception
		}

		setupEntities(testDatabase, contentEncryptor)
		val datasource = createDatasource()

		val result = datasource.loadEntity(
			owner,
			projectDef,
			entityId,
			ApiProjectEntity.Type.SCENE,
			ApiProjectEntity.SceneEntity.serializer()
		)

		assertTrue(isFailure(result))
		assertEquals(exception, result.exception)
	}

	@Test
	fun `Load Entity - Decode Scene JSON - Entity Not Found`() = runTest {
		val userId = 1L
		val entityId = 22 // Not a real Entity ID

		setupEntities(testDatabase, contentEncryptor)
		val datasource = createDatasource()

		val result = datasource.loadEntity(
			owner,
			projectDef,
			entityId,
			ApiProjectEntity.Type.SCENE,
			ApiProjectEntity.SceneEntity.serializer()
		)

		assertTrue(isFailure(result))
		val resultException = result.exception
		assertIs<EntityNotFound>(resultException)
		assertEquals(entityId, resultException.id)
	}

	@Test
	fun `Delete Entity`() = runTest {
		val entityId = 1L
		setupEntities(testDatabase, contentEncryptor)
		val datasource = createDatasource()

		val result =
			datasource.deleteEntity(
				owner,
				ApiProjectEntity.Type.SCENE,
				projectDef,
				entityId.toInt()
			)
		assertTrue(result.isSuccess)

		val exists = testDatabase.serverDatabase.storyEntityQueries
			.checkExists(userId, 1, entityId)
			.executeAsOne()
		assertFalse(exists)

		val isDeleted = testDatabase.serverDatabase.deletedEntityQueries
			.checkIsDeleted(userId, 1, entityId)
			.executeAsOne()
		assertTrue(isDeleted)
	}

	@Test
	fun `Delete Entity - Failure - Wrong Type`() = runTest {
		val entityId = 1L
		setupEntities(testDatabase, contentEncryptor)
		val datasource = createDatasource()

		val existsBefore =
			testDatabase.serverDatabase.storyEntityQueries.checkExists(userId, 1, entityId)
				.executeAsOne()
		assertTrue(existsBefore)

		val result =
			datasource.deleteEntity(
				owner,
				ApiProjectEntity.Type.NOTE,
				projectDef,
				entityId.toInt()
			)
		assertTrue(result.isSuccess)

		val existsAfter =
			testDatabase.serverDatabase.storyEntityQueries.checkExists(userId, 1, entityId)
				.executeAsOne()
		assertFalse(existsAfter)
	}

	@Test
	fun `Store Entity - Scene Entity`() = runTest {
		val entityId = 1
		val entity = ApiProjectEntity.SceneEntity(
			id = entityId,
			name = "test",
			content = "test content",
			order = 0,
			path = listOf(0),
			sceneType = ApiSceneType.Scene,
			outline = "outline",
			notes = "notes",
		)

		setupAccount(testDatabase)
		val datasource = createDatasource()

		testDatabase.serverDatabase.projectQueries
			.createProject(userId, projectDef.name, projectDef.uuid.id)

		val result = datasource.storeEntity(
			owner,
			projectDef,
			entity,
			ApiProjectEntity.Type.SCENE,
			ApiProjectEntity.SceneEntity.serializer()
		)
		assertTrue(result.isSuccess)

		val row = getRow(entityId.toLong())
		assertEquals(entity.hash(), row.hash)
		assertEquals(entity, loadScene(datasource, entityId))
	}

	@Test
	fun `Store Entity - Too Large - Rejected`() = runTest {
		val entityId = 1
		val entity = ApiProjectEntity.SceneEntity(
			id = entityId,
			name = "test",
			content = "x".repeat(256),
			order = 0,
			path = listOf(0),
			sceneType = ApiSceneType.Scene,
			outline = "outline",
			notes = "notes",
		)

		setupAccount(testDatabase)
		// Tiny cap so a normal entity exceeds it without allocating the real 64 MiB.
		val datasource = createDatasource(maxContentLength = 16)

		testDatabase.serverDatabase.projectQueries
			.createProject(userId, projectDef.name, projectDef.uuid.id)

		val result = datasource.storeEntity(
			owner,
			projectDef,
			entity,
			ApiProjectEntity.Type.SCENE,
			ApiProjectEntity.SceneEntity.serializer()
		)

		assertTrue(isFailure(result))
		val exception = result.exception
		assertIs<EntityTooLargeException>(exception)
		assertEquals(entityId, exception.id)
		assertEquals(16, exception.maxSize)

		// Nothing was written.
		val exists = testDatabase.serverDatabase.storyEntityQueries
			.checkExists(userId, 1, entityId.toLong())
			.executeAsOne()
		assertFalse(exists)
	}

	@Test
	fun `Get Project`() = runTest {
		setupEntities(testDatabase, contentEncryptor)
		val datasource = createDatasource()
		val project = datasource.getProject(owner, projectDef.uuid)
		assertEquals(projectDef, project)
	}

	@Test
	fun `Rename Project`() = runTest {
		val newProjectName = "New Project Name"
		setupEntities(testDatabase, contentEncryptor)
		val datasource = createDatasource()
		val success = datasource.renameProject(owner, projectDef.uuid, newProjectName)
		assertTrue(success)

		val renamed = datasource.getProject(owner, projectDef.uuid)
		assertEquals(newProjectName, renamed?.name)
	}

	@Test
	fun `Load Entity - Mixed Cipher Tags - Each Decrypts With Its Own Encryptor`() = runTest {
		setupAccount(testDatabase)
		testDatabase.serverDatabase.projectQueries
			.createProject(userId, projectDef.name, projectDef.uuid.id)

		val aesEntity = insertSceneEntityRaw(1, "aes content", contentEncryptor, contentEncryptor.cipherName())
		val plainEntity = insertSceneEntityRaw(2, "plain content", plaintextEncryptor, plaintextEncryptor.cipherName())
		val nullEntity = insertSceneEntityRaw(3, "null cipher content", plaintextEncryptor, cipherTag = null)

		val datasource = createDatasource()

		assertEquals(aesEntity, loadScene(datasource, 1))
		assertEquals(plainEntity, loadScene(datasource, 2))
		assertEquals(nullEntity, loadScene(datasource, 3))
	}

	@Test
	fun `Load Entity - Unknown Cipher Tag - Loud Failure`() = runTest {
		setupAccount(testDatabase)
		testDatabase.serverDatabase.projectQueries
			.createProject(userId, projectDef.name, projectDef.uuid.id)

		insertSceneEntityRaw(1, "content", plaintextEncryptor, cipherTag = "bogus:v9")

		val datasource = createDatasource()

		assertFailsWith<IllegalStateException> {
			datasource.loadEntity(
				owner, projectDef, 1,
				ApiProjectEntity.Type.SCENE,
				ApiProjectEntity.SceneEntity.serializer(),
			)
		}
	}

	@Test
	fun `Load Entity - AES Tag But Non-Ciphertext Content - Clean Failure`() = runTest {
		setupAccount(testDatabase)
		testDatabase.serverDatabase.projectQueries
			.createProject(userId, projectDef.name, projectDef.uuid.id)

		// Content stored as plaintext JSON but tagged as AES: decrypting it must fail
		// cleanly (not throw an uncaught crypto/Base64 exception).
		insertSceneEntityRaw(1, "content", plaintextEncryptor, cipherTag = contentEncryptor.cipherName())

		val result = createDatasource().loadEntity(
			owner, projectDef, 1,
			ApiProjectEntity.Type.SCENE,
			ApiProjectEntity.SceneEntity.serializer(),
		)

		assertTrue(isFailure(result))
	}

	@Test
	fun `Load Entity - Stale Cached Hash - Repaired On Read`() = runTest {
		setupAccount(testDatabase)
		testDatabase.serverDatabase.projectQueries
			.createProject(userId, projectDef.name, projectDef.uuid.id)

		// The hash column no longer matches the stored content (e.g. the hash
		// algorithm changed since the row was written). The content is the truth.
		val entity = insertSceneEntityRaw(
			1, "content", contentEncryptor, contentEncryptor.cipherName(),
			hash = "stale-hash",
		)

		val datasource = createDatasource()

		assertEquals(entity, loadScene(datasource, 1))
		assertEquals(entity.hash(), getRow(1).hash)
	}

	@Test
	fun `Store Entity - Cipher Is Orthogonal To Hash`() = runTest {
		val entity = ApiProjectEntity.SceneEntity(
			id = 1,
			name = "test",
			content = "test content",
			order = 0,
			path = listOf(0),
			sceneType = ApiSceneType.Scene,
			outline = "outline",
			notes = "notes",
		)

		setupAccount(testDatabase)
		testDatabase.serverDatabase.projectQueries
			.createProject(userId, projectDef.name, projectDef.uuid.id)

		val aesDatasource = createDatasource(activeEncryptor = contentEncryptor)
		assertTrue(
			aesDatasource.storeEntity(
				owner, projectDef, entity,
				ApiProjectEntity.Type.SCENE,
				ApiProjectEntity.SceneEntity.serializer(),
			).isSuccess
		)
		val afterAes = getRow(1)
		assertEquals(contentEncryptor.cipherName(), afterAes.cipher)

		val plainDatasource = createDatasource(activeEncryptor = plaintextEncryptor)
		assertTrue(
			plainDatasource.storeEntity(
				owner, projectDef, entity,
				ApiProjectEntity.Type.SCENE,
				ApiProjectEntity.SceneEntity.serializer(),
			).isSuccess
		)
		val afterPlain = getRow(1)
		assertEquals(plaintextEncryptor.cipherName(), afterPlain.cipher)

		assertEquals(afterAes.hash, afterPlain.hash)
		assertNotEquals(afterAes.content, afterPlain.content)
	}

	@Test
	fun `Store Entity - Note Bag Hash Follows The Stored Bag`() = runTest {
		setupAccount(testDatabase)
		testDatabase.serverDatabase.projectQueries
			.createProject(userId, projectDef.name, projectDef.uuid.id)
		val datasource = createDatasource()

		storeNote(datasource, testNote)
		assertEquals(PropertyBagHasher.EMPTY, getRow(1).bag_hash)

		storeNote(datasource, testNote.copy(props = testBag))
		assertEquals(PropertyBagHasher.hash(testBag), getRow(1).bag_hash)
		assertEquals(testNote.hash(), getRow(1).hash)
	}

	@Test
	fun `Load Entity - Stale Bag Hash - Repaired On Read`() = runTest {
		setupAccount(testDatabase)
		testDatabase.serverDatabase.projectQueries
			.createProject(userId, projectDef.name, projectDef.uuid.id)
		val datasource = createDatasource()
		storeNote(datasource, testNote.copy(props = testBag))
		testDatabase.serverDatabase.storyEntityQueries.updateHash(
			hash = testNote.hash(),
			bagHash = null,
			userId = userId,
			projectId = 1,
			id = 1,
		)

		val loaded = datasource.loadEntity(
			owner, projectDef, 1,
			ApiProjectEntity.Type.NOTE,
			ApiProjectEntity.NoteEntity.serializer(),
		)

		assertTrue(isSuccess(loaded))
		assertEquals(testBag, loaded.data.props)
		assertEquals(PropertyBagHasher.hash(testBag), getRow(1).bag_hash)
	}

	@Test
	fun `Get Entity Hashes - Bag Hash For Notes Only`() = runTest {
		setupEntities(testDatabase, contentEncryptor)
		val datasource = createDatasource()
		storeNote(datasource, testNote.copy(id = 20, props = testBag))
		val noteBags = mapOf(16 to PropertyBagHasher.EMPTY, 20 to PropertyBagHasher.hash(testBag))

		val all = datasource.getEntityHashes(owner, projectDef)
		assertEquals(noteBags, all.filter { it.bagHash != null }.associate { it.id to it.bagHash })

		val notes = datasource.getEntityHashes(owner, projectDef, ApiProjectEntity.Type.NOTE)
		assertEquals(noteBags, notes.associate { it.id to it.bagHash })

		val scenes = datasource.getEntityHashes(owner, projectDef, ApiProjectEntity.Type.SCENE)
		assertTrue(scenes.isNotEmpty() && scenes.all { it.bagHash == null })
	}

	private val testBag: PropertyBag = mapOf("board" to mapOf("color" to PropertyEntry("red", at = 1)))

	private val testNote = ApiProjectEntity.NoteEntity(
		id = 1,
		content = "note",
		created = Instant.fromEpochSeconds(123),
	)

	private suspend fun storeNote(datasource: ProjectEntityDatabaseDatasource, note: ApiProjectEntity.NoteEntity) {
		val result = datasource.storeEntity(
			owner, projectDef, note,
			ApiProjectEntity.Type.NOTE,
			ApiProjectEntity.NoteEntity.serializer(),
		)
		assertTrue(isSuccess(result))
	}

	private suspend fun loadScene(
		datasource: ProjectEntityDatabaseDatasource,
		entityId: Int,
	): ApiProjectEntity.SceneEntity {
		val result = datasource.loadEntity(
			owner, projectDef, entityId,
			ApiProjectEntity.Type.SCENE,
			ApiProjectEntity.SceneEntity.serializer(),
		)
		assertTrue(isSuccess(result))
		return result.data
	}

	private fun getRow(entityId: Long) =
		testDatabase.serverDatabase.storyEntityQueries
			.getEntity(userId, 1, entityId)
			.executeAsOne()

	private suspend fun insertSceneEntityRaw(
		id: Int,
		plaintextContent: String,
		encryptor: ContentEncryptor,
		cipherTag: String?,
		hash: String? = null,
	): ApiProjectEntity.SceneEntity {
		val entity = ApiProjectEntity.SceneEntity(
			id = id,
			name = "scene $id",
			content = plaintextContent,
			order = 0,
			path = listOf(0),
			sceneType = ApiSceneType.Scene,
			outline = "",
			notes = "",
		)
		val jsonString = json.encodeToString(ApiProjectEntity.SceneEntity.serializer(), entity)
		val cipherSecret =
			testDatabase.serverDatabase.accountQueries.getAccount(1).executeAsOne().cipher_secret
		val content = encryptor.encrypt(jsonString, cipherSecret)

		testDatabase.serverDatabase.storyEntityQueries.insertNew(
			userId = 1,
			projectId = 1,
			id = id.toLong(),
			type = ApiProjectEntity.Type.SCENE.toStringId(),
			content = content,
			cipher = cipherTag,
			hash = hash ?: entity.hash(),
			bagHash = null,
		)
		return entity
	}

	private fun setupAccount(testDatabase: SharedPostgresTestDatabase) {
		testDatabase.serverDatabase.accountQueries.createAccount(
			email = "test@test.com",
			password_hash = "hash",
			cipher_secret = cipherSecretGenerator.generateToken(),
			is_admin = false,
		)
	}

	private fun setupEntities(testDatabase: SharedPostgresTestDatabase, encryptor: ContentEncryptor) {
		setupAccount(testDatabase)

		testDatabase.serverDatabase.projectQueries.insertProject(
			uuid = projectDef.uuid.id,
			name = projectDef.name,
			userId = 1,
			lastSync = Instant.parse("2023-10-03T17:08:13Z"),
			lastId = 20,
		)

		insertEntity(testDatabase, 1, ApiProjectEntity.Type.SCENE, encryptor)
		insertEntity(testDatabase, 2, ApiProjectEntity.Type.SCENE, encryptor)
		insertDeletedEntity(testDatabase, 3)
		insertEntity(testDatabase, 4, ApiProjectEntity.Type.SCENE, encryptor)
		insertEntity(testDatabase, 5, ApiProjectEntity.Type.SCENE, encryptor)
		insertEntity(testDatabase, 6, ApiProjectEntity.Type.SCENE_DRAFT, encryptor)
		insertEntity(testDatabase, 7, ApiProjectEntity.Type.SCENE_DRAFT, encryptor)
		insertDeletedEntity(testDatabase, 8)
		insertDeletedEntity(testDatabase, 9)
		insertEntity(testDatabase, 10, ApiProjectEntity.Type.TIMELINE_EVENT, encryptor)
		insertDeletedEntity(testDatabase, 11)
		insertEntity(testDatabase, 12, ApiProjectEntity.Type.ENCYCLOPEDIA_ENTRY, encryptor)
		insertDeletedEntity(testDatabase, 13)
		insertEntity(testDatabase, 14, ApiProjectEntity.Type.ENCYCLOPEDIA_ENTRY, encryptor)
		insertEntity(testDatabase, 15, ApiProjectEntity.Type.SCENE, encryptor)
		insertEntity(testDatabase, 16, ApiProjectEntity.Type.NOTE, encryptor)
		insertDeletedEntity(testDatabase, 17)
		insertDeletedEntity(testDatabase, 18)
		insertDeletedEntity(testDatabase, 19)
		insertEntity(testDatabase, 20, ApiProjectEntity.Type.NOTE, encryptor)
	}

	private fun insertEntity(
		testDatabase: SharedPostgresTestDatabase,
		id: Long,
		type: ApiProjectEntity.Type,
		encryptor: ContentEncryptor
	) {
		val cipherSecret =
			testDatabase.serverDatabase.accountQueries.getAccount(1).executeAsOne().cipher_secret

		testDatabase.serverDatabase.storyEntityQueries.insertNew(
			userId = 1,
			projectId = 1,
			id = id,
			type = type.toStringId(),
			content = runBlocking { encryptor.encrypt("test-content", cipherSecret) },
			cipher = contentEncryptor.cipherName(),
			hash = "test-hash",
			bagHash = null,
		)
	}

	private fun insertDeletedEntity(testDatabase: SharedPostgresTestDatabase, id: Long) {
		testDatabase.serverDatabase.deletedEntityQueries.markEntityDeleted(
			userId = 1,
			projectId = 1,
			id = id,
		)
	}
}