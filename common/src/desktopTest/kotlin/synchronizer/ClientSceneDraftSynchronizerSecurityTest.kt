package synchronizer

import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.validate.ProjectNameValidator
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.drafts.SceneDraftRepository
import com.darkrockstudios.apps.hammer.common.data.drafts.SceneDraftsDatasource
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogLevel
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogMessage
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers.ClientSceneDraftSynchronizer
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import com.darkrockstudios.apps.hammer.common.util.StrRes
import createProject
import getProjectDef
import io.mockk.MockKAnnotations
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import kotlinx.coroutines.test.runTest
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import utils.BaseTest
import utils.TestStrRes
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Classical-style: drives a real [SceneDraftRepository] / [SceneDraftsDatasource] over a
 * [FakeFileSystem] seeded from the "Test Project 2" fixture. Only the network boundary is
 * mocked. Asserts observable filesystem outcomes (no file escapes the drafts directory).
 */
class ClientSceneDraftSynchronizerSecurityTest : BaseTest() {

	private val projectDef = getProjectDef(PROJECT_2_NAME)
	private val strRes: StrRes = TestStrRes()

	@MockK(relaxed = true)
	private lateinit var serverProjectApi: ServerProjectApi

	@MockK(relaxed = true)
	private lateinit var idAllocator: IdAllocator

	@MockK(relaxed = true)
	private lateinit var clock: Clock

	@MockK(relaxed = true)
	private lateinit var syncJournal: SyncJournal

	private lateinit var ffs: FakeFileSystem
	private lateinit var repository: SceneDraftRepository
	private lateinit var datasource: SceneDraftsDatasource

	@BeforeEach
	override fun setup() {
		super.setup()
		MockKAnnotations.init(this, relaxUnitFun = true)

		ffs = FakeFileSystem()
		createProject(ffs, PROJECT_2_NAME)

		datasource = SceneDraftsDatasource(projectDef, ffs)

		setupKoin(module {
			single { idAllocator }
			single { clock }
			scope<ProjectDefScope> {
				scoped { projectDef }
				scoped { repository }
				scoped { syncJournal }
			}
		})

		repository = SceneDraftRepository(projectDef, datasource, clock)
	}

	private fun newSynchronizer() = ClientSceneDraftSynchronizer(
		projectDef = projectDef,
		serverProjectApi = serverProjectApi,
		strRes = strRes,
	)

	private fun draftEntity(name: String) = ApiProjectEntity.SceneDraftEntity(
		id = 500,
		sceneId = 1,
		created = Instant.fromEpochSeconds(1000),
		name = name,
		content = "PWNED",
	)

	private fun allFiles(): Set<String> =
		ffs.allPaths
			.filter { ffs.metadataOrNull(it)?.isRegularFile == true }
			.map { it.toString() }
			.toSet()

	@Test
	fun `a traversal draft name escaping with dot-dot cannot leave the drafts directory`() = runTest {
		val before = allFiles()

		val stored = newSynchronizer().storeEntity(
			draftEntity("../../../../evil"),
			syncId = "sync",
			onLog = {},
		)

		assertTrue(stored)
		assertEquals(
			setOf(datasource.getDraftPath(repository.getDraftDef(500)!!).path),
			allFiles() - before,
			"The only new file must be the draft, inside the drafts directory",
		)
	}

	@Test
	fun `a draft name with an embedded slash is stored as a single file`() = runTest {
		val before = allFiles()

		val stored = newSynchronizer().storeEntity(
			draftEntity("a/b"),
			syncId = "sync",
			onLog = {},
		)

		assertTrue(stored)
		val written = (allFiles() - before).single()
		assertTrue(
			written.startsWith(datasource.getDraftsDirectory().path),
			"Draft must land inside the drafts directory, was: $written",
		)
		// The separator survives as a lookalike, so the name round-trips without ever
		// being a real path separator on disk.
		assertEquals("a/b", repository.getDraftDef(500)?.draftName)
	}

