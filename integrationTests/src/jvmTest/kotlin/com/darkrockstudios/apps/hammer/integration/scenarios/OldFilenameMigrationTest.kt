package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.ProjectMetadata
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaRepository
import com.darkrockstudios.apps.hammer.common.data.migrator.DataMigrator
import com.darkrockstudios.apps.hammer.common.data.projectbackup.BackupRestoreResult
import com.darkrockstudios.apps.hammer.common.data.projectbackup.ProjectBackupService
import com.darkrockstudios.apps.hammer.integration.HeadlessClient
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import com.darkrockstudios.apps.hammer.integration.TestImages
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.koin.test.get
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Only the migrations know the `-` delimited filenames, so everything must be renamed before a project opens. */
class OldFilenameMigrationTest : RoundTripTestBase() {

	private fun HeadlessClient.write(relative: String, text: String) = write(relative, text.encodeToByteArray())

	private fun HeadlessClient.write(relative: String, bytes: ByteArray) {
		val fileSystem = get<FileSystem>()
		val path = projectPath / relative
		fileSystem.createDirectories(path.parent!!)
		fileSystem.write(path) { write(bytes) }
	}

	private suspend fun oldProject(name: String, marked: Boolean = true): HeadlessClient {
		val client = newClient(name)
		client.close()
		client.write("scenes/0-Opening-1.md", "It begins")
		client.write("scenes/1-Part One-2/0-Duel-3.md", "En garde")
		client.write("scenes/.archived/Cut-4.md", "Cut text")
		client.write("scenes/.drafts/1/1-5-First Take-1700000000.md", "Draft text")
		client.write(
			"encyclopedia/person/person-6-Bob.toml",
			"[entry]\nid = 6\nname = \"Bob\"\ntype = \"PERSON\"\ntext = \"About Bob\"\ntags = []\n",
		)
		client.write("encyclopedia/person/person-6-image.png", TestImages.png())
		val fileSystem = get<FileSystem>()
		val metadata = client.projectPath / ProjectMetadata.FILENAME
		if (marked) {
			val current = fileSystem.read(metadata) { readUtf8() }
			fileSystem.write(metadata) { writeUtf8(current.replace(Regex("dataVersion = \\d+"), "dataVersion = 1")) }
		} else {
			fileSystem.delete(metadata)
		}
		return client
	}

	private suspend fun assertEverythingVisible(client: HeadlessClient) {
		assertEquals(
			listOf(1, 2, 3),
			client.sceneEditor.rawTree.map { it.value.id }.filter { it != SceneItem.ROOT_ID }.sorted(),
		)
		assertEquals("En garde", client.sceneEditor.loadSceneMarkdownRaw(client.sceneEditor.getSceneItemFromId(3)!!))
		assertEquals(listOf(4), client.sceneEditor.getArchivedScenes().map { it.id })
		val draft = assertNotNull(client.draftRepository.getDraftDef(5))
		assertEquals("Draft text", client.draftRepository.loadDraftContent(draft))
		val entries = client.scope.get<EncyclopediaRepository>().apply { ensureEntriesLoaded() }
		val bob = entries.loadEntry(6).entry
		assertEquals("About Bob", bob.text)
		assertEquals(1, bob.images.size)
	}

	@Test
	@Timeout(value = 60)
	fun `a 3x project is fully visible after the startup migration`() = runBlocking {
		val client = oldProject("old names")

		get<DataMigrator>().handleDataMigration()

		assertEverythingVisible(reopen(client))
	}

	@Test
	@Timeout(value = 60)
	fun `a healed 3x folder is fully visible after the startup migration`() = runBlocking {
		val client = oldProject("old names healed", marked = false)

		get<DataMigrator>().handleDataMigration()

		assertEverythingVisible(reopen(client))
	}

	@Test
	@Timeout(value = 60)
	fun `a restored 3x backup is fully visible`() = runBlocking {
		val client = oldProject("old names backup")
		val backup = assertNotNull(get<ProjectBackupService>().createBackup(client.projectDef))

		assertEquals(
			BackupRestoreResult.Restored,
			get<ProjectBackupService>().restoreBackup(backup, client.projectDef.path),
		)

		assertEverythingVisible(reopen(client))
	}
}
