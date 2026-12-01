package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.common.data.SceneContent
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaRepository
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.ProjectStatisticsUseCase
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.StatisticsDatasource
import com.darkrockstudios.apps.hammer.common.data.references.ReferenceIndexDatasource
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.scenemetadata.SceneMetadata
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.scenemetadata.SceneMetadataDatasource
import com.darkrockstudios.apps.hammer.integration.HeadlessClient
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * The saved statistics and reference index hold ids, so they must follow a sync that re-IDs
 * something, even one that downloads nothing.
 */
class ReIdRefreshesCachesTest : RoundTripTestBase() {

	@Test
	@Timeout(value = 60)
	fun `a re-IDed chapter keeps its words under its new id`() = runBlocking {
		val client = syncedClient()
		val chapter = assertNotNull(client.sceneEditor.createGroup(parent = null, groupName = "Arrival"))
		val scene = client.createScene(chapter)
		client.countThenTakeIdsOnServer(chapter.id)

		client.syncDownloadingNothing()

		assertEquals(mapOf(scene.id + 1 to 3), client.savedStatistics().wordsByChapter)
	}

	@Test
	@Timeout(value = 60)
	fun `a re-IDed scene has its new id in both caches`() = runBlocking {
		val client = syncedClient()
		val scene = client.createScene()
		val entryId = client.createEntry()
		client.reference(scene, entryId)
		client.countThenTakeIdsOnServer(scene.id)

		client.syncDownloadingNothing()

		val newId = entryId + 1
		assertEquals(newId, client.savedStatistics().longestSceneId)
		assertEquals(newId, client.savedStatistics().lastEditedSceneId)
		assertEquals(mapOf(entryId to setOf(newId)), client.savedIndex().entryToScenes)
	}

	@Test
	@Timeout(value = 60)
	fun `a re-IDed entry has its new id in both caches`() = runBlocking {
		val client = syncedClient()
		val entryId = client.createEntry()
		val scene = client.createScene()
		client.reference(scene, entryId)
		client.countThenTakeIdsOnServer(entryId)

		client.syncDownloadingNothing()

		val newId = scene.id + 1
		assertEquals(listOf(newId), client.savedStatistics().topAppearances.map { it.entryId })
		assertEquals(mapOf(newId to setOf(scene.id)), client.savedIndex().entryToScenes)
	}

	@Test
	@Timeout(value = 60)
	fun `a sync cancelled between re-IDs leaves both caches stale, and a recount uses the new id`() = runBlocking {
		val client = syncedClient()
		val chapter = assertNotNull(client.sceneEditor.createGroup(parent = null, groupName = "Arrival"))
		val scene = client.createScene(chapter)
		client.countThenTakeIdsOnServer(scene.id)

		client.syncCancelledWhen { client.sceneEditor.getSceneItemFromId(chapter.id) == null }

		assertNotNull(client.sceneEditor.getSceneItemFromId(scene.id), "the scene is not re-IDed yet")
		assertTrue(client.savedStatistics().isDirty)
		assertTrue(client.savedIndex().isDirty)

		client.scope.get<ProjectStatisticsUseCase>().load()

		assertEquals(mapOf(scene.id + 1 to 3), client.savedStatistics().wordsByChapter)
	}

	@Test
	@Timeout(value = 60)
	fun `a re-ID after a recount marks both caches stale again`() = runBlocking {
		val client = syncedClient()
		val chapter = assertNotNull(client.sceneEditor.createGroup(parent = null, groupName = "Arrival"))
		val scene = client.createScene(chapter)
		val notReIdedYet = client.createScene(chapter)
		client.countThenTakeIdsOnServer(notReIdedYet.id)

		var recounted = false
		client.syncCancelledWhen {
			if (!recounted && client.sceneEditor.getSceneItemFromId(chapter.id) == null) {
				recounted = true
				client.scope.get<ProjectStatisticsUseCase>().load()
				assertFalse(client.savedStatistics().isDirty || client.savedIndex().isDirty)
			}
			client.sceneEditor.getSceneItemFromId(scene.id) == null
		}

		assertTrue(recounted)
		assertNotNull(client.sceneEditor.getSceneItemFromId(notReIdedYet.id))
		assertTrue(client.savedStatistics().isDirty)
		assertTrue(client.savedIndex().isDirty)
	}

	/**
	 * Synced twice, since the second sync stores the activity author the server set on the first.
	 * That marks the statistics stale, which would hide a missing mark in the sync under test.
	 */
	private suspend fun syncedClient(): HeadlessClient {
		val client = newClient(PROJECT)
		repeat(2) { assertTrue(client.syncNoConflict(), "warm-up sync should succeed") }
		return client
	}

	// Created through the repositories: the services mark the caches stale in the background.
	private suspend fun HeadlessClient.createScene(parent: SceneItem? = null): SceneItem {
		val scene = assertNotNull(sceneEditor.createScene(parent, "Dock"))
		sceneEditor.storeSceneMarkdownRaw(SceneContent(scene, "Three little words"))
		return scene
	}

	private suspend fun HeadlessClient.createEntry(): Int {
		val encyclopedia: EncyclopediaRepository = scope.get()
		val entry = assertNotNull(encyclopedia.createEntry("Bob", EntryType.PERSON, "A blacksmith", emptySet()).instance)
		encyclopedia.loadEntriesImperative()
		return entry.entry.id
	}

	private suspend fun HeadlessClient.reference(scene: SceneItem, entryId: Int) =
		scope.get<SceneMetadataDatasource>().storeMetadata(
			SceneMetadata(confirmedReferences = setOf(entryId), lastEdited = Instant.fromEpochSeconds(1_750_000_000)),
			scene.id,
		)

	/** Saves current caches, then [takeIdsOnServer]. */
	private suspend fun HeadlessClient.countThenTakeIdsOnServer(lastId: Int) {
		scope.get<ProjectStatisticsUseCase>().recalculate()
		assertFalse(savedStatistics().isDirty)
		assertFalse(savedIndex().isDirty)
		takeIdsOnServer(PROJECT, lastId)
	}

	private suspend fun HeadlessClient.syncDownloadingNothing() {
		val wire = tapWire()
		assertTrue(syncNoConflict(), "sync should succeed")
		assertEquals(emptyList(), wire.entitiesPulled())
	}

	private suspend fun HeadlessClient.savedStatistics() =
		assertNotNull(scope.get<StatisticsDatasource>().loadStatistics())

	private suspend fun HeadlessClient.savedIndex() =
		assertNotNull(scope.get<ReferenceIndexDatasource>().loadIndex())

	private companion object {
		const val PROJECT = "reid caches"
	}
}
