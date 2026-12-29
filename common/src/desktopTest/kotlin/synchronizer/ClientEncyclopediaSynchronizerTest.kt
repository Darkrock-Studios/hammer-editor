package synchronizer

import ENCYCLOPEDIA_ONLY_PROJECT_NAME
import com.darkrockstudios.apps.hammer.base.http.SaveEntityResponse
import com.darkrockstudios.apps.hammer.base.http.ApiErrorCode
import com.darkrockstudios.apps.hammer.base.http.HttpResponseError
import com.darkrockstudios.apps.hammer.common.server.HttpFailureException
import io.ktor.http.HttpStatusCode
import kotlin.test.assertFailsWith
import com.darkrockstudios.apps.hammer.base.http.synchronizer.EntityConflictException
import com.darkrockstudios.apps.hammer.base.http.synchronizer.EntityHasher
import com.darkrockstudios.apps.hammer.base.timeline.TimelineKind
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaDatasource
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaRepository
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaService
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.StatisticsRepository
import com.darkrockstudios.apps.hammer.common.data.references.ReferenceIndexDatasource
import com.darkrockstudios.apps.hammer.common.data.references.ReferenceIndexRepository
import com.darkrockstudios.apps.hammer.common.data.references.ReferenceRemapper
import com.darkrockstudios.apps.hammer.common.data.references.TimelineReferenceRemapper
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogLevel
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogMessage
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers.ClientEncyclopediaSynchronizer
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineDatasource
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineEvent
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineRepository
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.fileio.ExternalFileIo
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import com.darkrockstudios.apps.hammer.common.util.StrRes
import createProject
import getProjectDef
import io.mockk.MockKAnnotations
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.mockk
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import net.peanuuutz.tomlkt.Toml
import okio.fakefilesystem.FakeFileSystem
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import repositories.encyclopedia.entry1
import repositories.encyclopedia.entry2
import utils.BaseTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Classical-style: drives a real [EncyclopediaRepository] / [EncyclopediaService] /
 * [EncyclopediaDatasource] over a [FakeFileSystem] seeded from the "Encyclopedia Only"
 * fixture (entry 1 = PERSON, entry 2 = PLACE). Only true boundaries are mocked: the
 * network ([ServerProjectApi]) and leaf side-effect collaborators. Assertions are made
 * against observable state (files on disk, returned entities) rather than interactions.
 */
class ClientEncyclopediaSynchronizerTest : BaseTest() {

	private val projectDef = getProjectDef(ENCYCLOPEDIA_ONLY_PROJECT_NAME)

	@MockK(relaxed = true)
	private lateinit var serverProjectApi: ServerProjectApi

	@MockK(relaxed = true)
	private lateinit var idAllocator: IdAllocator

	@MockK(relaxed = true)
	private lateinit var externalFileIo: ExternalFileIo

	@MockK
	private lateinit var syncJournal: SyncJournal

	@MockK(relaxed = true)
	private lateinit var statisticsRepository: StatisticsRepository

	private val strRes: StrRes = object : StrRes {
		override suspend fun get(str: StringResource) = "test"
		override suspend fun get(str: StringResource, vararg args: Any) = "test"
		override suspend fun get(str: PluralStringResource, quantity: Int, vararg args: Any) = "test"
	}

	private lateinit var fileSystem: FakeFileSystem
	private lateinit var toml: Toml
	private lateinit var datasource: EncyclopediaDatasource
	private lateinit var repository: EncyclopediaRepository
	private lateinit var service: EncyclopediaService
	private lateinit var remapper: RecordingReferenceRemapper
	private lateinit var timeLineRepository: TimeLineRepository

	private class RecordingReferenceRemapper : ReferenceRemapper {
		val remaps = mutableListOf<Pair<Int, Int>>()
		var rewritten: Set<Int> = emptySet()
		override suspend fun remapEntryReferences(oldEntryId: Int, newEntryId: Int): Set<Int> {
			remaps.add(oldEntryId to newEntryId)
			return rewritten
		}
	}

