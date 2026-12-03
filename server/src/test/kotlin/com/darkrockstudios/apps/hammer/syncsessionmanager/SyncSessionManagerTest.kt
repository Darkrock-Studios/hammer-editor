package com.darkrockstudios.apps.hammer.syncsessionmanager

import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.project.ProjectDefinition
import com.darkrockstudios.apps.hammer.project.ProjectSyncKey
import com.darkrockstudios.apps.hammer.project.ProjectSynchronizationSession
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.security.SecureRandom
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

class SyncSessionManagerTest {
	private val project = ProjectDefinition("Book", ProjectId("book"))
	private val key = ProjectSyncKey(project.uuid)
	private val manager = SyncSessionManager<ProjectSyncKey, ProjectSynchronizationSession>(Clock.System, SecureRandom())

	private suspend fun claim(): String = manager.claimSession(key, canReplace = { true }) { _, syncId ->
		ProjectSynchronizationSession(userId = 1L, projectDef = project, started = Clock.System.now(), syncId = syncId)
	}!!

	@Test
	fun `terminating by sync id removes the session that id names`() = runTest {
		val syncId = claim()

		val removed = manager.terminateSession(key, syncId)

		assertTrue(removed)
		assertNull(manager.findSession(key))
	}

	@Test
	fun `terminating by sync id leaves a session that replaced it`() = runTest {
		val replaced = claim()
		val current = claim()

		val removed = manager.terminateSession(key, replaced)

		assertFalse(removed)
		assertEquals(current, manager.findSession(key)?.syncId)
	}
}
