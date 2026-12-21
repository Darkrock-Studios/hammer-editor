package repositories.references

import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaRepository
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EntryLoadError
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryContainer
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryContent
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryDef
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataRepository
import com.darkrockstudios.apps.hammer.common.data.projectdata.StoredProjectData
import com.darkrockstudios.apps.hammer.common.data.references.*
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneMetadataRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.scenemetadata.SceneMetadata
import com.darkrockstudios.apps.hammer.common.data.tree.ImmutableTree
import com.darkrockstudios.apps.hammer.common.data.tree.TreeValue
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import getProject1Def
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okio.IOException
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import utils.BaseTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import utils.createPerson
import utils.realEncyclopediaRepository

class ReferenceIndexServiceTest : BaseTest() {

	private val projectDef = getProject1Def()
	private lateinit var ffs: FakeFileSystem
	private lateinit var datasource: ReferenceIndexDatasource
	private lateinit var repository: ReferenceIndexRepository
	private lateinit var sceneEditor: SceneRepository
	private lateinit var sceneMetadataRepository: SceneMetadataRepository
	private lateinit var encyclopedia: EncyclopediaRepository

	@BeforeEach
	override fun setup() {
		super.setup()
		ffs = FakeFileSystem()
		val toml = createTomlSerializer()
		setupKoin(module {
			single { ffs }
			single { toml }
		})
		datasource = ReferenceIndexDatasource(ffs, toml, projectDef)
		repository = ReferenceIndexRepository(projectDef, datasource)
		sceneEditor = mockk(relaxed = true)
		sceneMetadataRepository = mockk(relaxed = true)
		encyclopedia = mockk(relaxed = true)
	}

	private fun makeService(
		config: ReferenceIndexConfig = ReferenceIndexConfig.default(),
		language: String? = "en",
	) = ReferenceIndexService(
		projectDef = projectDef,
		repository = repository,
		sceneEditorRepository = sceneEditor,
		sceneMetadataRepository = sceneMetadataRepository,
		encyclopediaRepository = encyclopedia,
		projectData = mockk<ProjectDataRepository> {
			coEvery { load() } returns StoredProjectData(ProjectData(language = language))
		},
		matcher = WholeWordCaseSensitiveMatcher(),
		config = config,
		clock = Clock.System,
	)

	private fun sceneItem(id: Int, name: String = "Scene $id") = SceneItem(
		projectDef = projectDef,
		type = SceneItem.Type.Scene,
		id = id,
		name = name,
		order = id,
	)

	private fun rootItem() = SceneItem(
		projectDef = projectDef,
		type = SceneItem.Type.Root,
		id = SceneItem.ROOT_ID,
		name = "",
		order = 0,
	)

	private fun stubSceneTree(scenes: List<Pair<SceneItem, SceneMetadata>>) {
		val children = scenes.mapIndexed { idx, (item, _) ->
			TreeValue(
				value = item,
				index = idx + 1,
				parent = 0,
				children = persistentListOf(),
				depth = 1,
				totalChildren = 0,
			)
		}.toImmutableList()
		val root = TreeValue(
			value = rootItem(),
			index = 0,
			parent = -1,
			children = children,
			depth = 0,
			totalChildren = children.size,
		)
		val tree = ImmutableTree(root, totalChildren = children.size + 1)
		val flow = MutableSharedFlow<ImmutableTree<SceneItem>>(
			replay = 1, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST
		).apply { tryEmit(tree) }
		every { sceneEditor.sceneTreeUpdates } returns flow
		coEvery { sceneEditor.getArchivedScenes() } returns emptyList()
		for ((item, metadata) in scenes) {
			coEvery { sceneMetadataRepository.loadSceneMetadata(item.id) } returns metadata
		}
	}

	/** Entries changed through the repository: created, renamed, deleted. */
	private val entryChanged = MutableSharedFlow<Int>(extraBufferCapacity = 64)

	private fun stubEntries(entries: List<EntryContent>) {
		val defs = entries.map { it.toDef(projectDef) }
		val flow = MutableSharedFlow<List<EntryDef>>(
			replay = 1, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST
		).apply { tryEmit(defs) }
		every { encyclopedia.entryListFlow } returns flow
		every { encyclopedia.entryChangedFlow } returns entryChanged
		coEvery { encyclopedia.readEntryDefs() } returns defs
		for (entry in entries) {
			every { encyclopedia.loadEntry(entry.toDef(projectDef)) } returns EntryContainer(entry)
		}
	}

