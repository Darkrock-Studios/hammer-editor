package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.base.http.EntityType
import com.darkrockstudios.apps.hammer.base.timeline.TimelineKind
import com.darkrockstudios.apps.hammer.common.data.SceneContent
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaRepository
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.ImagesRepository
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.PendingReId
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineEvent
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineRepository
import com.darkrockstudios.apps.hammer.integration.HeadlessClient
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import com.darkrockstudios.apps.hammer.integration.TestImages
import kotlinx.coroutines.runBlocking
import okio.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Each test leaves the files as they are when the app stops partway through a re-ID. */
class ReIdCrashRecoveryTest : RoundTripTestBase() {

	private suspend fun HeadlessClient.scene(name: String, text: String): SceneItem {
		val scene = assertNotNull(sceneEditor.createScene(parent = null, sceneName = name))
		sceneEditor.storeSceneMarkdownRaw(SceneContent(scene, text))
		return scene
	}

	/**
	 * A client whose scene has metadata, a draft and a timeline placement, all of which the server has.
	 * The scene's id is journaled as deleted, so only its re-ID is left to upload.
	 */
	private suspend fun clientWithDependents(project: String): Pair<HeadlessClient, SceneItem> {
		val client = newClient(project)
		val scene = client.scene("Moved", "text")
		val metadata = client.sceneEditorService.loadSceneMetadata(scene.id)
		client.sceneEditorService.storeMetadata(metadata.copy(outline = "outline"), scene.id)
		assertNotNull(client.draftRepository.saveDraft(scene, "Draft", "draft text"))
		client.placeOnTimeline(TimelineKind.SCENE, scene.id)
		assertTrue(client.syncNoConflict(), "initial sync")
		return client to scene
	}

	private suspend fun HeadlessClient.placeOnTimeline(kind: TimelineKind, subject: Int) {
		val id = scope.get<IdAllocator>().claimNextId()
		scope.get<TimeLineRepository>()
			.updateEvent(TimeLineEvent(id = id, order = 0, kind = kind, subject = subject, cachedTitle = "Placed"))
	}

	/** Journals a re-ID of [oldId] as sync does before anything moves; returns the new id. */
	private suspend fun HeadlessClient.beginReId(type: EntityType, oldId: Int): Int {
		val journal = scope.get<SyncJournal>()
		scope.get<IdAllocator>().findNextId()
		val newId = scope.get<IdAllocator>().peekNextId()
		journal.update { it.copy(deletedIds = it.deletedIds + oldId) }
		journal.recordNewId(newId)
		journal.beginReId(PendingReId(type, oldId, newId))
		return newId
	}

	private fun moveFile(from: Path, oldId: Int, newId: Int) =
		fileSystem.atomicMove(from, from.parent!! / from.name.replace("~$oldId.md", "~$newId.md"))

	private fun HeadlessClient.fileNamed(part: String): Path =
		fileSystem.listRecursively(projectPath).single { part in it.name }

	private suspend fun HeadlessClient.assertSceneWhole(newId: Int) {
		assertEquals(listOf(newId), sceneEditor.getScenes().filter { it.name == "Moved" }.map { it.id })
		assertEquals("text", sceneEditor.loadSceneMarkdownRaw(assertNotNull(sceneEditor.getSceneItemFromId(newId))))
		assertEquals("outline", sceneEditorService.loadSceneMetadata(newId).outline)
		assertEquals(listOf("Draft"), draftRepository.findDrafts(newId).map { it.draftName })
		assertEquals(listOf<Int?>(newId), scope.get<TimeLineRepository>().loadTimeline().events.map { it.subject })
	}

	private suspend fun assertRecovers(project: String, client: HeadlessClient, newId: Int) {
		assertTrue(client.syncNoConflict(), "the next sync")

		client.assertSceneWhole(newId)
		assertEquals(emptyList(), client.scope.get<SyncJournal>().pendingReIds())
		val other = secondDeviceFor(client, "$project b")
		assertTrue(other.syncNoConflict(), "another device's sync")
		other.assertSceneWhole(newId)
		assertConverged(project, client, other)
		assertResyncSilent(client)
	}

	@Test
	@Timeout(60)
	fun `a scene keeps everything when only its file moved`() = runBlocking {
		val project = "crash after scene"
		val (client, scene) = clientWithDependents(project)
		val newId = client.beginReId(EntityType.Scene, scene.id)
		moveFile(client.fileNamed("~Moved~"), scene.id, newId)

		val reopened = reopen(client)

		reopened.assertSceneWhole(newId)
		assertRecovers(project, reopened, newId)
	}

