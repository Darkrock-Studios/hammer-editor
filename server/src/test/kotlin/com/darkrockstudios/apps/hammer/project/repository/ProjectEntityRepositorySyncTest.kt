package com.darkrockstudios.apps.hammer.project.repository

import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ClientEntityState
import com.darkrockstudios.apps.hammer.base.http.EntityHash
import com.darkrockstudios.apps.hammer.base.http.ProjectSynchronizationBegan
import com.darkrockstudios.apps.hammer.project.EntityDefinition
import com.darkrockstudios.apps.hammer.project.OwnerId
import com.darkrockstudios.apps.hammer.project.OwnerSyncInProgressException
import com.darkrockstudios.apps.hammer.project.ProjectEntityRepository
import com.darkrockstudios.apps.hammer.project.ProjectSyncBusyException
import com.darkrockstudios.apps.hammer.project.ProjectSyncData
import com.darkrockstudios.apps.hammer.project.ProjectSyncKey
import com.darkrockstudios.apps.hammer.project.ProjectSynchronizationSession
import com.darkrockstudios.apps.hammer.syncsessionmanager.SyncSessionManager
import com.darkrockstudios.apps.hammer.utilities.ServerResult
import com.darkrockstudios.apps.hammer.utilities.isSuccess
import io.mockk.coEvery
import io.mockk.every
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.security.SecureRandom
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class ProjectEntityRepositorySyncTest : ProjectEntityRepositoryBaseTest() {

	@Test
	fun `getProjectSyncData with invalid SyncId`() = runTest {
		coEvery { projectsSessionManager.hasActiveSyncSession(any()) } returns false
		coEvery { projectSessionManager.validateSyncId(any(), any(), any()) } returns false

		ProjectEntityRepository(clock, projectEntityDatasource).apply {
			val result = getProjectSyncData(userId, OwnerId.unchecked(userId), projectDefinition, "invalid-id")
			assertFalse(result.isSuccess)
		}
	}

	@Test
	fun `Begin Project Sync`() = runTest {
		val syncId = "sync-id"
		val syncData = ProjectSyncData(
			lastSync = clock.now(),
			lastId = 5,
			deletedIds = setOf(3, 7)
		)

		coEvery { projectsSessionManager.hasActiveSyncSession(any()) } returns false

		coEvery {
			projectEntityDatasource.checkProjectExists(
				OwnerId.unchecked(userId),
				projectDefinition
			)
		} returns true

		coEvery {
			projectEntityDatasource.loadProjectSyncData(
				OwnerId.unchecked(userId),
				projectDefinition
			)
		} returns syncData

		mockCreateSession(syncId)

		createProjectRepository().apply {
			val result = beginProjectSync(userId, OwnerId.unchecked(userId), projectDefinition, clientState, false)

			assertTrue(isSuccess(result))
			val syncBegan = result.data
			assertEquals(syncId, syncBegan.syncId)
			assertEquals(7, syncBegan.lastId)
			assertEquals(syncData.lastSync, syncBegan.lastSync)
			assertEquals(syncData.deletedIds, syncBegan.deletedIds)
		}
	}

	@Test
	fun `Begin Project Sync counts stored and deleted ids above the saved last id`() = runTest {
		assertEquals(5, beginSyncLastId(saved = 5, stored = null, deleted = emptySet()))
		assertEquals(5, beginSyncLastId(saved = 5, stored = 4, deleted = setOf(3)))
		assertEquals(8, beginSyncLastId(saved = 5, stored = 8, deleted = setOf(7)))
		assertEquals(9, beginSyncLastId(saved = 5, stored = 8, deleted = setOf(9)))
	}

	@Test
	fun `Begin Project Sync lists what only the client holds, unless it was deleted`() = runTest {
		clientState = ClientEntityState(listOf(4, 3, 2, 1).map { EntityHash(it, "hash-$it") }.toSet())
		listOf(
			imageSynchronizer, sceneSynchronizer, sceneDraftSynchronizer,
			noteSynchronizer, encyclopediaSynchronizer, timelineEventSynchronizer,
		).forEach { coEvery { it.getUpdateSequence(any(), any(), any()) } returns emptyList() }
		coEvery { projectEntityDatasource.getEntityDefs(any(), any(), any()) } returns
			listOf(EntityDefinition(2, ApiProjectEntity.Type.NOTE))

		val began = beginSync(saved = 4, stored = 2, deleted = setOf(3))

		assertEquals(listOf(1, 4), began.idSequence)
	}

	private suspend fun beginSyncLastId(saved: Int, stored: Int?, deleted: Set<Int>): Int =
		beginSync(saved, stored, deleted).lastId

	private suspend fun beginSync(saved: Int, stored: Int?, deleted: Set<Int>): ProjectSynchronizationBegan {
		val owner = OwnerId.unchecked(userId)
		coEvery { projectsSessionManager.hasActiveSyncSession(any()) } returns false
		coEvery { projectEntityDatasource.checkProjectExists(owner, projectDefinition) } returns true
		coEvery { projectEntityDatasource.loadProjectSyncData(owner, projectDefinition) } returns
			ProjectSyncData(lastSync = clock.now(), lastId = saved, deletedIds = deleted)
		coEvery { projectEntityDatasource.findLastId(owner, projectDefinition) } returns stored
		mockCreateSession("sync-id")

		val result = createProjectRepository().beginProjectSync(userId, owner, projectDefinition, clientState, false)

		assertTrue(isSuccess(result))
		return result.data
	}

	@Test
	fun `Begin Project Sync gives the slot back when the owner's account sync began meanwhile`() = runTest {
		val memberId = 2L
		val owner = OwnerId.unchecked(userId)

		coEvery { projectsSessionManager.hasActiveSyncSession(memberId) } returns false
		coEvery { projectsSessionManager.hasActiveSyncSession(userId) } returnsMany listOf(false, true)
		coEvery { projectEntityDatasource.checkProjectExists(owner, projectDefinition) } returns true
		every { projectSessionManager.terminateSession(any(), any()) } returns true
		mockCreateSession("sync-id")

		createProjectRepository().apply {
			val result = beginProjectSync(memberId, owner, projectDefinition, clientState, false)

			assertTrue(result is ServerResult.Failure && result.exception is OwnerSyncInProgressException)
			verify { projectSessionManager.terminateSession(ProjectSyncKey(projectDefinition.uuid), "sync-id") }
		}
	}

	@Test
	fun `Begin Project Sync gives the slot back when the caller's own account sync began meanwhile`() = runTest {
		val owner = OwnerId.unchecked(userId)

		coEvery { projectsSessionManager.hasActiveSyncSession(userId) } returnsMany listOf(false, true)
		coEvery { projectEntityDatasource.checkProjectExists(owner, projectDefinition) } returns true
		every { projectSessionManager.terminateSession(any(), any()) } returns true
		mockCreateSession("sync-id")

		createProjectRepository().apply {
			val result = beginProjectSync(userId, owner, projectDefinition, clientState, false)

			assertTrue(result is ServerResult.Failure && result.exception is ProjectSyncBusyException)
			verify { projectSessionManager.terminateSession(ProjectSyncKey(projectDefinition.uuid), "sync-id") }
		}
	}

	@Test
	fun `Begin Project Sync that gives the slot back leaves a newer session from the same install alone`() = runTest {
		val installId = "install-1"
		val owner = OwnerId.unchecked(userId)
		val sessions = SyncSessionManager<ProjectSyncKey, ProjectSynchronizationSession>(clock, SecureRandom())
		projectSessionManager = sessions
		coEvery { projectEntityDatasource.checkProjectExists(owner, projectDefinition) } returns true
		coEvery { projectEntityDatasource.loadProjectSyncData(owner, projectDefinition) } returns
			ProjectSyncData(lastSync = clock.now(), lastId = 1, deletedIds = emptySet())
		val repository = createProjectRepository()
		var retrySyncId: String? = null
		var checks = 0
		// A retry from the same install begins between the first begin's claim and its second check,
		// and the account session starts just after the retry's checks.
		coEvery { projectsSessionManager.hasActiveSyncSession(userId) } coAnswers {
			checks++
			if (checks == 2) {
				val retry = repository.beginProjectSync(userId, owner, projectDefinition, clientState, false, installId)
				if (isSuccess(retry)) retrySyncId = retry.data.syncId
				true
			} else {
				false
			}
		}

		val first = repository.beginProjectSync(userId, owner, projectDefinition, clientState, false, installId)

		assertTrue(first is ServerResult.Failure)
		val retried = retrySyncId
		assertNotNull(retried)
		assertTrue(sessions.validateSyncId(ProjectSyncKey(projectDefinition.uuid), retried))
	}

	@Test
	fun `Begin Project Sync reclaims the same install's existing session`() = runTest {
		val syncId = "sync-id"
		val installId = "install-1"
		val syncData = ProjectSyncData(
			lastSync = clock.now(),
			lastId = 1,
			deletedIds = emptySet()
		)

		// This install already has a leaked/stale session (e.g. a prior sync whose end_sync
		// never reached the server). The owner must be able to begin again rather than being
		// locked out until it expires.
		coEvery { projectsSessionManager.hasActiveSyncSession(any()) } returns false

		coEvery {
			projectEntityDatasource.checkProjectExists(OwnerId.unchecked(userId), projectDefinition)
		} returns true
		coEvery {
			projectEntityDatasource.loadProjectSyncData(OwnerId.unchecked(userId), projectDefinition)
		} returns syncData

		mockCreateSession(
			syncId,
			existing = ProjectSynchronizationSession(
				userId, projectDefinition, clock.now(), "stale-sync-id", installId
			),
		)

		createProjectRepository().apply {
			val result = beginProjectSync(userId, OwnerId.unchecked(userId), projectDefinition, clientState, false, installId)

			assertTrue(isSuccess(result))
			// A fresh syncId must be issued, not the stale session's id echoed back.
			assertEquals(syncId, result.data.syncId)
		}
	}

	@Test
	fun `Begin Project Sync is rejected when another install holds an active session`() = runTest {
		coEvery { projectsSessionManager.hasActiveSyncSession(any()) } returns false

		coEvery {
			projectEntityDatasource.checkProjectExists(OwnerId.unchecked(userId), projectDefinition)
		} returns true

		mockCreateSession(
			"unused-sync-id",
			existing = ProjectSynchronizationSession(
				userId, projectDefinition, clock.now(), "other-sync-id", "other-install"
			),
		)

		createProjectRepository().apply {
			val result = beginProjectSync(userId, OwnerId.unchecked(userId), projectDefinition, clientState, false, "install-1")

			assertFalse(isSuccess(result))
		}

		// The other install's session must be left intact.
		verify(exactly = 0) { projectSessionManager.terminateSession(any()) }
	}

	@Test
	fun `Begin Project Sync - Update Sequence - Remove Dupes`() = runTest {
		val syncId = "sync-id"
		val syncData = ProjectSyncData(
			lastSync = clock.now(),
			lastId = 1,
			deletedIds = emptySet()
		)

		coEvery { projectsSessionManager.hasActiveSyncSession(any()) } returns false

		coEvery {
			projectEntityDatasource.checkProjectExists(
				OwnerId.unchecked(userId),
				projectDefinition
			)
		} returns true

		coEvery {
			projectEntityDatasource.loadProjectSyncData(
				OwnerId.unchecked(userId),
				projectDefinition
			)
		} returns syncData

		mockCreateSession(syncId)

		coEvery { imageSynchronizer.getUpdateSequence(any(), any(), any()) } returns listOf(15, 1)
		coEvery { sceneSynchronizer.getUpdateSequence(any(), any(), any()) } returns listOf(1, 2, 3)
		coEvery {
			sceneDraftSynchronizer.getUpdateSequence(any(), any(), any())
		} returns listOf(4, 5, 6)
		coEvery { noteSynchronizer.getUpdateSequence(any(), any(), any()) } returns listOf(6, 7, 8)
		coEvery {
			encyclopediaSynchronizer.getUpdateSequence(any(), any(), any())
		} returns listOf(8, 9, 10, 11)
		coEvery {
			timelineEventSynchronizer.getUpdateSequence(any(), any(), any())
		} returns listOf(11, 12, 13, 14)

		createProjectRepository().apply {
			val result = beginProjectSync(userId, OwnerId.unchecked(userId), projectDefinition, clientState, false)

			assertTrue(isSuccess(result))
			val syncBegan = result.data
			assertEquals(syncId, syncBegan.syncId)
			// Images come first and timeline events last: referenced types precede their referrers.
			assertEquals(listOf(15) + (1..14).toList(), syncBegan.idSequence)
		}
	}

	@Test
	fun `End Project Sync`() = runTest {
		createProjectRepository().apply {

			val syncId = "sync-id"
			val syncData = ProjectSyncData(
				lastSync = clock.now(),
				lastId = 1,
				deletedIds = emptySet()
			)

			coEvery { projectsSessionManager.hasActiveSyncSession(any()) } returns false
			coEvery { projectSessionManager.hasActiveSyncSession(any()) } returns false
			coEvery { projectSessionManager.terminateSession(any()) } returns true

			coEvery {
				projectEntityDatasource.checkProjectExists(
					OwnerId.unchecked(userId),
					projectDefinition
				)
			} returns true

			coEvery {
				projectEntityDatasource.loadProjectSyncData(
					OwnerId.unchecked(userId),
					projectDefinition
				)
			} returns syncData

			var updatedSyncData: ProjectSyncData? = null
			coEvery {
				projectEntityDatasource.updateSyncData(OwnerId.unchecked(userId), projectDefinition, captureLambda())
			} answers {
				updatedSyncData =
					lambda<(ProjectSyncData) -> ProjectSyncData>().captured.invoke(syncData)
			}

			mockCreateSession(syncId)

			val beginResult = beginProjectSync(userId, OwnerId.unchecked(userId), projectDefinition, clientState, false)

			assertTrue(isSuccess(beginResult))

			val syncBegan = beginResult.data
			val session = ProjectSynchronizationSession(
				userId,
				projectDefinition,
				clock.now(),
				syncBegan.syncId
			)
			coEvery { projectSessionManager.findSession(any()) } returns session

			val endLastSync = syncBegan.lastSync + 5.minutes
			val endLastId = 42
			val endResult = endProjectSync(
				userId,
				OwnerId.unchecked(userId),
				projectDefinition,
				syncBegan.syncId,
				endLastSync,
				endLastId
			)
			assertTrue { endResult.isSuccess }

			assertEquals(
				syncData.copy(lastSync = endLastSync, lastId = endLastId),
				updatedSyncData
			)
			verify { projectSessionManager.terminateSession(ProjectSyncKey(projectDefinition.uuid)) }
		}
	}

	@Test
	fun `End Project Sync - Invalid SyncId`() = runTest {
		coEvery { projectSessionManager.findSession(any()) } returns null

		createProjectRepository().apply {
			val endResult = endProjectSync(userId, OwnerId.unchecked(userId), projectDefinition, "invalid-id", null, null)
			assertFalse { endResult.isSuccess }
		}
	}

	@Test
	fun `validateSyncId rejects expired syncIds`() = runTest {
		// The allowExpired parameter is set to false in validateSyncId
		// This test verifies that expired syncIds are rejected
		coEvery { projectsSessionManager.hasActiveSyncSession(any()) } returns false
		// Return false to simulate an expired session when allowExpired=false
		coEvery { projectSessionManager.validateSyncId(any(), any(), false) } returns false

		createProjectRepository().apply {
			val result = getProjectSyncData(userId, OwnerId.unchecked(userId), projectDefinition, "expired-sync-id")
			assertFalse(result.isSuccess)
		}
	}

	@Test
	fun `getProjectSyncData succeeds with valid non-expired syncId`() = runTest {
		val syncData = ProjectSyncData(
			lastSync = clock.now(),
			lastId = 5,
			deletedIds = setOf(1, 2)
		)

		coEvery { projectsSessionManager.hasActiveSyncSession(any()) } returns false
		coEvery { projectSessionManager.validateSyncId(any(), any(), false) } returns true
		coEvery {
			projectEntityDatasource.checkProjectExists(OwnerId.unchecked(userId), projectDefinition)
		} returns true
		coEvery {
			projectEntityDatasource.loadProjectSyncData(OwnerId.unchecked(userId), projectDefinition)
		} returns syncData

		createProjectRepository().apply {
			val result = getProjectSyncData(userId, OwnerId.unchecked(userId), projectDefinition, "valid-sync-id")
			assertTrue(isSuccess(result))
			assertEquals(syncData.lastId, result.data.lastId)
			assertEquals(syncData.lastSync, result.data.lastSync)
		}
	}
}