package datamigrator

import com.darkrockstudios.apps.hammer.base.http.EntityType
import com.darkrockstudios.apps.hammer.base.http.createJsonSerializer
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.migrator.Migration6_7
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.PendingReId
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectSynchronizationData
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.readProjectSyncData
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.writeProjectSyncData
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import getProjectDef
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import utils.BaseTest
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Instant

class Migration6_7Test : BaseTest() {

	private lateinit var ffs: FakeFileSystem
	private lateinit var projDef: ProjectDef
	private val json = createJsonSerializer()

	@BeforeEach
	override fun setup() {
		super.setup()
		ffs = FakeFileSystem()
		projDef = getProjectDef("Reused Ids")
		ffs.createDirectories(projDef.path.toOkioPath())
	}

	private fun migrate(fileSystem: FileSystem = ffs) =
		Migration6_7(fileSystem, createTomlSerializer(), json).migrate(projDef)

	private fun file(path: String, text: String = "text") {
		val file = projDef.path.toOkioPath() / path
		ffs.createDirectories(file.parent!!)
		ffs.write(file) { writeUtf8(text) }
	}

	private fun directory(path: String) = ffs.createDirectories(projDef.path.toOkioPath() / path)

	private fun journal(): ProjectSynchronizationData? = readProjectSyncData(projDef, ffs, json)

	private fun journalOf(vararg deletedIds: Int, lastId: Int = 5): ProjectSynchronizationData =
		ProjectSynchronizationData(
			lastId = lastId,
			newIds = emptyList(),
			lastSync = Instant.DISTANT_PAST,
			dirty = emptyList(),
			deletedIds = deletedIds.toSet(),
			syncedHashes = mapOf(1 to "hash-1"),
			cachedProjectHash = "project-hash",
			cachedBagHash = "bag-hash",
		).also { writeProjectSyncData(projDef, ffs, json, it) }

	@Test
	fun `An entity that reused a deleted id is journaled to move to an unused one`() {
		file("scenes/0~Synced~1.md")
		file("scenes/1~Reused~5.md")
		val before = journalOf(5)

		migrate()

		assertEquals(
			before.copy(
				newIds = listOf(6),
				pendingReIds = listOf(PendingReId(EntityType.Scene, oldId = 5, newId = 6)),
				cachedProjectHash = null,
				cachedBagHash = null,
			),
			journal(),
		)
	}

	@Test
	fun `Every type of entity is found`() {
		file("scenes/0~Scene~1.md")
		file("scenes/.archived/Archived~2.md")
		file("notes/note-3.toml")
		file("scenes/.drafts/1/1~4~Draft~1700000000.md")
		file("timeline/timeline.toml", "[[events]]\nid = 5\norder = 0\ncontent = \"event\"\n")
		file("encyclopedia/person/person~6~Alice.toml")
		journalOf(1, 2, 3, 4, 5, 6, lastId = 6)

		migrate()

		assertEquals(
			setOf(
				EntityType.Scene to 1,
				EntityType.Scene to 2,
				EntityType.Note to 3,
				EntityType.SceneDraft to 4,
				EntityType.TimelineEvent to 5,
				EntityType.EncyclopediaEntry to 6,
			),
			journal()?.pendingReIds?.map { it.type to it.oldId }?.toSet(),
		)
		assertEquals((7..12).toList(), journal()?.newIds)
	}

	@Test
	fun `New ids are above every id the journal knows`() {
		file("scenes/0~Reused~5.md")
		writeProjectSyncData(projDef, ffs, json, journalOf(5, 9).copy(newIds = listOf(11)))

		migrate()

		assertEquals(listOf(11, 12), journal()?.newIds)
	}

	@Test
	fun `A group is only moved when it holds a scene`() {
		file("scenes/0~Holds~2/0~Nested~3/0~Scene~4.md")
		directory("scenes/1~Left over~5/0~Nested left over~6")
		journalOf(2, 3, 5, 6, lastId = 6)

		migrate()

		assertEquals(listOf(2, 3), journal()?.pendingReIds?.map { it.oldId })
	}

	@Test
	fun `A project whose deleted ids are all unused is left alone`() {
		file("scenes/0~Scene~1.md")
		val before = journalOf(5)

		migrate()

		assertEquals(before, journal())
	}

	@Test
	fun `A project that never synced gets no journal`() {
		file("scenes/0~Scene~1.md")

		migrate()

		assertNull(journal())
	}

	@Test
	fun `A second run changes nothing`() {
		file("scenes/0~Reused~5.md")
		journalOf(5)
		migrate()
		val migrated = journal()

		migrate()

		assertEquals(migrated, journal())
	}

	@Test
	fun `A project with files that can't be read right now is tried again next time`() {
		file("scenes/0~Reused~5.md")
		val before = journalOf(5)
		val offline = object : ForwardingFileSystem(ffs) {
			override fun list(dir: Path): List<Path> = throw IOException("offline")
		}

		assertFailsWith<IOException> { migrate(offline) }

		assertEquals(before, journal())
	}

	@Test
	fun `A file name the app can't read doesn't stop the project upgrading`() {
		file("scenes/0~Reused~5.md")
		file("scenes/1~Impossible id~99999999999.md")
		val before = journalOf(5)

		migrate()

		assertEquals(before, journal())
	}
}
