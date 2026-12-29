package usecases

import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.common.data.closeProjectScope
import com.darkrockstudios.apps.hammer.common.data.duplicateids.DuplicateIdService
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesDatasource
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.notesrepository.QuickNoteCaptureUseCase
import com.darkrockstudios.apps.hammer.common.data.openProjectScope
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneEditorService
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ClientProjectSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.EntityReIdService
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineRepository
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.spellcheck.ProjectSpellCheckService
import com.darkrockstudios.apps.hammer.common.util.NetworkConnectivity
import createProject
import getProjectDef
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import net.peanuuutz.tomlkt.Toml
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import utils.BaseTest
import kotlin.test.assertTrue

class QuickNoteCaptureUseCaseTest : BaseTest() {

	private val projectDef = getProjectDef(PROJECT_2_NAME)

	private lateinit var ffs: FakeFileSystem
	private lateinit var toml: Toml
	private lateinit var synchronizer: ClientProjectSynchronizer
	private lateinit var globalSettingsStore: GlobalSettingsStore
	private lateinit var useCase: QuickNoteCaptureUseCase

	@BeforeEach
	override fun setup() {
		super.setup()
		ffs = FakeFileSystem()
		toml = createTomlSerializer()
		createProject(ffs, PROJECT_2_NAME)

		val idAllocator = mockk<IdAllocator> { coEvery { claimNextId() } returns NEW_NOTE_ID }
		val syncJournal = mockk<SyncJournal>(relaxed = true)
		// The synchronizer is the server's side of this test.
		synchronizer = mockk { coEvery { sync(any(), any(), any(), any(), any(), any(), any()) } returns true }

		setupKoin(module {
			scope<ProjectDefScope> {
				scoped<DuplicateIdService> { mockk(relaxed = true) }
				scoped<EntityReIdService> { mockk(relaxed = true) }
				scoped<SceneEditorService> { mockk(relaxed = true) }
				scoped<TimeLineRepository> { mockk(relaxed = true) }
				scoped<ProjectSpellCheckService> { mockk(relaxed = true) }
				scoped { syncJournal }
				scoped { NotesRepository(projectDef, idAllocator, syncJournal, NotesDatasource(projectDef, ffs, toml)) }
				scoped { synchronizer }
			}
		})

		val projectsRepository = mockk<ProjectsRepository> { every { isSyncEnabled(projectDef) } returns true }
		val networkConnectivity = mockk<NetworkConnectivity> { coEvery { hasActiveConnection() } returns true }
		globalSettingsStore = mockk { every { hasServer } returns true }
		useCase = QuickNoteCaptureUseCase(projectsRepository, networkConnectivity, globalSettingsStore)
	}

	private suspend fun noteIsSaved(): Boolean =
		NotesDatasource(projectDef, ffs, toml).loadNotes().any { it.note.id == NEW_NOTE_ID && it.note.content == NOTE_TEXT }

	@Test
	fun `a capture with no editor open saves the note and sends it up`() = runTest {
		val saved = useCase(projectDef, NOTE_TEXT)

		assertTrue(saved)
		assertTrue(noteIsSaved())
		coVerify(exactly = 1) { synchronizer.sync(any(), any(), any(), any(), onlyNew = true, any(), any()) }
	}

	@Test
	fun `a capture with no server set up saves the note and syncs nothing`() = runTest {
		every { globalSettingsStore.hasServer } returns false

		val saved = useCase(projectDef, NOTE_TEXT)

		assertTrue(saved)
		assertTrue(noteIsSaved())
		coVerify(exactly = 0) { synchronizer.sync(any(), any(), any(), any(), any(), any(), any()) }
	}

	@Test
	fun `a capture into a project open in an editor saves the note but does not sync it`() = runTest {
		val editorScope = openProjectScope(projectDef)
		try {
			val saved = useCase(projectDef, NOTE_TEXT)

			assertTrue(saved)
			assertTrue(noteIsSaved())
			coVerify(exactly = 0) { synchronizer.sync(any(), any(), any(), any(), any(), any(), any()) }
		} finally {
			closeProjectScope(editorScope, projectDef)
		}
	}

	private companion object {
		const val NEW_NOTE_ID = 100
		const val NOTE_TEXT = "Captured from the home screen"
	}
}