	@BeforeEach
	override fun setup() {
		super.setup()
		MockKAnnotations.init(this, relaxUnitFun = true)

		every { syncJournal.recordsChanges() } returns false

		fileSystem = FakeFileSystem()
		toml = createTomlSerializer()
		createProject(fileSystem, ENCYCLOPEDIA_ONLY_PROJECT_NAME)

		// Koin must be running before the repository is built — its init resolves a
		// project scope and injects a dispatcher. The scoped providers below are lazy,
		// so they safely close over the lateinit collaborators assigned afterward.
		setupKoin(module {
			scope<ProjectDefScope> {
				scoped { projectDef }
				scoped { repository }
				scoped { service }
				scoped { datasource }
				scoped<ReferenceRemapper> { remapper }
				scoped { TimelineReferenceRemapper(timeLineRepository) }
				scoped { syncJournal }
			}
		})

		datasource = EncyclopediaDatasource(
			projectDef = projectDef,
			toml = toml,
			fileSystem = fileSystem,
		)
		repository = EncyclopediaRepository(
			projectDef = projectDef,
			idAllocator = idAllocator,
			datasource = datasource,
			syncJournal = syncJournal,
		)
		val referenceIndexDatasource = ReferenceIndexDatasource(fileSystem, toml, projectDef)
		val referenceIndexRepository = ReferenceIndexRepository(projectDef, referenceIndexDatasource)
		timeLineRepository = TimeLineRepository(projectDef, idAllocator, TimeLineDatasource(fileSystem, toml)).initialize()
		service = EncyclopediaService(
			repository = repository,
			statisticsRepository = statisticsRepository,
			referenceIndexRepository = referenceIndexRepository,
			imagesRepository = mockk(relaxed = true),
			externalFileIo = externalFileIo,
			timeLineRepository = timeLineRepository,
		)
		remapper = RecordingReferenceRemapper()
	}

	private fun newSynchronizer() = ClientEncyclopediaSynchronizer(
		projectDef = projectDef,
		serverProjectApi = serverProjectApi,
		strRes = strRes,
	)

	@Test
	fun `ownsEntity reflects which entries exist locally`() = runTest {
		val sync = newSynchronizer()
		sync.prepareForSync()

		assertTrue(sync.ownsEntity(entry1().id))
		assertTrue(sync.ownsEntity(entry2().id))
		assertFalse(sync.ownsEntity(999))
	}

	@Test
	fun `createEntityForId mirrors the stored entry`() = runTest {
		val sync = newSynchronizer()

		val entity = sync.createEntityForId(entry1().id)

		assertEquals(entry1().id, entity.id)
		assertEquals(entry1().name, entity.name)
		assertEquals(EntryType.PERSON.text, entity.entryType)
		assertEquals(entry1().text, entity.text)
		assertEquals(entry1().tags, entity.tags)
		assertTrue(entity.images.isEmpty())
	}

	@Test
	fun `createEntityForId carries the entry's image ids in order`() = runTest {
		repository.addEntryImage(entry1().toDef(projectDef), 12)
		repository.addEntryImage(entry1().toDef(projectDef), 4)

		val entity = newSynchronizer().createEntityForId(entry1().id)

		assertEquals(listOf(12, 4), entity.images)
	}

	@Test
	fun `getEntityHash matches the API model hash, with and without images`() = runTest {
		val sync = newSynchronizer()
		assertEquals(sync.createEntityForId(entry1().id).hash(), sync.getEntityHash(entry1().id))

		repository.addEntryImage(entry1().toDef(projectDef), 12)
		repository.addEntryImage(entry1().toDef(projectDef), 4)
		assertEquals(sync.createEntityForId(entry1().id).hash(), sync.getEntityHash(entry1().id))

		repository.setPrimaryImage(entry1().toDef(projectDef), 4)
		val reordered = sync.getEntityHash(entry1().id)
		assertEquals(sync.createEntityForId(entry1().id).hash(), reordered)
	}

