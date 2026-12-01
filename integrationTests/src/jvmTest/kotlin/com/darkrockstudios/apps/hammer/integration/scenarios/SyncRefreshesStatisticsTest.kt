package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.base.http.projectdata.WordCountGoal
import com.darkrockstudios.apps.hammer.common.data.SceneContent
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataRepository
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.ProjectStatisticsUseCase
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.StatisticsDatasource
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineRepository
import com.darkrockstudios.apps.hammer.integration.HeadlessClient
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A sync writes what it brings in straight to disk, so the saved statistics of the device it lands on
 * must be recounted by the sync itself.
 */
class SyncRefreshesStatisticsTest : RoundTripTestBase() {

	@Test
	@Timeout(value = 120)
	fun `a sync that brings in only a note recounts the notes`() = runBlocking {
		val b = syncedFromOtherDevice("note stats") { a ->
			assertTrue(a.scope.get<NotesRepository>().createNote("A note from the other device").isSuccess)
		}

		assertEquals(1, b.savedStatistics().numberOfNotes)
	}

	@Test
	@Timeout(value = 120)
	fun `a sync that brings in only a timeline event recounts the events`() = runBlocking {
		val b = syncedFromOtherDevice("event stats") { a ->
			a.scope.get<TimeLineRepository>().createEvent(content = "The fleet arrives", label = null)
		}

		assertEquals(1, b.savedStatistics().numberOfTimelineEvents)
	}

	@Test
	@Timeout(value = 120)
	fun `a sync that brings in only a word count goal recounts with the goal`() = runBlocking {
		val goal = WordCountGoal(WordCountGoal.Cadence.DAY, 500)
		val b = syncedFromOtherDevice("goal stats") { a ->
			a.scope.get<ProjectDataRepository>().updateData { it.copy(wordCountGoal = goal) }
		}

		assertEquals(goal, b.savedStatistics().wordCountGoal)
	}

	@Test
	@Timeout(value = 120)
	fun `a sync that brings in a scene recounts the scenes`() = runBlocking {
		val b = syncedFromOtherDevice("scene stats") { a ->
			val scene = assertNotNull(a.sceneEditor.createScene(parent = null, sceneName = "Dock"))
			a.sceneEditor.storeSceneMarkdownRaw(SceneContent(scene, "Three little words"))
		}

		assertEquals(1, b.savedStatistics().numberOfScenes)
		assertEquals(3, b.savedStatistics().totalWords)
	}

	@Test
	@Timeout(value = 120)
	fun `statistics left stale by a cancelled sync are recounted by a later one with nothing to bring in`() =
		runBlocking {
			val (a, b) = twoCountedDevices("cancelled stats A", "cancelled stats B")
			assertTrue(a.scope.get<NotesRepository>().createNote("A note from the other device").isSuccess)
			assertTrue(a.syncNoConflict(), "A uploads the note")

			// Stopped once the note is stored: the next sync finds it already matches the server.
			b.syncCancelledWhen { b.scope.get<NotesRepository>().loadNotesImperative().isNotEmpty() }
			assertTrue(b.savedStatistics().isDirty, "the cancelled sync left the statistics marked stale")

			// A new project scope, as a background sync of a closed project has: nothing marked in memory.
			val reopened = reopen(b)
			val wire = tapWire()
			assertTrue(reopened.syncNoConflict(), "B syncs again")
			assertEquals(emptyList(), wire.entitiesPulled(), "nothing left to bring in")

			val saved = reopened.savedStatistics()
			assertFalse(saved.isDirty, "recounted from the saved mark")
			assertEquals(1, saved.numberOfNotes)
		}

	/**
	 * Has device A make [change] and sync it, then device B sync it in; returns B, whose saved statistics
	 * must already be recounted.
	 */
	private suspend fun syncedFromOtherDevice(project: String, change: suspend (HeadlessClient) -> Unit): HeadlessClient {
		val (a, b) = twoCountedDevices("$project A", "$project B")
		change(a)
		assertTrue(a.syncNoConflict(), "A uploads the change")
		assertTrue(b.syncNoConflict(), "B takes it")
		assertFalse(b.savedStatistics().isDirty, "recounted at the end of the sync")
		return b
	}

	/**
	 * A and B on one project, each synced twice and with its statistics counted and saved: the second
	 * sync stores the activity author the server set on the first, which would mark them stale itself.
	 */
	private suspend fun twoCountedDevices(nameA: String, nameB: String): Pair<HeadlessClient, HeadlessClient> {
		val a = newClient(nameA)
		repeat(2) { assertTrue(a.syncNoConflict(), "A's warm-up sync") }
		val b = secondDeviceFor(a, nameB)
		repeat(2) { assertTrue(b.syncNoConflict(), "B's warm-up sync") }
		b.scope.get<ProjectStatisticsUseCase>().recalculate()
		assertFalse(b.savedStatistics().isDirty)
		return a to b
	}

	private suspend fun HeadlessClient.savedStatistics() =
		assertNotNull(scope.get<StatisticsDatasource>().loadStatistics())
}
