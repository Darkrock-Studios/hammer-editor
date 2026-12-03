package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A new-items-only sync that re-IDs an edited new note must not leave it dirty under its old id. */
class LiteSyncReIdTest : RoundTripTestBase() {

	private val project = "lite sync reid A"

	@Test
	@Timeout(value = 60)
	fun `a new-items-only sync clears the dirty mark of a note it re-IDed and uploaded`() = runBlocking {
		val a = newClient(project)
		assertTrue(a.syncNoConflict(), "A syncs the empty project")
		val b = secondDeviceFor(a, "lite sync reid B")
		assertTrue(isSuccess(b.scope.get<NotesRepository>().createNote("Theirs")))
		assertTrue(b.syncNoConflict(), "B uploads its note")
		val notes = a.scope.get<NotesRepository>()
		val created = notes.createNote("Ours")
		assertTrue(isSuccess(created))
		notes.updateNote(created.data.copy(content = "Ours, edited"))

		assertTrue(
			a.synchronizer.sync(
				onProgress = { _, _ -> },
				onLog = { },
				onConflict = { },
				onComplete = { },
				onlyNew = true,
				onUnauthorized = { },
			),
			"new-items-only sync",
		)

		val journal = a.scope.get<SyncJournal>().loadSyncData()
		assertEquals(emptyList(), journal.dirty)
		assertTrue(journal.cachedProjectHash != null, "the project hash is cached")
	}
}
