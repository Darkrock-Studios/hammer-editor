package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectTheme
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataRepository
import com.darkrockstudios.apps.hammer.integration.HeadlessClient
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The widget's quick note runs a new-items-only sync with no one to answer a project data conflict,
 * so it must send the note and leave the conflict for the next full sync.
 */
class LiteSyncProjectDataConflictTest : RoundTripTestBase() {

	@Test
	@Timeout(value = 120)
	fun `a new-items-only sync sends the note and leaves a project data conflict for the full sync`() = runBlocking {
		val a = newClient("lite sync project data A")
		assertTrue(a.syncNoConflict(), "A pushes the project")
		val b = secondDeviceFor(a, "lite sync project data B")
		assertTrue(b.syncNoConflict(), "B adopts the project")

		a.setTheme(THEME_A)
		b.setTheme(THEME_B)
		assertTrue(a.syncNoConflict(), "A pushes its theme")
		val created = b.scope.get<NotesRepository>().createNote("Quick note")
		assertTrue(isSuccess(created))
		val noteId = created.data.id

		assertTrue(
			b.synchronizer.sync(
				onProgress = { _, _ -> },
				onLog = { },
				onConflict = { },
				onComplete = { },
				onlyNew = true,
				onUnauthorized = { },
			),
			"new-items-only sync",
		)

		assertTrue(noteId in serverEntityHashes(a.projectDef.name), "the quick note reached the server")
		assertEquals(THEME_B, b.projectData().theme, "the lite sync left B's theme alone")
		val conflict = b.syncResolvingProjectData().single()
		assertEquals(THEME_B, conflict.local.theme)
		assertEquals(THEME_A, conflict.server.theme)
		assertTrue(a.syncNoConflict(), "A pulls the note and the resolved theme")
		assertEquals(THEME_B, a.projectData().theme)
		assertConverged(a.projectDef.name, a, b)
	}

	private suspend fun HeadlessClient.setTheme(theme: ProjectTheme) {
		scope.get<ProjectDataRepository>().updateData { it.copy(theme = theme) }
	}

	private companion object {
		val THEME_A = ProjectTheme(primary = "#3A5A40", secondary = "#DAD7CD")
		val THEME_B = ProjectTheme(primary = "#6B2737", secondary = "#F2E3BC")
	}
}