	@Test
	fun `getEntityHash is deterministic and entry-specific`() = runTest {
		val sync = newSynchronizer()

		assertEquals(sync.getEntityHash(entry1().id), sync.getEntityHash(entry1().id))
		assertNotEquals(sync.getEntityHash(entry1().id), sync.getEntityHash(entry2().id))
	}

	@Test
	fun `storeEntity creates a brand-new entry on disk`() = runTest {
		val sync = newSynchronizer()
		val serverEntity = sync.createEntityForId(entry1().id).copy(
			id = 50,
			name = "Imported",
			text = "From the server",
		)

		val stored = sync.storeEntity(serverEntity, syncId = "sync", onLog = {})
		assertTrue(stored)

		val def = repository.findEntryDef(50)
		assertNotNull(def)
		val loaded = repository.loadEntry(50).entry
		assertEquals("Imported", loaded.name)
		assertEquals("From the server", loaded.text)
	}

	@Test
	fun `storeEntity updates an existing entry in place`() = runTest {
		val sync = newSynchronizer()
		val serverEntity = sync.createEntityForId(entry1().id).copy(
			name = entry1().name,
			text = "Server-updated text",
			tags = setOf("server-tag"),
		)

		val stored = sync.storeEntity(serverEntity, syncId = "sync", onLog = {})
		assertTrue(stored)

		val loaded = repository.loadEntry(entry1().id).entry
		assertEquals("Server-updated text", loaded.text)
		assertEquals(setOf("server-tag"), loaded.tags)
	}

	@Test
	fun `storeEntity stores the server's image ids as given, with a stable hash`() = runTest {
		val sync = newSynchronizer()
		// Image 77 has not arrived on this device; the reference is kept anyway.
		val serverEntity = sync.createEntityForId(entry1().id).copy(images = listOf(77, 5))

		sync.storeEntity(serverEntity, syncId = "sync", onLog = {})

		assertEquals(listOf(77, 5), repository.loadEntry(entry1().id).entry.images)
		assertEquals(serverEntity.hash(), sync.getEntityHash(entry1().id))
	}

	@Test
	fun `storeEntity clears the images when the server has none`() = runTest {
		repository.addEntryImage(entry1().toDef(projectDef), 12)
		val sync = newSynchronizer()
		val serverEntity = sync.createEntityForId(entry1().id).copy(images = emptyList())

		sync.storeEntity(serverEntity, syncId = "sync", onLog = {})

		assertTrue(repository.loadEntry(entry1().id).entry.images.isEmpty())
		assertEquals(serverEntity.hash(), sync.getEntityHash(entry1().id))
	}

	@Test
	fun `storeEntity creates a new entry with the server's images`() = runTest {
		val sync = newSynchronizer()
		val serverEntity = sync.createEntityForId(entry1().id).copy(id = 60, name = "New", images = listOf(8))

		sync.storeEntity(serverEntity, syncId = "sync", onLog = {})

		assertEquals(listOf(8), repository.loadEntry(60).entry.images)
		assertEquals(serverEntity.hash(), sync.getEntityHash(60))
	}

	@Test
	fun `storeEntity creates a new entry with a tag over the input limit as given`() = runTest {
		val sync = newSynchronizer()
		val serverEntity = sync.createEntityForId(entry1().id).copy(id = 50, name = "Imported", tags = setOf(OVER_LIMIT_TAG))

		val stored = sync.storeEntity(serverEntity, syncId = "sync", onLog = {})

		assertTrue(stored)
		assertEquals(serverEntity.hash(), sync.getEntityHash(50))
	}

	@Test
	fun `storeEntity creates a new entry with an alias over the input limit as given`() = runTest {
		val sync = newSynchronizer()
		val serverEntity =
			sync.createEntityForId(entry1().id).copy(id = 50, name = "Imported", aliases = listOf(OVER_LIMIT_ALIAS))

		val stored = sync.storeEntity(serverEntity, syncId = "sync", onLog = {})

		assertTrue(stored)
		assertEquals(serverEntity.hash(), sync.getEntityHash(50))
	}