	private suspend fun ReferenceIndexService.suggest(text: String): List<Int> =
		computeAutoReferencesForScene(sceneId = 10, sceneText = text, metadata = SceneMetadata()).map { it.entryId }

	private fun person(id: Int, name: String, aliases: List<String> = emptyList()) =
		EntryContent(id = id, name = name, type = EntryType.PERSON, text = "", tags = emptySet(), aliases = aliases)

	private fun place(id: Int, name: String) =
		EntryContent(id = id, name = name, type = EntryType.PLACE, text = "", tags = emptySet())

	private fun entryOfType(id: Int, name: String, type: EntryType) =
		EntryContent(id = id, name = name, type = type, text = "", tags = emptySet())

	@Test
	fun `recalculate builds inverted forward map from confirmed references`() = runTest(mainTestDispatcher) {
		stubSceneTree(
			listOf(
				sceneItem(10) to SceneMetadata(confirmedReferences = setOf(1, 2)),
				sceneItem(11) to SceneMetadata(confirmedReferences = setOf(2, 3)),
				sceneItem(12) to SceneMetadata(),
			)
		)
		stubEntries(emptyList())

		val index = makeService().recalculate()

		assertEquals(setOf(10), index.entryToScenes[1])
		assertEquals(setOf(10, 11), index.entryToScenes[2])
		assertEquals(setOf(11), index.entryToScenes[3])
		assertFalse(index.isDirty)
	}

	@Test
	fun `recalculate keeps confirmed entries even when names are not in text`() = runTest(mainTestDispatcher) {
		stubSceneTree(
			listOf(sceneItem(10) to SceneMetadata(confirmedReferences = setOf(1)))
		)
		stubEntries(emptyList())

		val index = makeService().recalculate()

		assertEquals(setOf(10), index.entryToScenes[1])
	}

	@Test
	fun `recalculate also walks archived scenes`() = runTest(mainTestDispatcher) {
		stubSceneTree(
			listOf(sceneItem(10) to SceneMetadata(confirmedReferences = setOf(1)))
		)
		val archived = sceneItem(99, "Archived").copy(archived = true)
		coEvery { sceneEditor.getArchivedScenes() } returns listOf(archived)
		coEvery { sceneMetadataRepository.loadSceneMetadata(99) } returns SceneMetadata(confirmedReferences = setOf(1))
		stubEntries(emptyList())

		val index = makeService().recalculate()

		assertEquals(setOf(10, 99), index.entryToScenes[1])
	}

	@Test
	fun `computeAutoReferencesForScene returns plain matches when not confirmed or dismissed`() =
		runTest(mainTestDispatcher) {
			stubEntries(listOf(person(1, "Bob")))
			val service = makeService()

			val suggestions = service.computeAutoReferencesForScene(
				sceneId = 10,
				sceneText = "Bob walked away.",
				metadata = SceneMetadata(),
			)

			assertEquals(1, suggestions.size)
			assertEquals(1, suggestions[0].entryId)
			assertEquals("Bob", suggestions[0].matchedAlias)
		}

	@Test
	fun `computeAutoReferencesForScene matches plurals`() = runTest(mainTestDispatcher) {
		stubEntries(listOf(person(1, "Tallow"), person(2, "Marsh")))
		val service = makeService()

		val suggestions = service.computeAutoReferencesForScene(
			sceneId = 10,
			sceneText = "The Tallows and the Marshes left.",
			metadata = SceneMetadata(),
		)

		assertEquals(listOf(1 to "Tallow", 2 to "Marsh"), suggestions.map { it.entryId to it.matchedAlias })
	}

	@Test
	fun `computeAutoReferencesForScene matches only exact names in a language without plural endings`() =
		runTest(mainTestDispatcher) {
			stubEntries(listOf(person(1, "Tallow"), person(2, "Marsh")))

			val suggestions = makeService(language = "de").computeAutoReferencesForScene(
				sceneId = 10,
				sceneText = "Die Tallows und Marsh gingen.",
				metadata = SceneMetadata(),
			)

			assertEquals(listOf(2), suggestions.map { it.entryId })
		}

	@Test
	fun `computeAutoReferencesForScene matches no plurals when the project language is unset`() =
		runTest(mainTestDispatcher) {
			stubEntries(listOf(person(1, "Tallow")))

			val suggestions = makeService(language = null).computeAutoReferencesForScene(
				sceneId = 10,
				sceneText = "The Tallows left.",
				metadata = SceneMetadata(),
			)

			assertTrue(suggestions.isEmpty())
		}

