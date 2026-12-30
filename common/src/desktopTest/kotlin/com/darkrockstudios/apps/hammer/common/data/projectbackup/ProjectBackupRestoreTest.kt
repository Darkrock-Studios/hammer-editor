package com.darkrockstudios.apps.hammer.common.data.projectbackup

import PROJECT_1_NAME
import PROJECT_2_NAME
import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.base.board.BoardDef
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData
import com.darkrockstudios.apps.hammer.base.http.readToml
import com.darkrockstudios.apps.hammer.base.props.PropertyBag
import com.darkrockstudios.apps.hammer.base.props.PropertyEntry
import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.ProjectMetadata
import com.darkrockstudios.apps.hammer.common.data.ProjectCachePaths
import com.darkrockstudios.apps.hammer.common.data.createProjectScope
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesDatasource
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContainer
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContent
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataDatasource
import com.darkrockstudios.apps.hammer.common.data.projectdata.StoredProjectData
import com.darkrockstudios.apps.hammer.common.data.projectdata.readStoredProjectData
import com.darkrockstudios.apps.hammer.common.data.projectdata.saveStoredProjectData
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectSynchronizationData
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournalDatasource
import com.darkrockstudios.apps.hammer.common.fileio.okio.isWithin
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import createProject
import getProjectDef
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import listedProjectId
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Sink
import okio.Source
import org.junit.jupiter.api.Test
import repositories.projectsrepository.ProjectsRepositoryBaseTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class ProjectBackupRestoreTest : ProjectsRepositoryBaseTest() {

	private val projectDef = getProjectDef(PROJECT_1_NAME)
	private val laterWork get() = projectDef.path.toOkioPath() / "later work.md"

	@Test
	fun `Restoring over a project in use is refused and leaves the project untouched`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		val repo = projectsRepository()
		val projectId = repo.listedProjectId(projectDef)
		val backups = backupService(repo)
		val backup = assertNotNull(backups.createBackup(projectDef))
		ffs.write(laterWork) { writeUtf8("written after the backup") }
		val projectScope = createProjectScope(projectDef)

		val result = try {
			backups.restoreBackup(backup)
		} finally {
			projectScope.close()
		}

		assertEquals(BackupRestoreResult.ProjectInUse, result)
		assertEquals("written after the backup", ffs.read(laterWork) { readUtf8() })
		assertEquals(projectId, repo.listedProjectId(projectDef))
	}

	@Test
	fun `A project open under an id since lost on disk is still in use`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		val repo = projectsRepository()
		val backups = backupService(repo)
		val backup = assertNotNull(backups.createBackup(projectDef))
		val projectScope = createProjectScope(projectDef.copy(id = ProjectId.randomUUID()))

		val result = try {
			backups.restoreBackup(backup)
		} finally {
			projectScope.close()
		}

		assertEquals(BackupRestoreResult.ProjectInUse, result)
	}

	@Test
	fun `Restoring over a project replaces its content and keeps its id`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		val repo = projectsRepository()
		val projectId = repo.listedProjectId(projectDef)
		val backups = backupService(repo)
		val backup = assertNotNull(backups.createBackup(projectDef))
		ffs.write(laterWork) { writeUtf8("written after the backup") }

		assertEquals(BackupRestoreResult.Restored, backups.restoreBackup(backup))

		assertFalse(ffs.exists(laterWork))
		assertEquals(projectId, repo.listedProjectId(projectDef))
	}

	@Test
	fun `Restoring over a project clears its caches`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		val repo = projectsRepository()
		val backups = backupService(repo)
		val backup = assertNotNull(backups.createBackup(projectDef))
		val listed = repo.getProjects().single()
		val cacheDir = ProjectCachePaths.projectCacheDirectory(ffs, listed)
		ffs.write(ProjectCachePaths.fileToWrite(ffs, cacheDir, listed, "stats.toml")) { writeUtf8("") }

		assertEquals(BackupRestoreResult.Restored, backups.restoreBackup(backup))

		assertFalse(ffs.exists(cacheDir))
	}

	@Test
	fun `Restoring into another project's folder clears that project's caches`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		createProject(ffs, PROJECT_2_NAME)
		val repo = projectsRepository()
		val backups = backupService(repo)
		val backup = assertNotNull(backups.createBackup(projectDef))
		val destination = repo.getProjects().single { it.name == PROJECT_2_NAME }
		val cacheDir = ProjectCachePaths.projectCacheDirectory(ffs, destination)
		ffs.write(ProjectCachePaths.fileToWrite(ffs, cacheDir, destination, "stats.toml")) { writeUtf8("") }

		assertEquals(BackupRestoreResult.Restored, backups.restoreBackup(backup, destination.path))

		assertFalse(ffs.exists(cacheDir))
	}

	@Test
	fun `A restore whose caches cannot be cleared fails and leaves the project untouched`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		val repo = projectsRepository()
		val backup = assertNotNull(backupService(repo).createBackup(projectDef))
		val listed = repo.getProjects().single()
		val cacheDir = ProjectCachePaths.projectCacheDirectory(ffs, listed)
		ffs.write(ProjectCachePaths.fileToWrite(ffs, cacheDir, listed, "stats.toml")) { writeUtf8("") }
		ffs.write(laterWork) { writeUtf8("written after the backup") }
		val lockedCache = object : ForwardingFileSystem(ffs) {
			override fun delete(path: Path, mustExist: Boolean) {
				if (path.isWithin(ProjectCachePaths.projectsCacheRoot())) throw IOException("locked")
				super.delete(path, mustExist)
			}
		}

		assertEquals(BackupRestoreResult.Failed, backupService(repo, lockedCache).restoreBackup(backup))

		assertEquals("written after the backup", ffs.read(laterWork) { readUtf8() })
	}

	@Test
	fun `Restoring a deleted project's backup puts the project back`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		val repo = projectsRepository()
		val backups = backupService(repo)
		val backup = assertNotNull(backups.createBackup(projectDef))
		repo.deleteProject(projectDef)

		assertEquals(BackupRestoreResult.Restored, backups.restoreBackup(backup))

		assertEquals(listOf(PROJECT_1_NAME), repo.getProjects().map { it.name })
	}

	private val restoredAt = Instant.parse("2025-12-28T16:29:00Z")
	private val at = restoredAt.toEpochMilliseconds()
	private val projectDir get() = projectDef.path.toOkioPath()
	private val settingsPath get() = projectDir / ProjectDataDatasource.FILENAME
	private val journalPath get() = projectDir / SyncJournalDatasource.SYNC_FILE_NAME

	private val syncedJournal = ProjectSynchronizationData(
		lastId = 3,
		newIds = emptyList(),
		lastSync = Instant.fromEpochSeconds(1_000_000),
		dirty = emptyList(),
		deletedIds = emptySet(),
		cachedProjectHash = "project-hash",
		cachedBagHash = "bag-hash",
	)

	private fun notePath(id: Int) = projectDir / NotesDatasource.NOTES_DIRECTORY / NotesDatasource.getNoteFilenameFromId(id)

	private fun writeNote(id: Int, props: PropertyBag, path: Path = notePath(id)) {
		val note = NoteContent(id, Instant.fromEpochSeconds(1), "Note $id\n\n  \"text\"", setOf("tag"), props)
		ffs.createDirectories(path.parent!!)
		ffs.write(path) { writeUtf8(NotesDatasource.encodeNote(NoteContainer(note), toml)) }
	}

	private fun readNote(path: Path): NoteContent = ffs.readToml<NoteContainer>(path, toml).note

	private fun readBag(id: Int): PropertyBag = readNote(notePath(id)).props

	private fun writeBoards(vararg boards: BoardDef) = saveStoredProjectData(
		projectDef, ffs, toml, StoredProjectData(ProjectData(authorName = "Author", boards = boards.toList())),
	)

	private fun readSettings(): StoredProjectData = readStoredProjectData(projectDef, ffs, toml)

	private fun writeJournal(journal: ProjectSynchronizationData = syncedJournal) =
		ffs.write(journalPath) { writeUtf8(json.encodeToString(journal)) }

	private fun readJournal(): ProjectSynchronizationData = ffs.read(journalPath) { json.decodeFromString(readUtf8()) }

	private fun placedOnA(at: Long): PropertyBag = mapOf("board" to mapOf("place:a" to PropertyEntry("1,2,0", at)))

	@Test
	fun `a restore stamps note bags and boards with the restore time and records it`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		val later = at + 1000
		writeNote(
			1,
			mapOf(
				"board" to mapOf(
					"color" to PropertyEntry("red", 10),
					"place:a" to PropertyEntry(null, 20),
					"place:b" to PropertyEntry("1,2,0", later),
				),
				"plugin" to mapOf("key" to PropertyEntry("value", 30)),
			),
		)
		writeBoards(BoardDef("a", "Plot", 10), BoardDef("b", "Cast", later), BoardDef("gone", null, 20))
		writeJournal()
		val before = readNote(notePath(1))
		val backups = backupService(projectsRepository(), now = restoredAt)
		val backup = assertNotNull(backups.createBackup(projectDef))

		assertEquals(BackupRestoreResult.Restored, backups.restoreBackup(backup))

		assertEquals(
			before.copy(
				props = mapOf(
					"board" to mapOf(
						"color" to PropertyEntry("red", at),
						"place:a" to PropertyEntry(null, at),
						"place:b" to PropertyEntry("1,2,0", later),
					),
					"plugin" to mapOf("key" to PropertyEntry("value", at)),
				)
			),
			readNote(notePath(1)),
		)
		assertEquals(
			StoredProjectData(
				ProjectData(
					authorName = "Author",
					boards = listOf(BoardDef("a", "Plot", at), BoardDef("b", "Cast", later), BoardDef("gone", null, at)),
				)
			),
			readSettings(),
		)
		val journal = readJournal()
		assertEquals(RestoredBoards(at, setOf("a", "b")), journal.restoredBoards)
		assertTrue(journal.verifyAllEntities)
		assertNull(journal.cachedProjectHash)
		assertNull(journal.cachedBagHash)
	}

	@Test
	fun `the record survives the restored project getting a fresh id`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		writeBoards(BoardDef("a", "Plot", 10))
		writeJournal()
		val repo = projectsRepository()
		val oldId = repo.listedProjectId(projectDef)
		val backups = backupService(repo, now = restoredAt)
		val backup = assertNotNull(backups.createBackup(projectDef))
		repo.deleteProject(projectDef)

		assertEquals(BackupRestoreResult.Restored, backups.restoreBackup(backup))

		assertNotEquals(oldId, repo.listedProjectId(projectDef))
		assertEquals(RestoredBoards(at, setOf("a")), readJournal().restoredBoards)
	}

	@Test
	fun `a second restore records the boards of its own backup`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		writeNote(1, placedOnA(10))
		writeBoards(BoardDef("a", "Plot", 10), BoardDef("b", "Cast", 10))
		// The backup was taken while an earlier restore was waiting for its first sync.
		writeJournal(syncedJournal.copy(restoredBoards = RestoredBoards(5, setOf("old"))))
		val repo = projectsRepository()
		val firstBackups = backupService(repo, now = restoredAt)
		assertEquals(
			BackupRestoreResult.Restored,
			firstBackups.restoreBackup(assertNotNull(firstBackups.createBackup(projectDef))),
		)
		assertEquals(RestoredBoards(at, setOf("a", "b")), readJournal().restoredBoards)
		writeBoards(BoardDef("a", "Plot", at), BoardDef("b", null, at + 5))
		val secondBackups = backupService(repo, now = Instant.fromEpochMilliseconds(at + 60_000))
		val secondBackup = assertNotNull(secondBackups.createBackup(projectDef))

		assertEquals(BackupRestoreResult.Restored, secondBackups.restoreBackup(secondBackup))

		assertEquals(RestoredBoards(at + 60_000, setOf("a")), readJournal().restoredBoards)
		assertEquals(placedOnA(at + 60_000), readBag(1))
	}

	@Test
	fun `a backup without bags or boards has none of its files rewritten`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		writeNote(1, emptyMap())
		// Not how it would be written, so a rewrite would show.
		val note = ffs.read(notePath(1)) { readUtf8() } + "\n# By hand\n"
		ffs.write(notePath(1)) { writeUtf8(note) }
		val settings = "[data]\nauthorName = \"Author\"\n# By hand\n"
		ffs.write(settingsPath) { writeUtf8(settings) }
		writeJournal()
		val backups = backupService(projectsRepository(), now = restoredAt)
		val backup = assertNotNull(backups.createBackup(projectDef))

		assertEquals(BackupRestoreResult.Restored, backups.restoreBackup(backup))

		assertEquals(note, ffs.read(notePath(1)) { readUtf8() })
		assertEquals(settings, ffs.read(settingsPath) { readUtf8() })
		assertEquals(emptySet(), assertNotNull(readJournal().restoredBoards).boardIds)
	}

	@Test
	fun `a restored project that never synced is stamped but gets no journal`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		writeNote(1, placedOnA(10))
		writeBoards(BoardDef("a", "Plot", 10))
		val backups = backupService(projectsRepository(), now = restoredAt)
		val backup = assertNotNull(backups.createBackup(projectDef))

		assertEquals(BackupRestoreResult.Restored, backups.restoreBackup(backup))

		assertEquals(placedOnA(at), readBag(1))
		assertEquals(listOf(BoardDef("a", "Plot", at)), readSettings().data.boards)
		assertFalse(ffs.exists(journalPath))
	}

	@Test
	fun `a backup from before the first sync is recorded when the project has synced since`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		writeBoards(BoardDef("a", "Plot", 10))
		val backups = backupService(projectsRepository(), now = restoredAt)
		val backup = assertNotNull(backups.createBackup(projectDef))
		writeJournal()

		assertEquals(BackupRestoreResult.Restored, backups.restoreBackup(backup))

		assertEquals(RestoredBoards(at, setOf("a")), readJournal().restoredBoards)
	}

	@Test
	fun `settings that can't be read are never replaced by a restore`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		writeNote(1, placedOnA(10))
		writeBoards(BoardDef("a", "Plot", 10))
		writeJournal()
		val settings = ffs.read(settingsPath) { readUtf8() }
		val backup = assertNotNull(backupService(projectsRepository()).createBackup(projectDef))
		val locked = object : ForwardingFileSystem(ffs) {
			override fun source(file: Path): Source {
				if (file == settingsPath) throw IOException("locked")
				return super.source(file)
			}
		}

		val result = backupService(projectsRepository(locked), locked, restoredAt).restoreBackup(backup)

		assertEquals(BackupRestoreResult.Restored, result)
		assertEquals(settings, ffs.read(settingsPath) { readUtf8() })
		assertEquals(placedOnA(at), readBag(1))
		assertEquals(RestoredBoards(at, emptySet()), readJournal().restoredBoards)
	}

	@Test
	fun `boards that can't be saved are left out of the record`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		writeNote(1, placedOnA(10))
		writeBoards(BoardDef("a", "Plot", 10))
		writeJournal()
		val settings = ffs.read(settingsPath) { readUtf8() }
		val backup = assertNotNull(backupService(projectsRepository()).createBackup(projectDef))
		val locked = object : ForwardingFileSystem(ffs) {
			override fun sink(file: Path, mustCreate: Boolean): Sink {
				if (file == settingsPath) throw IOException("locked")
				return super.sink(file, mustCreate)
			}
		}

		val result = backupService(projectsRepository(locked), locked, restoredAt).restoreBackup(backup)

		assertEquals(BackupRestoreResult.Restored, result)
		assertEquals(settings, ffs.read(settingsPath) { readUtf8() })
		assertEquals(placedOnA(at), readBag(1))
		assertEquals(RestoredBoards(at, emptySet()), readJournal().restoredBoards)
	}

	@Test
	fun `damaged settings are set aside by a restore and nothing is saved over them`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		writeNote(1, placedOnA(10))
		ffs.write(settingsPath) { writeUtf8("[data\nboards = oops") }
		writeJournal()
		val backups = backupService(projectsRepository(), now = restoredAt)
		val backup = assertNotNull(backups.createBackup(projectDef))

		assertEquals(BackupRestoreResult.Restored, backups.restoreBackup(backup))

		assertFalse(ffs.exists(settingsPath))
		val aside = ffs.list(projectDir).single { it.name.startsWith(ProjectDataDatasource.CORRUPT_PREFIX) }
		assertEquals("[data\nboards = oops", ffs.read(aside) { readUtf8() })
		assertEquals(placedOnA(at), readBag(1))
	}

	@Test
	fun `a note that can't be read or written is left alone and the others are stamped`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		(1..4).forEach { writeNote(it, placedOnA(10)) }
		ffs.write(notePath(1)) { writeUtf8("[note\nnot toml") }
		writeBoards(BoardDef("a", "Plot", 10))
		writeJournal()
		val backup = assertNotNull(backupService(projectsRepository()).createBackup(projectDef))
		val locked = object : ForwardingFileSystem(ffs) {
			override fun source(file: Path): Source {
				if (file == notePath(2)) throw IOException("locked")
				return super.source(file)
			}

			override fun atomicMove(source: Path, target: Path) {
				if (target == notePath(3)) throw IOException("locked")
				super.atomicMove(source, target)
			}
		}

		val result = backupService(projectsRepository(locked), locked, restoredAt).restoreBackup(backup)

		assertEquals(BackupRestoreResult.Restored, result)
		assertEquals("[note\nnot toml", ffs.read(notePath(1)) { readUtf8() })
		assertEquals(placedOnA(10), readBag(2))
		assertEquals(placedOnA(10), readBag(3))
		assertEquals(placedOnA(at), readBag(4))
		assertEquals(
			listOf(1, 2, 3, 4).map { NotesDatasource.getNoteFilenameFromId(it) },
			ffs.list(notePath(1).parent!!).map { it.name },
		)
		assertEquals(RestoredBoards(at, setOf("a")), readJournal().restoredBoards)
	}

	@Test
	fun `two files with the same note id are each stamped where they are`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		val copy = notePath(7)
		writeNote(1, placedOnA(10))
		writeNote(1, placedOnA(20), path = copy)
		val backups = backupService(projectsRepository(), now = restoredAt)
		val backup = assertNotNull(backups.createBackup(projectDef))

		assertEquals(BackupRestoreResult.Restored, backups.restoreBackup(backup))

		assertEquals(placedOnA(at), readBag(1))
		assertEquals(placedOnA(at), readNote(copy).props)
	}

	@Test
	fun `a restore that stops while stamping notes records nothing`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		writeNote(1, placedOnA(10))
		writeBoards(BoardDef("a", "Plot", 10))
		writeJournal(syncedJournal.copy(restoredBoards = RestoredBoards(5, setOf("old"))))
		val backup = assertNotNull(backupService(projectsRepository()).createBackup(projectDef))
		val stops = object : ForwardingFileSystem(ffs) {
			override fun atomicMove(source: Path, target: Path) {
				check(target != notePath(1)) { "stopped" }
				super.atomicMove(source, target)
			}
		}

		val result = backupService(projectsRepository(stops), stops, restoredAt).restoreBackup(backup)

		assertEquals(BackupRestoreResult.Restored, result)
		assertEquals(listOf(BoardDef("a", "Plot", at)), readSettings().data.boards)
		// Without the layout in place, the record would only take away the server's newer one.
		assertNull(readJournal().restoredBoards)
		assertTrue(readJournal().verifyAllEntities)
	}

	@Test
	fun `a restore cancelled once the project is swapped in still finishes`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		(1..3).forEach { writeNote(it, placedOnA(10)) }
		writeBoards(BoardDef("a", "Plot", 10))
		writeJournal()
		val backup = assertNotNull(backupService(projectsRepository()).createBackup(projectDef))

		for (cancelAt in listOf(projectDir, notePath(1))) {
			lateinit var restore: Job
			val cancels = object : ForwardingFileSystem(ffs) {
				override fun atomicMove(source: Path, target: Path) {
					if (target == cancelAt) restore.cancel()
					super.atomicMove(source, target)
				}
			}
			val backups = backupService(projectsRepository(cancels), cancels, restoredAt)
			restore = launch { backups.restoreBackup(backup) }
			restore.join()

			assertTrue(restore.isCancelled)
			(1..3).forEach { assertEquals(placedOnA(at), readBag(it), "note $it, cancelled at $cancelAt") }
			assertEquals(listOf(BoardDef("a", "Plot", at)), readSettings().data.boards)
			assertEquals(RestoredBoards(at, setOf("a")), readJournal().restoredBoards)
		}
	}

	@Test
	fun `a restore cancelled while unzipping leaves the project untouched`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		val repo = projectsRepository()
		val backup = assertNotNull(backupService(repo).createBackup(projectDef))
		val listed = repo.getProjects().single()
		val cacheDir = ProjectCachePaths.projectCacheDirectory(ffs, listed)
		ffs.write(ProjectCachePaths.fileToWrite(ffs, cacheDir, listed, "stats.toml")) { writeUtf8("") }
		ffs.write(laterWork) { writeUtf8("written after the backup") }
		val staging = backup.path.toOkioPath().parent!! / ".restore"
		lateinit var restore: Job
		val cancels = object : ForwardingFileSystem(ffs) {
			override fun sink(file: Path, mustCreate: Boolean): Sink {
				if (file.isWithin(staging)) restore.cancel()
				return super.sink(file, mustCreate)
			}
		}
		val backups = backupService(repo, cancels)
		restore = launch { backups.restoreBackup(backup) }
		restore.join()

		assertTrue(restore.isCancelled)
		assertEquals("written after the backup", ffs.read(laterWork) { readUtf8() })
		assertTrue(ffs.exists(cacheDir))
		assertFalse(ffs.exists(staging))
	}

	@Test
	fun `a healed or adopted project records no restored boards`() = scope.runTest {
		createProject(ffs, PROJECT_1_NAME)
		writeNote(1, placedOnA(10))
		writeBoards(BoardDef("a", "Plot", 10))
		writeJournal(syncedJournal.copy(restoredBoards = RestoredBoards(5, setOf("a"))))
		val repo = projectsRepository()

		ffs.delete(projectDir / ProjectMetadata.FILENAME)
		repo.healUnmarkedProjectDirectories().single()

		assertNull(readJournal().restoredBoards)
		assertTrue(readJournal().verifyAllEntities)

		writeJournal()
		ffs.delete(projectDir / ProjectMetadata.FILENAME)
		assertNotNull(repo.adoptUnmarkedDirectory(PROJECT_1_NAME, ProjectId.randomUUID(), serverKnowsProject = true))

		assertNull(readJournal().restoredBoards)
		assertEquals(placedOnA(10), readBag(1))
		assertEquals(listOf(BoardDef("a", "Plot", 10)), readSettings().data.boards)
	}
}