	@Test
	fun `storeEntity creates a new entry with a name over the input limit as given`() = runTest {
		val sync = newSynchronizer()
		val serverEntity = sync.createEntityForId(entry1().id).copy(id = 50, name = OVER_LIMIT_NAME)

		val stored = sync.storeEntity(serverEntity, syncId = "sync", onLog = {})

		assertTrue(stored)
		assertEquals(OVER_LIMIT_NAME, repository.findEntryDef(50)?.name)
		assertEquals(serverEntity.hash(), sync.getEntityHash(50))
	}

	@Test
	fun `storeEntity updates an existing entry from a server copy over the input limits`() = runTest {
		val sync = newSynchronizer()
		val serverEntity = sync.createEntityForId(entry1().id).copy(
			name = OVER_LIMIT_NAME,
			text = "Server-updated text",
			tags = setOf(OVER_LIMIT_TAG),
			aliases = listOf(OVER_LIMIT_ALIAS),
		)

		val stored = sync.storeEntity(serverEntity, syncId = "sync", onLog = {})

		assertTrue(stored)
		assertEquals(serverEntity.hash(), sync.getEntityHash(entry1().id))
		assertEquals(listOf(OVER_LIMIT_NAME), repository.readEntryDefs().filter { it.id == entry1().id }.map { it.name })
	}

	@Test
	fun `storeEntity does not mark a downloaded entry for upload`() = runTest {
		every { syncJournal.recordsChanges() } returns true
		coEvery { syncJournal.isEntityDirty(any()) } returns false
		val sync = newSynchronizer()
		val serverEntity = sync.createEntityForId(entry1().id).copy(text = "Server-updated text")

		sync.storeEntity(serverEntity, syncId = "sync", onLog = {})

		coVerify(exactly = 0) { syncJournal.markEntityAsDirty(any()) }
	}

	@Test
	fun `storeEntity reports an update with an unwritable name and keeps the old entry`() = runTest {
		val sync = newSynchronizer()
		val serverEntity = sync.createEntityForId(entry1().id).copy(
			name = "Entry~1",
			text = "Server-updated text",
		)
		val logs = mutableListOf<SyncLogMessage>()

		val stored = sync.storeEntity(serverEntity, syncId = "sync", onLog = { logs.add(it) })

		assertFalse(stored)
		assertEquals(SyncLogLevel.WARN, logs.single().level)
		assertEquals(entry1().text, repository.loadEntry(entry1().id).entry.text)
	}

	@Test
	fun `storeEntity reports a new entry with a blank name and creates nothing`() = runTest {
		val sync = newSynchronizer()
		val serverEntity = sync.createEntityForId(entry1().id).copy(id = 50, name = "  ")
		val logs = mutableListOf<SyncLogMessage>()

		val stored = sync.storeEntity(serverEntity, syncId = "sync", onLog = { logs.add(it) })

		assertFalse(stored)
		assertEquals(SyncLogLevel.WARN, logs.single().level)
		assertNull(repository.findEntryDef(50))
	}

	@Test
	fun `storeEntity stores a new entry whose file name is exactly at the limit`() = runTest {
		val sync = newSynchronizer()
		// "person~50~<name>.toml" is exactly 255 bytes.
		val name = "n".repeat(255 - "person~50~.toml".length)
		val serverEntity = sync.createEntityForId(entry1().id).copy(id = 50, name = name, entryType = EntryType.PERSON.text)

		val stored = sync.storeEntity(serverEntity, syncId = "sync", onLog = {})

		assertTrue(stored)
		assertEquals(name, repository.findEntryDef(50)?.name)
	}