	@Test
	fun `computeAutoReferencesForScene skips an entry that fails to load`() = runTest(mainTestDispatcher) {
		val bob = person(1, "Bob")
		val carol = person(2, "Carol")
		stubEntries(listOf(bob, carol))
		every { encyclopedia.loadEntry(carol.toDef(projectDef)) } throws
			EntryLoadError(HPath("/carol.toml", "carol.toml", true), IOException("missing"))
		val service = makeService()

		val suggestions = service.computeAutoReferencesForScene(
			sceneId = 10,
			sceneText = "Bob met Carol.",
			metadata = SceneMetadata(),
		)

		assertEquals(listOf(1), suggestions.map { it.entryId })
	}

	private fun useRealEncyclopedia() {
		encyclopedia = realEncyclopediaRepository(projectDef, ffs)
	}

	@Test
	fun `a renamed entry is matched under its new name`() = runTest(mainTestDispatcher) {
		useRealEncyclopedia()
		val bob = encyclopedia.createPerson(projectDef, 1, "Bob")
		val service = makeService()
		advanceUntilIdle()
		assertEquals(listOf(1), service.suggest("Bob arrived."))

		encyclopedia.updateEntry(
			oldEntryDef = bob,
			name = "Robert",
			text = "",
			tags = emptySet(),
			excludeFromDictionary = false,
			images = emptyList(),
		)
		advanceUntilIdle()

		assertEquals(listOf(1), service.suggest("Robert arrived."))
		assertEquals(emptyList(), service.suggest("Bob arrived."))
	}

	@Test
	fun `an entry change drops the cached entries`() = runTest(mainTestDispatcher) {
		val bob = person(1, "Bob")
		val carol = person(2, "Carol")
		stubEntries(listOf(bob))
		val service = makeService()
		assertEquals(listOf(1), service.suggest("Bob met Carol."))

		stubEntries(listOf(bob, carol))
		entryChanged.emit(carol.id)
		advanceUntilIdle()

		assertEquals(listOf(1, 2), service.suggest("Bob met Carol.").sorted())
	}

	@Test
	fun `a rebuild that skipped an unreadable entry is kept until an entry changes`() = runTest(mainTestDispatcher) {
		val bob = person(1, "Bob")
		val carol = person(2, "Carol")
		stubEntries(listOf(bob, carol))
		every { encyclopedia.loadEntry(carol.toDef(projectDef)) } throws
			EntryLoadError(HPath("/carol.toml", "carol.toml", true), IOException("corrupt")) andThen
			EntryContainer(carol)
		val service = makeService()
		advanceUntilIdle()
		assertEquals(listOf(1), service.suggest("Bob met Carol."))

		assertEquals(listOf(1), service.suggest("Bob met Carol."))

		entryChanged.emit(carol.id)
		advanceUntilIdle()
		assertEquals(listOf(1, 2), service.suggest("Bob met Carol.").sorted())
	}

	@Test
	fun `an entry renamed during a rebuild is matched under its new name`() = runTest(mainTestDispatcher) {
		val bob = person(1, "Bob")
		val robert = person(1, "Robert")
		stubEntries(listOf(bob))
		every { encyclopedia.loadEntry(bob.toDef(projectDef)) } answers {
			coEvery { encyclopedia.readEntryDefs() } returns listOf(robert.toDef(projectDef))
			every { encyclopedia.loadEntry(robert.toDef(projectDef)) } returns EntryContainer(robert)
			entryChanged.tryEmit(robert.id)
			EntryContainer(bob)
		}
		val service = makeService()
		advanceUntilIdle()

		assertEquals(listOf(1), service.suggest("Robert arrived."))
	}

	@Test
	fun `computeAutoReferencesForScene excludes confirmed entries`() = runTest(mainTestDispatcher) {
		stubEntries(listOf(person(1, "Bob")))
		val service = makeService()

		val suggestions = service.computeAutoReferencesForScene(
			sceneId = 10,
			sceneText = "Bob walked away.",
			metadata = SceneMetadata(confirmedReferences = setOf(1)),
		)

		assertTrue(suggestions.isEmpty())
	}

	@Test
	fun `computeAutoReferencesForScene excludes dismissed entries`() = runTest(mainTestDispatcher) {
		stubEntries(listOf(person(1, "Bob")))
		val service = makeService()

		val suggestions = service.computeAutoReferencesForScene(
			sceneId = 10,
			sceneText = "Bob walked away.",
			metadata = SceneMetadata(dismissedReferences = setOf(1)),
		)

		assertTrue(suggestions.isEmpty())
	}