	@Test
	@Timeout(60)
	fun `a scene keeps everything when only its drafts moved`() = runBlocking {
		val project = "crash after drafts"
		val (client, scene) = clientWithDependents(project)
		val newId = client.beginReId(EntityType.Scene, scene.id)
		client.draftRepository.reIdScene(scene.id, newId)

		assertRecovers(project, reopen(client), newId)
	}

	@Test
	@Timeout(60)
	fun `a scene keeps every draft when only some of them moved`() = runBlocking {
		val project = "crash between drafts"
		val (client, scene) = clientWithDependents(project)
		assertNotNull(client.draftRepository.saveDraft(scene, "Second", "second text"))
		assertTrue(client.syncNoConflict(), "second draft's sync")
		val newId = client.beginReId(EntityType.Scene, scene.id)
		val unmoved = client.fileNamed("Second")
		client.draftRepository.reIdScene(scene.id, newId)
		fileSystem.createDirectories(unmoved.parent!!)
		fileSystem.atomicMove(client.fileNamed("Second"), unmoved)
		assertEquals(listOf("Second"), client.draftRepository.findDrafts(scene.id).map { it.draftName })
		assertEquals(listOf("Draft"), client.draftRepository.findDrafts(newId).map { it.draftName })
		// Another device used the new id and more before the retry, so the scene moves once more.
		takeIdsOnServer(project, newId + 3)

		val reopened = reopen(client)
		assertTrue(reopened.syncNoConflict(), "the next sync")

		val other = secondDeviceFor(reopened, "$project b")
		assertTrue(other.syncNoConflict(), "another device's sync")
		for (device in listOf(reopened, other)) {
			val moved = device.sceneEditor.getScenes().single { it.name == "Moved" }
			assertTrue(moved.id > newId + 3, "scene id ${moved.id}")
			val drafts = device.draftRepository.findDrafts(moved.id)
			assertEquals(
				mapOf("Draft" to "draft text", "Second" to "second text"),
				drafts.associate { it.draftName to device.draftRepository.loadDraftContent(it) },
			)
			assertEquals(2, device.draftRepository.getAllDrafts().size)
		}
		assertConverged(project, reopened, other)
		assertResyncSilent(reopened)
	}

	@Test
	@Timeout(60)
	fun `a scene keeps everything when the sync is retried without reopening the project`() = runBlocking {
		val project = "retry while open"
		val (client, scene) = clientWithDependents(project)
		val newId = client.beginReId(EntityType.Scene, scene.id)
		moveFile(client.fileNamed("~Moved~"), scene.id, newId)

		assertRecovers(project, client, newId)
	}

	@Test
	@Timeout(60)
	fun `what was rewritten but not marked still uploads`() = runBlocking {
		val project = "crash before marking"
		val (client, scene) = clientWithDependents(project)
		val newId = client.beginReId(EntityType.Scene, scene.id)
		client.draftRepository.reIdScene(scene.id, newId)
		client.sceneEditorService.reIdScene(scene.id, newId)
		client.scope.get<TimeLineRepository>().remapReferencedId(scene.id, newId, TimelineKind.SCENE)

		assertRecovers(project, reopen(client), newId)
	}

	@Test
	@Timeout(60)
	fun `a scene keeps its unsaved text`() = runBlocking {
		val (client, scene) = clientWithDependents("crash with unsaved text")
		val newId = client.beginReId(EntityType.Scene, scene.id)
		moveFile(client.fileNamed("~Moved~"), scene.id, newId)
		// Closing clears the temp files of scenes with nothing unsaved.
		client.close()
		val buffers = client.projectPath / "scenes" / ".buffers"
		fileSystem.createDirectories(buffers)
		fileSystem.write(buffers / "${scene.id}.md") { writeUtf8("unsaved") }

		val reopened = reopen(client)

		val moved = assertNotNull(reopened.sceneEditor.getSceneItemFromId(newId))
		assertEquals("unsaved", reopened.sceneEditorService.getCurrentSceneContentOrNull(moved))
	}