	@Test
	fun `storeEntity refuses a new entry whose file name is one byte past the limit and writes nothing`() = runTest {
		val sync = newSynchronizer()
		val name = "n".repeat(255 - "person~50~.toml".length + 1)
		val serverEntity = sync.createEntityForId(entry1().id).copy(id = 50, name = name, entryType = EntryType.PERSON.text)
		val filesBefore = fileSystem.allPaths

		val stored = sync.storeEntity(serverEntity, syncId = "sync", onLog = {})

		assertFalse(stored)
		assertNull(repository.findEntryDef(50))
		assertEquals(filesBefore, fileSystem.allPaths)
	}

	@Test
	fun `storeEntity reports a new entry whose name no file system accepts and creates nothing`() = runTest {
		val sync = newSynchronizer()
		val unwritableNames = listOf("Bad\u0000Name", "名".repeat(90))

		val stored = unwritableNames.mapIndexed { i, name ->
			val serverEntity = sync.createEntityForId(entry1().id).copy(id = 50 + i, name = name)
			sync.storeEntity(serverEntity, syncId = "sync", onLog = {})
		}

		assertEquals(listOf(false, false), stored)
		assertNull(repository.findEntryDef(50))
		assertNull(repository.findEntryDef(51))
	}

	@Test
	fun `hashEntities covers every entry except the excluded new ids`() = runTest {
		val sync = newSynchronizer()
		sync.prepareForSync()

		val all = sync.hashEntities(emptyList())
		assertEquals(setOf(entry1().id, entry2().id), all.map { it.id }.toSet())

		val excluding2 = sync.hashEntities(listOf(entry2().id))
		assertEquals(setOf(entry1().id), excluding2.map { it.id }.toSet())
		assertEquals(sync.getEntityHash(entry1().id), excluding2.single().hash)
	}

	@Test
	fun `deleteEntityLocal removes the entry and emits a log`() = runTest {
		val logs = mutableListOf<SyncLogMessage>()
		val sync = newSynchronizer()

		sync.deleteEntityLocal(entry1().id, onLog = { logs.add(it) })

		assertNull(repository.findEntryDef(entry1().id))
		assertEquals(1, logs.size)
	}

	@Test
	fun `deleteEntityLocal leaves the timeline to the deleting device`() = runTest {
		val placement = TimeLineEvent(id = 20, order = 0, kind = TimelineKind.ENTRY, subject = entry1().id)
		timeLineRepository.updateEvent(placement, markForSync = false)

		newSynchronizer().deleteEntityLocal(entry1().id, onLog = {})

		assertNull(repository.findEntryDef(entry1().id))
		assertEquals(placement, timeLineRepository.loadTimeline().events.single())
	}

	@Test
	fun `reIdEntity returns scene and timeline referrers together`() = runTest {
		timeLineRepository.updateEvent(
			TimeLineEvent(id = 20, order = 0, kind = TimelineKind.ENTRY, subject = entry2().id),
			markForSync = false,
		)
		timeLineRepository.updateEvent(
			TimeLineEvent(id = 21, order = 1, title = "Siege", references = setOf(entry2().id)),
			markForSync = false,
		)
		timeLineRepository.updateEvent(TimeLineEvent(id = 22, order = 2, title = "Other"), markForSync = false)
		remapper.rewritten = setOf(3, 4)

		val referrers = newSynchronizer().reIdEntity(oldId = entry2().id, newId = 7)

		assertEquals(setOf(3, 4, 20, 21), referrers)
		val events = timeLineRepository.loadTimeline().events.associateBy { it.id }
		assertEquals(7, events.getValue(20).subject)
		assertEquals(setOf(7), events.getValue(21).references)
	}

	@Test
	fun `reIdEntity moves the entry on disk and remaps references`() = runTest {
		val sync = newSynchronizer()

		val oldPath = datasource.getEntryPath(entry2().toDef(projectDef)).toOkioPath()
		assertTrue(fileSystem.exists(oldPath))

		remapper.rewritten = setOf(3, 4)
		val referrers = sync.reIdEntity(oldId = entry2().id, newId = 7)

		// The scenes whose references were rewritten must be uploaded in the same sync.
		assertEquals(setOf(3, 4), referrers)
		assertFalse(fileSystem.exists(oldPath))
		val newPath = datasource.getEntryPath(entry2().copy(id = 7).toDef(projectDef)).toOkioPath()
		assertTrue(fileSystem.exists(newPath))
		assertEquals(listOf(entry2().id to 7), remapper.remaps)
	}