	@Test
	fun `computeAutoReferencesForScene attributes alias hits to the right entry`() = runTest(mainTestDispatcher) {
		stubEntries(listOf(person(1, "Robert", aliases = listOf("Bobby"))))
		val service = makeService()

		val suggestions = service.computeAutoReferencesForScene(
			sceneId = 10,
			sceneText = "Bobby was tired.",
			metadata = SceneMetadata(),
		)

		assertEquals(1, suggestions.size)
		assertEquals(1, suggestions[0].entryId)
		assertEquals("Bobby", suggestions[0].matchedAlias)
	}

	@Test
	fun `computeAutoReferencesForScene filters out non-enabled entry types`() = runTest(mainTestDispatcher) {
		stubEntries(
			listOf(
				person(1, "Bob"),
				place(2, "Mordor"),
			)
		)
		val service = makeService(
			ReferenceIndexConfig(
				enabledEntryTypes = setOf(EntryType.PERSON),
				enabledSourceTypes = setOf(ReferenceSourceType.Scene),
			)
		)

		val suggestions = service.computeAutoReferencesForScene(
			sceneId = 10,
			sceneText = "Bob entered Mordor.",
			metadata = SceneMetadata(),
		)

		assertEquals(1, suggestions.size)
		assertEquals(1, suggestions[0].entryId)
	}

	@Test
	fun `computeAutoReferencesForScene matches every entry type under the default config`() =
		runTest(mainTestDispatcher) {
			val entries = EntryType.entries.mapIndexed { index, type ->
				entryOfType(index + 1, "Entry${type.name}", type)
			}
			stubEntries(entries)
			val service = makeService()

			val suggestions = service.computeAutoReferencesForScene(
				sceneId = 10,
				sceneText = entries.joinToString(" ") { it.name },
				metadata = SceneMetadata(),
			)

			assertEquals(entries.map { it.id }.toSet(), suggestions.map { it.entryId }.toSet())
		}

	@Test
	fun `computeAutoReferencesForScene dedupes per entry on multiple hits`() = runTest(mainTestDispatcher) {
		stubEntries(listOf(person(1, "Bob")))
		val service = makeService()

		val suggestions = service.computeAutoReferencesForScene(
			sceneId = 10,
			sceneText = "Bob and Bob and Bob.",
			metadata = SceneMetadata(),
		)

		assertEquals(1, suggestions.size)
		assertEquals(1, suggestions[0].entryId)
	}

	@Test
	fun `computeAutoReferencesForScene returns empty list for empty text`() = runTest(mainTestDispatcher) {
		stubEntries(listOf(person(1, "Bob")))
		val service = makeService()

		val suggestions = service.computeAutoReferencesForScene(
			sceneId = 10,
			sceneText = "",
			metadata = SceneMetadata(),
		)

		assertTrue(suggestions.isEmpty())
	}

	@Test
	fun `computeAutoReferencesForScene returns empty list when no entries enabled`() =
		runTest(mainTestDispatcher) {
			stubEntries(emptyList())
			val service = makeService()

			val suggestions = service.computeAutoReferencesForScene(
				sceneId = 10,
				sceneText = "Bob walked away.",
				metadata = SceneMetadata(),
			)

			assertTrue(suggestions.isEmpty())
		}

	// findScenesMatchingEntry - the backfill scan

	@Test
	fun `findScenesMatchingEntry returns scenes whose text contains the entry name`() =
		runTest(mainTestDispatcher) {
			stubSceneTree(
				listOf(
					sceneItem(10) to SceneMetadata(),
					sceneItem(11) to SceneMetadata(),
				)
			)
			every { sceneEditor.getSceneFilePath(any<SceneItem>()) } returns HPath("", "", false)
			every { sceneEditor.loadSceneMarkdownRaw(any(), any()) } returns ""
			every { sceneEditor.loadSceneMarkdownRaw(match { it.id == 10 }, any()) } returns "Bob walked away."
			every { sceneEditor.loadSceneMarkdownRaw(match { it.id == 11 }, any()) } returns "Alice waved."
			stubEntries(emptyList())

			val matches = makeService().findScenesMatchingEntry(1, listOf("Bob"))

			assertEquals(listOf(10), matches)
		}

