package com.darkrockstudios.apps.hammer.project.repository

import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.base.http.ClientEntityState
import com.darkrockstudios.apps.hammer.dependencyinjection.PROJECTS_SYNC_MANAGER
import com.darkrockstudios.apps.hammer.dependencyinjection.PROJECT_SYNC_MANAGER
import com.darkrockstudios.apps.hammer.project.*
import com.darkrockstudios.apps.hammer.project.OwnerId
import com.darkrockstudios.apps.hammer.project.synchronizers.*
import com.darkrockstudios.apps.hammer.projects.ProjectsSynchronizationSession
import com.darkrockstudios.apps.hammer.syncsessionmanager.SyncSessionManager
import com.darkrockstudios.apps.hammer.utils.BaseTest
import com.darkrockstudios.apps.hammer.utils.TestClock
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.koin.core.qualifier.named
import org.koin.dsl.bind
import org.koin.dsl.module
import kotlin.time.Clock

abstract class ProjectEntityRepositoryBaseTest : BaseTest() {
	protected val userId = 1L
	protected val projectDefinition = ProjectDefinition("Test Project", ProjectId("test-uuid"))

	protected lateinit var fileSystem: FileSystem
	protected lateinit var clock: TestClock

	protected lateinit var projectsSessionManager: SyncSessionManager<Long, ProjectsSynchronizationSession>
	protected lateinit var projectSessionManager: SyncSessionManager<ProjectSyncKey, ProjectSynchronizationSession>

	protected lateinit var sceneSynchronizer: ServerSceneSynchronizer
	protected lateinit var noteSynchronizer: ServerNoteSynchronizer
	protected lateinit var timelineEventSynchronizer: ServerTimelineSynchronizer
	protected lateinit var encyclopediaSynchronizer: ServerEncyclopediaSynchronizer
	protected lateinit var sceneDraftSynchronizer: ServerSceneDraftSynchronizer
	protected lateinit var imageSynchronizer: ServerImageSynchronizer
	protected lateinit var projectEntityDatasource: ProjectEntityDatasource

	protected lateinit var clientState: ClientEntityState

	@BeforeEach
	override fun setup() {
		super.setup()

		fileSystem = FakeFileSystem()
		clock = TestClock(Clock.System)

		projectsSessionManager = mockk()
		projectSessionManager = mockk()

		sceneSynchronizer = mockk()
		noteSynchronizer = mockk()
		timelineEventSynchronizer = mockk()
		encyclopediaSynchronizer = mockk()
		sceneDraftSynchronizer = mockk()
		imageSynchronizer = mockk()
		projectEntityDatasource = mockk()

		coEvery { projectEntityDatasource.findLastId(any(), any()) } returns null

		clientState = ClientEntityState(emptySet())

		// beginProjectSync inspects any existing session for the key, then reclaims it.
		every { projectSessionManager.getActiveSyncSession(any()) } returns null
		every { projectSessionManager.terminateSession(any()) } returns false

		coEvery {
			sceneSynchronizer.getUpdateSequence(
				OwnerId.unchecked(userId),
				projectDefinition,
				clientState
			)
		} returns emptyList()
		coEvery {
			noteSynchronizer.getUpdateSequence(
				OwnerId.unchecked(userId),
				projectDefinition,
				clientState
			)
		} returns emptyList()
		coEvery {
			timelineEventSynchronizer.getUpdateSequence(
				OwnerId.unchecked(userId),
				projectDefinition,
				clientState
			)
		} returns emptyList()
		coEvery {
			encyclopediaSynchronizer.getUpdateSequence(
				OwnerId.unchecked(userId),
				projectDefinition,
				clientState
			)
		} returns emptyList()
		coEvery {
			sceneDraftSynchronizer.getUpdateSequence(
				OwnerId.unchecked(userId),
				projectDefinition,
				clientState
			)
		} returns emptyList()
		coEvery {
			imageSynchronizer.getUpdateSequence(
				OwnerId.unchecked(userId),
				projectDefinition,
				clientState
			)
		} returns emptyList()

		val testModule = module {
			single { fileSystem } bind FileSystem::class
			single { Json } bind Json::class
			single { sceneSynchronizer }
			single { noteSynchronizer }
			single { timelineEventSynchronizer }
			single { encyclopediaSynchronizer }
			single { sceneDraftSynchronizer }
			single { imageSynchronizer }
			single { clock } bind TestClock::class

			single<SyncSessionManager<Long, ProjectsSynchronizationSession>>(
				named(
					PROJECTS_SYNC_MANAGER
				)
			) {
				projectsSessionManager
			}

			single<SyncSessionManager<ProjectSyncKey, ProjectSynchronizationSession>>(
				named(
					PROJECT_SYNC_MANAGER
				)
			) {
				projectSessionManager
			}
		}
		setupKoin(testModule)
	}

	/**
	 * Stub claimSession with real-manager semantics: an [existing] session is kept
	 * (claim returns null) unless the repository's canReplace approves replacing it.
	 */
	protected fun mockCreateSession(syncId: String, existing: ProjectSynchronizationSession? = null) {
		val canReplaceSlot = slot<(ProjectSynchronizationSession) -> Boolean>()
		val createSessionSlot =
			slot<(key: ProjectSyncKey, syncId: String) -> ProjectSynchronizationSession>()
		val key = ProjectSyncKey(projectDefinition.uuid)
		coEvery {
			projectSessionManager.claimSession(
				key,
				capture(canReplaceSlot),
				capture(createSessionSlot)
			)
		} coAnswers {
			if (existing != null && !canReplaceSlot.captured(existing)) {
				null
			} else {
				val session = createSessionSlot.captured(key, syncId)
				session.syncId
			}
		}
	}

	protected fun createProjectRepository(): ProjectEntityRepository {
		return ProjectEntityRepository(clock, projectEntityDatasource)
	}
}