	/** Leaves the files as they are when a re-ID stops after moving the entry's file. */
	private fun moveEntryFileOnly(newId: Int) = fileSystem.atomicMove(
		datasource.getEntryPath(entry2().toDef(projectDef)).toOkioPath(),
		datasource.getEntryPath(entry2().copy(id = newId).toDef(projectDef)).toOkioPath(),
	)

	@Test
	fun `finishReId replaces the old id in a moved entry and remaps references`() = runTest {
		moveEntryFileOnly(7)
		repository.loadEntriesImperative()
		timeLineRepository.updateEvent(
			TimeLineEvent(id = 20, order = 0, kind = TimelineKind.ENTRY, subject = entry2().id),
			markForSync = false,
		)
		remapper.rewritten = setOf(3)

		val referrers = newSynchronizer().finishReId(oldId = entry2().id, newId = 7)

		assertEquals(setOf(3, 20), referrers)
		assertEquals(entry2().copy(id = 7), datasource.loadEntry(datasource.getEntryPath(7)).entry)
		assertEquals(7, timeLineRepository.loadTimeline().events.single().subject)
	}

	@Test
	fun `finishReId leaves an unreadable entry as it is and still remaps references`() = runTest {
		moveEntryFileOnly(7)
		repository.loadEntriesImperative()
		val path = datasource.getEntryPath(7).toOkioPath()
		fileSystem.write(path) { writeUtf8("not an entry") }
		remapper.rewritten = setOf(3)

		val referrers = newSynchronizer().finishReId(oldId = entry2().id, newId = 7)

		assertEquals(setOf(3), referrers)
		assertEquals("not an entry", fileSystem.read(path) { readUtf8() })
	}

	@Test
	fun `uploadEntity sends the entity and reports the synced hash on success`() = runTest {
		val sync = newSynchronizer()
		coEvery {
			serverProjectApi.uploadEntity(any(), any(), any(), any(), any())
		} returns Result.success(SaveEntityResponse(saved = true))

		val synced = mutableListOf<Pair<Int, String>>()
		val logs = mutableListOf<SyncLogMessage>()

		val result = sync.uploadEntity(
			id = entry1().id,
			syncId = "sync",
			originalHash = "old-hash",
			onConflict = { error("no conflict expected") },
			onLog = { logs.add(it) },
			onSynced = { id, hash -> synced.add(id to hash) },
		)

		assertTrue(result)
		assertEquals(listOf(entry1().id to sync.getEntityHash(entry1().id)), synced)
		coVerify {
			serverProjectApi.uploadEntity(
				projectDef.id,
				match { it.id == entry1().id },
				"old-hash",
				"sync",
				false,
			)
		}
	}

	@Test
	fun `uploadEntity passes the force flag through to the server`() = runTest {
		val sync = newSynchronizer()
		coEvery {
			serverProjectApi.uploadEntity(any(), any(), any(), any(), any())
		} returns Result.success(SaveEntityResponse(saved = true))

		sync.uploadEntity(
			id = entry1().id,
			syncId = "sync",
			originalHash = null,
			onConflict = { error("no conflict expected") },
			onLog = {},
			force = true,
		)

		coVerify { serverProjectApi.uploadEntity(any(), any(), any(), any(), true) }
	}

	@Test
	fun `uploadEntity returns false and does not report synced on a non-conflict failure`() = runTest {
		val sync = newSynchronizer()
		coEvery {
			serverProjectApi.uploadEntity(any(), any(), any(), any(), any())
		} returns Result.failure(RuntimeException("server exploded"))

		val synced = mutableListOf<Pair<Int, String>>()

		val result = sync.uploadEntity(
			id = entry1().id,
			syncId = "sync",
			originalHash = null,
			onConflict = { error("no conflict expected") },
			onLog = {},
			onSynced = { id, hash -> synced.add(id to hash) },
		)

		assertFalse(result)
		assertTrue(synced.isEmpty())
	}