	@Test
	fun `findScenesMatchingEntry matches a plural of the entry name`() =
		runTest(mainTestDispatcher) {
			stubSceneTree(listOf(sceneItem(10) to SceneMetadata()))
			every { sceneEditor.getSceneFilePath(any<SceneItem>()) } returns HPath("", "", false)
			every { sceneEditor.loadSceneMarkdownRaw(any(), any()) } returns "The Tallows left."
			stubEntries(emptyList())

			val matches = makeService().findScenesMatchingEntry(1, listOf("Tallow"))

			assertEquals(listOf(10), matches)
		}

	@Test
	fun `findScenesMatchingEntry leaves text that another entry's longer name claims`() =
		runTest(mainTestDispatcher) {
			stubSceneTree(
				listOf(
					sceneItem(10) to SceneMetadata(),
					sceneItem(11) to SceneMetadata(),
				)
			)
			every { sceneEditor.getSceneFilePath(any<SceneItem>()) } returns HPath("", "", false)
			every { sceneEditor.loadSceneMarkdownRaw(any(), any()) } returns ""
			every { sceneEditor.loadSceneMarkdownRaw(match { it.id == 10 }, any()) } returns "Martha Tallow left."
			every { sceneEditor.loadSceneMarkdownRaw(match { it.id == 11 }, any()) } returns "Tallow left."
			stubEntries(listOf(person(2, "Martha Tallow")))

			val matches = makeService().findScenesMatchingEntry(1, listOf("Tallow"))

			assertEquals(listOf(11), matches)
		}

	@Test
	fun `findScenesMatchingEntry skips scenes that already confirm the entry`() =
		runTest(mainTestDispatcher) {
			// Sticky semantics: once confirmed, no need to re-add. Idempotent backfill.
			stubSceneTree(
				listOf(sceneItem(10) to SceneMetadata(confirmedReferences = setOf(1)))
			)
			every { sceneEditor.getSceneFilePath(any<SceneItem>()) } returns HPath("", "", false)
			every { sceneEditor.loadSceneMarkdownRaw(any(), any()) } returns ""
			every { sceneEditor.loadSceneMarkdownRaw(match { it.id == 10 }, any()) } returns "Bob walked away."
			stubEntries(emptyList())

			val matches = makeService().findScenesMatchingEntry(1, listOf("Bob"))

			assertTrue(matches.isEmpty())
		}

	@Test
	fun `findScenesMatchingEntry skips scenes that have dismissed the entry`() =
		runTest(mainTestDispatcher) {
			// Sticky-dismissed wins: backfill must never resurrect a user's dismissal.
			stubSceneTree(
				listOf(sceneItem(10) to SceneMetadata(dismissedReferences = setOf(1)))
			)
			every { sceneEditor.getSceneFilePath(any<SceneItem>()) } returns HPath("", "", false)
			every { sceneEditor.loadSceneMarkdownRaw(any(), any()) } returns ""
			every { sceneEditor.loadSceneMarkdownRaw(match { it.id == 10 }, any()) } returns "Bob walked away."
			stubEntries(emptyList())

			val matches = makeService().findScenesMatchingEntry(1, listOf("Bob"))

			assertTrue(matches.isEmpty())
		}

	@Test
	fun `findScenesMatchingEntry matches against any of the entry's aliases`() =
		runTest(mainTestDispatcher) {
			stubSceneTree(
				listOf(
					sceneItem(10) to SceneMetadata(),
					sceneItem(11) to SceneMetadata(),
				)
			)
			every { sceneEditor.getSceneFilePath(any<SceneItem>()) } returns HPath("", "", false)
			every { sceneEditor.loadSceneMarkdownRaw(any(), any()) } returns ""
			every {
				sceneEditor.loadSceneMarkdownRaw(
					match { it.id == 10 },
					any()
				)
			} returns "The man known as Bobby left."
			every { sceneEditor.loadSceneMarkdownRaw(match { it.id == 11 }, any()) } returns "Robert was unmoved."
			stubEntries(emptyList())

			val matches = makeService().findScenesMatchingEntry(1, listOf("Robert", "Bobby"))

			assertEquals(setOf(10, 11), matches.toSet())
		}

	@Test
	fun `findScenesMatchingEntry returns empty when names are blank`() =
		runTest(mainTestDispatcher) {
			// Defensive: an entry with no usable names produces no work, no scene reads.
			stubEntries(emptyList())
			val matches = makeService().findScenesMatchingEntry(1, listOf("", "  "))
			assertTrue(matches.isEmpty())
		}
}
