package data

import PROJECT_1_NAME
import PROJECT_EMPTY_NAME
import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.common.data.closeProjectScope
import com.darkrockstudios.apps.hammer.common.data.openProjectScope
import com.darkrockstudios.apps.hammer.common.data.duplicateids.DuplicateIdService
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneEditorService
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.EntityReIdService
import com.darkrockstudios.apps.hammer.common.data.temporaryProjectTask
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineRepository
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.spellcheck.ProjectSpellCheckService
import getProjectDef
import io.mockk.coEvery
import io.mockk.every
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import utils.BaseTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ProjectEditorScopeUtilsTest : BaseTest() {

	private val projectDef = getProjectDef(PROJECT_EMPTY_NAME)
	private lateinit var spellCheckService: ProjectSpellCheckService
	private lateinit var sceneEditorService: SceneEditorService
	private lateinit var entityReIdService: EntityReIdService
	private lateinit var duplicateIdService: DuplicateIdService

	@BeforeEach
	override fun setup() {
		super.setup()
		spellCheckService = mockk(relaxed = true)
		sceneEditorService = mockk(relaxed = true)
		entityReIdService = mockk(relaxed = true)
		duplicateIdService = mockk(relaxed = true)
		every { duplicateIdService.unresolved } returns MutableStateFlow(emptyList())
		setupKoin(module {
			scope<ProjectDefScope> {
				scoped { projectDef }
				scoped { duplicateIdService }
				scoped { entityReIdService }
				scoped { sceneEditorService }
				scoped<TimeLineRepository> { mockk(relaxed = true) }
				scoped { spellCheckService }
			}
		})
	}

	private fun scopeOrNull() = getKoin().getScopeOrNull(ProjectDefScope(projectDef).scopeId)

	@Test
	fun `a temporary task alone never starts the editor services and closes its scope`() = runTest {
		temporaryProjectTask(projectDef) {}

		verify(exactly = 0) { spellCheckService.initialize() }
		assertNull(scopeOrNull())
	}

	@Test
	fun `opening for editing while a temporary task holds the scope starts the editor services and keeps the scope`() =
		runTest {
			temporaryProjectTask(projectDef) {
				verify(exactly = 0) { spellCheckService.initialize() }
				openProjectScope(projectDef)
				verify(exactly = 1) { spellCheckService.initialize() }
			}

			val scope = assertNotNull(scopeOrNull())
			closeProjectScope(scope, projectDef)
		}

	@Test
	fun `unsaved edits are restored for editors only`() = runTest {
		temporaryProjectTask(projectDef) {
			coVerify { sceneEditorService.initialize(restoreUnsavedEdits = false) }
			verify(exactly = 0) { sceneEditorService.restoreUnsavedEdits() }

			openProjectScope(projectDef)
			verify(exactly = 1) { sceneEditorService.restoreUnsavedEdits() }
		}

		closeProjectScope(assertNotNull(scopeOrNull()), projectDef)
	}

	@Test
	fun `reopening for editing does not start the editor services twice`() = runTest {
		openProjectScope(projectDef)
		openProjectScope(projectDef)

		verify(exactly = 1) { spellCheckService.initialize() }
		closeProjectScope(assertNotNull(scopeOrNull()), projectDef)
		closeProjectScope(assertNotNull(scopeOrNull()), projectDef)
	}

	@Test
	fun `the scope stays open until every editor has closed it`() = runTest {
		openProjectScope(projectDef)
		openProjectScope(projectDef)

		closeProjectScope(assertNotNull(scopeOrNull()), projectDef)
		assertFalse(assertNotNull(scopeOrNull()).closed)

		closeProjectScope(assertNotNull(scopeOrNull()), projectDef)
		assertNull(scopeOrNull())
	}

	@Test
	fun `defs with the same path share one scope whatever their ids`() = runTest {
		val reidentified = projectDef.copy(id = ProjectId.randomUUID())
		openProjectScope(projectDef)

		assertEquals(ProjectDefScope(projectDef).scopeId, ProjectDefScope(reidentified).scopeId)
		assertNotNull(getKoin().getScopeOrNull(ProjectDefScope(reidentified).scopeId))

		closeProjectScope(assertNotNull(scopeOrNull()), reidentified)
		assertNull(scopeOrNull())
	}

	@Test
	fun `defs with different paths get different scopes`() {
		val other = getProjectDef(PROJECT_1_NAME)

		assertNotEquals(ProjectDefScope(projectDef).scopeId, ProjectDefScope(other).scopeId)
	}

	@Test
	fun `duplicate files are settled before the stores load and shared ids after`() = runTest {
		val scope = openProjectScope(projectDef)

		val timeLineRepository = scope.get<TimeLineRepository>()
		coVerifyOrder {
			duplicateIdService.rationalizeOnOpen()
			sceneEditorService.initialize()
			timeLineRepository.initialize()
			duplicateIdService.resolveCrossTypeIds()
		}
		closeProjectScope(scope, projectDef)
	}

	@Test
	fun `an interrupted re-ID is finished before unsaved edits are restored`() = runTest {
		coEvery { entityReIdService.hasInterrupted() } returns true

		val scope = openProjectScope(projectDef)

		coVerifyOrder {
			sceneEditorService.initialize(restoreUnsavedEdits = false)
			entityReIdService.finishInterruptedOnOpen(filesShareIds = false)
			sceneEditorService.restoreUnsavedEdits()
		}
		closeProjectScope(scope, projectDef)
	}

	@Test
	fun `an interrupted re-ID only moves its own files while files share an id`() = runTest {
		coEvery { entityReIdService.hasInterrupted() } returns true
		every { duplicateIdService.unresolved } returns MutableStateFlow(listOf(mockk()))

		val scope = openProjectScope(projectDef)

		coVerifyOrder {
			entityReIdService.finishInterruptedOnOpen(filesShareIds = true)
			sceneEditorService.restoreUnsavedEdits()
		}
		closeProjectScope(scope, projectDef)
	}
}