	@Test
	fun `uploadEntity fails the sync when the server no longer has its session`() = runTest {
		val sync = newSynchronizer()
		val sessionGone = HttpFailureException(
			HttpStatusCode.BadRequest,
			HttpResponseError(error = "Invalid Sync ID", displayMessage = "nope", errorCode = ApiErrorCode.SYNC_SESSION_INVALID),
		)
		coEvery {
			serverProjectApi.uploadEntity(any(), any(), any(), any(), any())
		} returns Result.failure(sessionGone)

		val thrown = assertFailsWith<HttpFailureException> {
			sync.uploadEntity(
				id = entry1().id,
				syncId = "sync",
				originalHash = null,
				onConflict = { error("no conflict expected") },
				onLog = {},
			)
		}

		assertEquals(ApiErrorCode.SYNC_SESSION_INVALID, thrown.error.errorCode)
	}

	@Test
	fun `uploadEntity fails the sync when the server loses its session during a conflict resolution`() = runTest {
		val sync = newSynchronizer()
		val serverVersion = sync.createEntityForId(entry1().id).copy(text = "server's version")
		val resolved = sync.createEntityForId(entry1().id).copy(text = "merged resolution")
		val sessionGone = HttpFailureException(
			HttpStatusCode.BadRequest,
			HttpResponseError(error = "Invalid Sync ID", displayMessage = "nope", errorCode = ApiErrorCode.SYNC_SESSION_INVALID),
		)
		coEvery {
			serverProjectApi.uploadEntity(any(), any(), "old-hash", any(), false)
		} returns Result.failure(EntityConflictException.EncyclopediaEntryConflictException(serverVersion))
		coEvery {
			serverProjectApi.uploadEntity(any(), any(), null, any(), true)
		} returns Result.failure(sessionGone)
		val synced = mutableListOf<Pair<Int, String>>()

		launch { sync.conflictResolution.send(resolved) }
		val thrown = assertFailsWith<HttpFailureException> {
			sync.uploadEntity(
				id = entry1().id,
				syncId = "sync",
				originalHash = "old-hash",
				onConflict = {},
				onLog = {},
				onSynced = { id, hash -> synced.add(id to hash) },
			)
		}

		assertEquals(ApiErrorCode.SYNC_SESSION_INVALID, thrown.error.errorCode)
		assertTrue(synced.isEmpty())
		assertEquals(entry1().text, repository.loadEntry(entry1().id).entry.text)
	}

	@Test
	fun `uploadEntity resolves a conflict by re-uploading and storing the resolved entity`() = runTest {
		val sync = newSynchronizer()
		val serverVersion = sync.createEntityForId(entry1().id).copy(text = "server's version")
		val resolved = sync.createEntityForId(entry1().id).copy(text = "merged resolution")

		coEvery {
			serverProjectApi.uploadEntity(any(), any(), "old-hash", any(), false)
		} returns Result.failure(EntityConflictException.EncyclopediaEntryConflictException(serverVersion))
		coEvery {
			serverProjectApi.uploadEntity(any(), any(), null, any(), true)
		} returns Result.success(SaveEntityResponse(saved = true))

		val conflicted = mutableListOf<Int>()
		val synced = mutableListOf<Pair<Int, String>>()

		launch { sync.conflictResolution.send(resolved) }
		val result = sync.uploadEntity(
			id = entry1().id,
			syncId = "sync",
			originalHash = "old-hash",
			onConflict = { conflicted.add(it.id) },
			onLog = {},
			onSynced = { id, hash -> synced.add(id to hash) },
		)

		assertTrue(result)
		assertEquals(listOf(entry1().id), conflicted)
		assertEquals(listOf(entry1().id to resolved.hash()), synced)
		assertEquals("merged resolution", repository.loadEntry(entry1().id).entry.text)
	}