	@Test
	fun `a draft name using the reserved delimiter is rejected and writes no file`() = runTest {
		val before = allFiles()
		val logs = mutableListOf<SyncLogMessage>()

		val stored = newSynchronizer().storeEntity(
			draftEntity("evil~name"),
			syncId = "sync",
			onLog = { logs.add(it) },
		)

		assertFalse(stored, "Malicious draft must be skipped")
		assertEquals(before, allFiles(), "No file may be created anywhere on the filesystem")
		assertTrue(logs.any { it.level == SyncLogLevel.WARN })
	}

	@Test
	fun `a name the old rules allowed still syncs, stored trimmed`() = runTest {
		// Older clients let a trailing space through, so drafts named this way already exist on
		// the server. Rejecting them here would strand them permanently.
		val stored = newSynchronizer().storeEntity(
			draftEntity("My Draft "),
			syncId = "sync",
			onLog = {},
		)

		assertTrue(stored)
		val def = repository.getDraftDef(500)
		assertEquals("My Draft", def?.draftName)
		assertEquals("PWNED", repository.loadDraftContent(def!!))
	}

	@Test
	fun `a draft name beyond the input limits is stored as given`() = runTest {
		val names = listOf("n".repeat(ProjectNameValidator.MAX_LENGTH + 1), "Draft #2 @ home")

		val stored = names.mapIndexed { i, name ->
			newSynchronizer().storeEntity(draftEntity(name).copy(id = 500 + i), syncId = "sync", onLog = {})
		}

		assertEquals(listOf(true, true), stored)
		assertEquals(names, listOf(500, 501).map { repository.getDraftDef(it)?.draftName })
		assertEquals("PWNED", repository.loadDraftContent(repository.getDraftDef(500)!!))
	}

	@Test
	fun `a draft whose file name is exactly at the limit is stored`() = runTest {
		// "1~500~<name>~1000.md" is exactly 255 bytes.
		val name = "n".repeat(255 - "1~500~~1000.md".length)

		val stored = newSynchronizer().storeEntity(draftEntity(name), syncId = "sync", onLog = {})

		assertTrue(stored)
		assertEquals(name, repository.getDraftDef(500)?.draftName)
	}

	@Test
	fun `a draft whose file name is one byte past the limit is refused and writes no file`() = runTest {
		val before = allFiles()
		val name = "n".repeat(255 - "1~500~~1000.md".length + 1)

		val stored = newSynchronizer().storeEntity(draftEntity(name), syncId = "sync", onLog = {})

		assertFalse(stored)
		assertEquals(null, repository.getDraftDef(500))
		assertEquals(before, allFiles())
	}

	@Test
	fun `storing a downloaded draft does not mark it for upload`() = runTest {
		every { syncJournal.isServerSynchronized() } returns true
		coEvery { syncJournal.isEntityDirty(any()) } returns false

		newSynchronizer().storeEntity(draftEntity("n".repeat(ProjectNameValidator.MAX_LENGTH + 1)), "sync", {})

		coVerify(exactly = 0) { syncJournal.markEntityAsDirty(any()) }
	}

	@Test
	fun `a blank draft name is rejected and writes no file`() = runTest {
		val before = allFiles()
		val logs = mutableListOf<SyncLogMessage>()

		val stored = newSynchronizer().storeEntity(draftEntity("  "), syncId = "sync", onLog = { logs.add(it) })

		assertFalse(stored)
		assertEquals(before, allFiles())
		assertTrue(logs.any { it.level == SyncLogLevel.WARN })
	}

	@Test
	fun `a draft name no file system accepts is rejected and writes no file`() = runTest {
		val before = allFiles()

		val stored = listOf("Bad\u0000Name", "名".repeat(90)).map { name ->
			newSynchronizer().storeEntity(draftEntity(name), syncId = "sync", onLog = {})
		}

		assertEquals(listOf(false, false), stored)
		assertEquals(before, allFiles())
	}

	@Test
	fun `a normal draft name is stored and loads back`() = runTest {
		val entity = draftEntity("Clean Name")

		val stored = newSynchronizer().storeEntity(entity, syncId = "sync", onLog = {})

		assertTrue(stored)
		val def = repository.getDraftDef(500)
		assertEquals("Clean Name", def?.draftName)
		assertEquals("PWNED", repository.loadDraftContent(def!!))
	}
}