	@Test
	@Timeout(60)
	fun `unsaved text that moves after the project opened survives closing it`() = runBlocking {
		val (client, scene) = clientWithDependents("unsaved text while open")
		val newId = client.beginReId(EntityType.Scene, scene.id)
		moveFile(client.fileNamed("~Moved~"), scene.id, newId)
		val buffers = client.projectPath / "scenes" / ".buffers"
		fileSystem.createDirectories(buffers)
		fileSystem.write(buffers / "${scene.id}.md") { writeUtf8("unsaved") }

		assertTrue(client.syncNoConflict(), "the next sync")
		val reopened = reopen(client)

		val moved = assertNotNull(reopened.sceneEditor.getSceneItemFromId(newId))
		assertEquals("unsaved", reopened.sceneEditorService.getCurrentSceneContentOrNull(moved))
	}

	@Test
	@Timeout(60)
	fun `an outline written while duplicate files wait is kept`() = runBlocking {
		val (client, scene) = clientWithDependents("crash with duplicates")
		val other = client.scene("Other", "one")
		val newId = client.beginReId(EntityType.Scene, scene.id)
		moveFile(client.fileNamed("~Moved~"), scene.id, newId)
		val copy = client.fileNamed("~Other~").parent!! / "9~Copy~${other.id}.md"
		client.close()
		fileSystem.write(copy) { writeUtf8("two") }

		val reopened = reopen(client)
		val metadata = reopened.sceneEditorService.loadSceneMetadata(newId)
		assertEquals("outline", metadata.outline)
		reopened.sceneEditorService.storeMetadata(metadata.copy(outline = "newer"), newId)
		fileSystem.delete(copy)
		assertTrue(reopened.syncNoConflict(), "the next sync")

		assertEquals("newer", reopened.sceneEditorService.loadSceneMetadata(newId).outline)
		assertEquals(emptyList(), reopened.scope.get<SyncJournal>().pendingReIds())
	}

	@Test
	@Timeout(60)
	fun `an entry keeps its references when only its file moved`() = runBlocking {
		val project = "crash after entry"
		val client = newClient(project)
		val entries = client.scope.get<EncyclopediaRepository>()
		entries.ensureEntriesLoaded()
		val oldId = assertNotNull(entries.createEntry("Ada", EntryType.PERSON, "text", emptySet()).instance).entry.id
		val scene = client.scene("Scene", "text")
		val metadata = client.sceneEditorService.loadSceneMetadata(scene.id)
		client.sceneEditorService.storeMetadata(metadata.copy(confirmedReferences = setOf(oldId)), scene.id)
		client.placeOnTimeline(TimelineKind.ENTRY, oldId)
		assertTrue(client.syncNoConflict(), "initial sync")
		val newId = client.beginReId(EntityType.EncyclopediaEntry, oldId)
		val file = client.fileNamed("~Ada")
		fileSystem.atomicMove(file, file.parent!! / file.name.replace("~$oldId~", "~$newId~"))

		val reopened = reopen(client)
		assertTrue(reopened.syncNoConflict(), "the next sync")

		val other = secondDeviceFor(reopened, "$project b")
		assertTrue(other.syncNoConflict(), "another device's sync")
		for (device in listOf(reopened, other)) {
			val devicesEntries = device.scope.get<EncyclopediaRepository>()
			assertEquals(listOf(newId), devicesEntries.readEntryDefs().map { it.id })
			assertEquals(newId, devicesEntries.loadEntry(newId).entry.id)
			assertEquals(setOf(newId), device.sceneEditorService.loadSceneMetadata(scene.id).confirmedReferences)
			assertEquals(listOf<Int?>(newId), device.scope.get<TimeLineRepository>().loadTimeline().events.map { it.subject })
		}
		assertConverged(project, reopened, other)
	}

	@Test
	@Timeout(60)
	fun `an image keeps its references when only its file moved`() = runBlocking {
		val project = "crash after image"
		val client = newClient(project)
		val image = assertNotNull(client.scope.get<ImagesRepository>().create("map", TestImages.png(3), "png").image)
		val scene = client.scene("Scene", "![map](hammer://image/${image.id})")
		assertTrue(client.syncNoConflict(), "initial sync")
		val newId = client.beginReId(EntityType.Image, image.id)
		val file = client.fileNamed("~map.png")
		fileSystem.atomicMove(file, file.parent!! / "$newId~map.png")

		val reopened = reopen(client)
		assertTrue(reopened.syncNoConflict(), "the next sync")

		val synced = assertNotNull(reopened.sceneEditor.getSceneItemFromId(scene.id))
		assertEquals("![map](hammer://image/$newId)", reopened.sceneEditor.loadSceneMarkdownRaw(synced))
		assertConverged(project, reopened)
		assertResyncSilent(reopened)
	}
}