	@Test
	fun `uploadEntity stores a conflict resolved with a copy over the input limits and reports it synced`() = runTest {
		val sync = newSynchronizer()
		val serverVersion = sync.createEntityForId(entry1().id).copy(text = "server's version")
		val resolved = sync.createEntityForId(entry1().id).copy(
			text = "merged resolution",
			tags = setOf(OVER_LIMIT_TAG),
		)

		coEvery {
			serverProjectApi.uploadEntity(any(), any(), "old-hash", any(), false)
		} returns Result.failure(EntityConflictException.EncyclopediaEntryConflictException(serverVersion))
		coEvery {
			serverProjectApi.uploadEntity(any(), any(), null, any(), true)
		} returns Result.success(SaveEntityResponse(saved = true))

		val synced = mutableListOf<Pair<Int, String>>()

		launch { sync.conflictResolution.send(resolved) }
		val result = sync.uploadEntity(
			id = entry1().id,
			syncId = "sync",
			originalHash = "old-hash",
			onConflict = {},
			onLog = {},
			onSynced = { id, hash -> synced.add(id to hash) },
		)

		assertTrue(result)
		assertEquals(listOf(entry1().id to resolved.hash()), synced)
		assertEquals(resolved.hash(), sync.getEntityHash(entry1().id))
	}

	@Test
	fun `uploadEntity does not report a resolved conflict as synced when storing it locally fails`() = runTest {
		val sync = newSynchronizer()
		val serverVersion = sync.createEntityForId(entry1().id).copy(text = "server's version")
		val resolved = sync.createEntityForId(entry1().id).copy(
			name = "Entry~1",
			text = "merged resolution",
		)

		coEvery {
			serverProjectApi.uploadEntity(any(), any(), "old-hash", any(), false)
		} returns Result.failure(EntityConflictException.EncyclopediaEntryConflictException(serverVersion))
		coEvery {
			serverProjectApi.uploadEntity(any(), any(), null, any(), true)
		} returns Result.success(SaveEntityResponse(saved = true))

		val synced = mutableListOf<Pair<Int, String>>()

		launch { sync.conflictResolution.send(resolved) }
		val result = sync.uploadEntity(
			id = entry1().id,
			syncId = "sync",
			originalHash = "old-hash",
			onConflict = {},
			onLog = {},
			onSynced = { id, hash -> synced.add(id to hash) },
		)

		assertFalse(result)
		assertTrue(synced.isEmpty())
		assertEquals(entry1().text, repository.loadEntry(entry1().id).entry.text)
	}

	@Test
	fun `uploadEntity returns false when conflict resolution upload fails`() = runTest {
		val sync = newSynchronizer()
		val serverVersion = sync.createEntityForId(entry1().id).copy(text = "server's version")
		val resolved = sync.createEntityForId(entry1().id).copy(text = "merged resolution")

		coEvery {
			serverProjectApi.uploadEntity(any(), any(), "old-hash", any(), false)
		} returns Result.failure(EntityConflictException.EncyclopediaEntryConflictException(serverVersion))
		coEvery {
			serverProjectApi.uploadEntity(any(), any(), null, any(), true)
		} returns Result.failure(RuntimeException("resolution rejected"))

		launch { sync.conflictResolution.send(resolved) }
		val result = sync.uploadEntity(
			id = entry1().id,
			syncId = "sync",
			originalHash = "old-hash",
			onConflict = {},
			onLog = {},
		)

		assertFalse(result)
	}

	private companion object {
		val OVER_LIMIT_TAG = "t".repeat(EncyclopediaRepository.MAX_TAG_SIZE + 1)
		val OVER_LIMIT_ALIAS = "a".repeat(EncyclopediaRepository.MAX_NAME_SIZE + 1)
		val OVER_LIMIT_NAME = "n".repeat(EncyclopediaRepository.MAX_NAME_SIZE + 1)
	}
}
