package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaRepository
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.integration.HeadlessClient
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The rest of a sync must find a re-IDed entry under its new id, and nothing under its old one. */
class EntryReIdTest : RoundTripTestBase() {

	private val project = "entry reid A"

	@Test
	@Timeout(value = 60)
	fun `entries two devices created with the same id both survive`() = runBlocking {
		val a = newClient(project)
		assertTrue(a.syncNoConflict(), "A syncs the empty project")
		val b = secondDeviceFor(a, "entry reid B")
		assertEquals(1, a.createEntry("Ours"))
		assertEquals(1, b.createEntry("Theirs"))
		assertTrue(b.syncNoConflict(), "B uploads its entry")

		assertTrue(a.syncNoConflict(), "A syncs its clashing entry")
		assertTrue(b.syncNoConflict(), "B downloads A's entry")

		assertEquals(mapOf(1 to "Theirs", 2 to "Ours"), a.entryTexts())
		assertConverged(project, a, b)
	}

	@Test
	@Timeout(value = 60)
	fun `an entry survives when another device used its id and deleted that item`() = runBlocking {
		val a = newClient(project)
		assertTrue(a.syncNoConflict(), "A syncs the empty project")
		val b = secondDeviceFor(a, "entry reid B")
		val notes = b.scope.get<NotesRepository>()
		val note = notes.createNote("Deleted later")
		assertTrue(isSuccess(note))
		assertTrue(b.syncNoConflict(), "B uploads its note")
		notes.deleteNote(note.data.id)
		assertTrue(b.syncNoConflict(), "B deletes its note")
		assertEquals(note.data.id, a.createEntry("Ours"))

		assertTrue(a.syncNoConflict(), "A uploads its entry under a new id")

		assertEquals(mapOf(2 to "Ours"), a.entryTexts())
		assertConverged(project, a)
	}

	@Test
	@Timeout(value = 60)
	fun `an entry survives when the server used its id but holds nothing there`() = runBlocking {
		val a = newClient(project)
		assertTrue(a.syncNoConflict(), "A syncs the empty project")
		takeIdsOnServer(project, a.createEntry("Ours"))

		assertTrue(a.syncNoConflict(), "A uploads its entry under a new id")
		assertTrue(a.syncNoConflict(), "A syncs again")

		assertEquals(mapOf(2 to "Ours"), a.entryTexts())
		assertConverged(project, a)
	}

	private suspend fun HeadlessClient.createEntry(text: String): Int {
		val entries = scope.get<EncyclopediaRepository>()
		entries.ensureEntriesLoaded()
		return assertNotNull(entries.createEntry("Battle", EntryType.EVENT, text, emptySet()).instance).entry.id
	}

	private suspend fun HeadlessClient.entryTexts(): Map<Int, String> {
		val entries = scope.get<EncyclopediaRepository>()
		return entries.readEntryDefs().associate { it.id to entries.loadEntry(it).entry.text }
	}
}
