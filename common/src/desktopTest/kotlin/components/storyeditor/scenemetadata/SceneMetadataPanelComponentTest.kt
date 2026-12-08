package components.storyeditor.scenemetadata

import com.darkrockstudios.apps.hammer.common.components.storyeditor.sceneeditor.scenemetadata.SceneMetadataPanelComponent
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.UpdateSource
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaService
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EntryLoadError
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryContainer
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryContent
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryDef
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.references.ScrubInvalidReferencesUseCase
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneEditorService
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneMetadataUpdate
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.scenemetadata.SceneMetadata
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimelineService
import com.darkrockstudios.apps.hammer.common.dependencyinjection.APP_SCOPE
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.IOException
import kotlin.time.Duration.Companion.milliseconds
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.qualifier.named
import org.koin.dsl.module
import utils.ComponentTest
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class SceneMetadataPanelComponentTest : ComponentTest() {

	private lateinit var sceneEditor: SceneEditorService
	private lateinit var encyclopediaService: EncyclopediaService
	private lateinit var metadataUpdateFlow: MutableSharedFlow<SceneMetadataUpdate>
	private lateinit var entryListFlow: MutableSharedFlow<List<EntryDef>>

	private val sceneItem
		get() = SceneItem(
			projectDef = projectDef,
			type = SceneItem.Type.Scene,
			id = 1,
			name = "Scene 1",
			order = 0,
		)

	@BeforeEach
	override fun setup() {
		super.setup()

		sceneEditor = mockk(relaxed = true)
		metadataUpdateFlow = MutableSharedFlow(extraBufferCapacity = 8)
		every { sceneEditor.metadataUpdateFlow } returns metadataUpdateFlow
		every { sceneEditor.getSceneBuffer(any<SceneItem>()) } returns null
		every { sceneEditor.getSceneFilePathOrNull(any()) } returns null
		coEvery { sceneEditor.loadSceneMetadata(any()) } returns SceneMetadata()

		encyclopediaService = mockk(relaxed = true)
		entryListFlow = MutableSharedFlow()
		every { encyclopediaService.entryListFlow } returns entryListFlow
		coEvery { encyclopediaService.ensureEntriesLoaded() } returns emptyList()

		setupComponentKoin(module {
			single<CoroutineScope>(named(APP_SCOPE)) { scope }
			scope<ProjectDefScope> {
				scoped { sceneEditor }
				scoped { encyclopediaService }
				scoped { ScrubInvalidReferencesUseCase(mockk(relaxed = true)) }
				scoped<TimelineService> { mockk { every { placementsFlow(any(), any()) } returns emptyFlow() } }
			}
		})
	}

	private fun newComponent() = SceneMetadataPanelComponent(
		componentContext = context,
		originalSceneItem = sceneItem,
		showEntry = { },
		onShowGlobalSearchForTag = { },
		onShowTimelineEvent = { },
	)

	private fun entry(id: Int, name: String) = EntryContent(
		id = id,
		name = name,
		type = EntryType.PERSON,
		text = "",
		tags = emptySet(),
	)

	@Test
	fun `An unreadable entry is skipped and the rest stay searchable`() = runTest(mainTestDispatcher) {
		val readable = entry(1, "Alice")
		val unreadable = entry(2, "Bob")
		every { encyclopediaService.loadEntry(readable.toDef(projectDef)) } returns EntryContainer(readable)
		every { encyclopediaService.loadEntry(unreadable.toDef(projectDef)) } throws
			EntryLoadError(HPath("/projects/Test/bob.toml", "bob.toml", true), IOException("missing"))

		val component = newComponent()
		context.resume()
		advanceUntilIdle()

		entryListFlow.emit(listOf(readable.toDef(projectDef), unreadable.toDef(projectDef)))
		advanceUntilIdle()

		val suggestions = component.searchEntriesForAdd("alice", EntryType.entries.toSet(), 10)
		assertEquals(listOf(readable.toDef(projectDef)), suggestions.map { it.entryDef })
		assertEquals(emptyList(), component.searchEntriesForAdd("bob", EntryType.entries.toSet(), 10))

		// The collector is still alive: a later list is picked up.
		val later = entry(3, "Carol")
		every { encyclopediaService.loadEntry(later.toDef(projectDef)) } returns EntryContainer(later)
		entryListFlow.emit(listOf(later.toDef(projectDef)))
		advanceUntilIdle()

		val laterSuggestions = component.searchEntriesForAdd("carol", EntryType.entries.toSet(), 10)
		assertEquals(listOf(later.toDef(projectDef)), laterSuggestions.map { it.entryDef })
	}

	@Test
	fun `A changed scene item updates the title`() = runTest(mainTestDispatcher) {
		val component = newComponent()
		context.resume()
		advanceUntilIdle()

		component.onSceneItemChanged(sceneItem.copy(name = "Renamed By Sync"))
		advanceUntilIdle()

		assertEquals("Renamed By Sync", component.state.value.sceneItem.name)
	}

	@Test
	fun `A synced metadata write replaces the outline and notes`() = runTest(mainTestDispatcher) {
		coEvery { sceneEditor.loadSceneMetadata(any()) } returns
			SceneMetadata(outline = "old outline", notes = "old notes")
		val component = newComponent()
		context.resume()
		advanceUntilIdle()

		metadataUpdateFlow.emit(
			SceneMetadataUpdate(
				sceneItem.id,
				SceneMetadata(outline = "server outline", notes = "server notes"),
				UpdateSource.Sync,
			)
		)
		advanceUntilIdle()

		assertEquals("server outline", component.state.value.metadata.outline)
		assertEquals("server notes", component.state.value.metadata.notes)
		// Storage already holds the synced metadata, so the panel must not write it back.
		coVerify(exactly = 0) { sceneEditor.storeMetadata(any(), any(), any()) }
	}

	@Test
	fun `A synced metadata write keeps an unsaved outline edit`() = runTest(mainTestDispatcher) {
		// The debounced store never completes, so the local edit stays unsaved.
		coEvery { sceneEditor.storeMetadata(any(), any()) } coAnswers { awaitCancellation() }
		val component = newComponent()
		context.resume()
		advanceUntilIdle()

		component.updateOutline("my unsaved outline")
		metadataUpdateFlow.emit(
			SceneMetadataUpdate(
				sceneItem.id,
				SceneMetadata(outline = "server outline", tags = setOf("synced")),
				UpdateSource.Sync,
			)
		)
		advanceUntilIdle()

		assertEquals("my unsaved outline", component.state.value.metadata.outline)
		assertEquals(setOf("synced"), component.state.value.metadata.tags)
	}

	@Test
	fun `A failed store does not stop later stores`() = runTest(mainTestDispatcher) {
		coEvery { sceneEditor.storeMetadata(any(), any()) } throws IOException("volume gone")
		val component = newComponent()
		context.resume()
		advanceUntilIdle()

		component.updateOutline("first")
		advanceUntilIdle()

		coEvery { sceneEditor.storeMetadata(any(), any()) } returns Unit
		component.updateOutline("second")
		advanceUntilIdle()

		coVerify { sceneEditor.storeMetadata(match { it.outline == "second" }, sceneItem.id) }
	}

	@Test
	fun `Destroy flushes pending metadata edits`() = runTest(mainTestDispatcher) {
		val component = newComponent()
		context.resume()
		advanceUntilIdle()

		component.updateOutline("Final outline edit")
		context.destroy()
		advanceUntilIdle()

		coVerify {
			sceneEditor.storeMetadata(
				match { it.outline == "Final outline edit" },
				sceneItem.id,
			)
		}
	}

	@Test
	fun `Destroy without metadata edits does not write the scene`() = runTest(mainTestDispatcher) {
		newComponent()
		context.resume()
		advanceUntilIdle()

		context.destroy()
		advanceUntilIdle()

		// A write marks the scene for sync and restamps it, so an untouched scene would re-sync.
		coVerify(exactly = 0) { sceneEditor.storeMetadata(any(), any()) }
	}

	@Test
	fun `Destroy after a stored edit does not write the scene again`() = runTest(mainTestDispatcher) {
		val component = newComponent()
		context.resume()
		advanceUntilIdle()

		component.updateOutline("Stored edit")
		advanceUntilIdle()
		context.destroy()
		advanceUntilIdle()

		coVerify(exactly = 1) { sceneEditor.storeMetadata(any(), sceneItem.id) }
	}

	@Test
	fun `An edit made while a store is writing is still flushed on destroy`() = runTest(mainTestDispatcher) {
		lateinit var component: SceneMetadataPanelComponent
		coEvery { sceneEditor.storeMetadata(match { it.outline == "first" }, any()) } coAnswers {
			component.updateOutline("second")
		}
		component = newComponent()
		context.resume()
		advanceUntilIdle()

		component.updateOutline("first")
		advanceTimeBy(SceneMetadataPanelComponent.STORE_COOL_DOWN + 1.milliseconds)
		runCurrent()
		context.destroy()
		advanceUntilIdle()

		coVerify { sceneEditor.storeMetadata(match { it.outline == "second" }, sceneItem.id) }
	}

	@Test
	fun `Destroy flushes a notes edit`() = destroyFlushes(
		edit = { it.updateNotes("Final notes") },
		matches = { it.notes == "Final notes" },
	)

	@Test
	fun `Destroy flushes a draft name edit`() = destroyFlushes(
		edit = { it.updateDraftName("Final draft") },
		matches = { it.currentDraftName == "Final draft" },
	)

	@Test
	fun `Destroy flushes a tag edit`() = destroyFlushes(
		edit = { it.addTags("alpha") },
		matches = { "alpha" in it.tags },
	)

	private fun destroyFlushes(
		edit: (SceneMetadataPanelComponent) -> Unit,
		matches: (SceneMetadata) -> Boolean,
	) = runTest(mainTestDispatcher) {
		val component = newComponent()
		context.resume()
		advanceUntilIdle()

		edit(component)
		context.destroy()
		advanceUntilIdle()

		coVerify { sceneEditor.storeMetadata(match { matches(it) }, sceneItem.id) }
	}

	@Test
	fun `Destroy flush IO failure does not propagate`() = runTest(mainTestDispatcher) {
		coEvery { sceneEditor.storeMetadata(any(), any()) } throws IOException("volume gone")

		val component = newComponent()
		context.resume()
		advanceUntilIdle()

		component.updateOutline("Final outline edit")
		context.destroy()
		advanceUntilIdle()

		coVerify {
			sceneEditor.storeMetadata(any(), sceneItem.id)
		}
	}

	@Test
	fun `Destroy before the metadata load completes does not overwrite stored metadata`() =
		runTest(mainTestDispatcher) {
			coEvery { sceneEditor.loadSceneMetadata(any()) } coAnswers { awaitCancellation() }

			val component = newComponent()
			context.resume()
			advanceUntilIdle()

			context.destroy()
			advanceUntilIdle()

			// State still holds the default empty SceneMetadata; flushing it would wipe the
			// scene's real outline/notes/references on disk.
			coVerify(exactly = 0) {
				sceneEditor.storeMetadata(any(), any())
			}
		}

	@Test
	fun `Destroy after the project scope closed does not crash and still flushes metadata`() =
		runTest(mainTestDispatcher) {
			val component = newComponent()
			context.resume()
			advanceUntilIdle()

			component.updateOutline("Final outline edit")

			// Project close order on desktop: the Koin scope closes first, then Compose
			// disposal destroys the components.
			component.projectScope.scope.close()
			context.destroy()
			advanceUntilIdle()

			coVerify {
				sceneEditor.storeMetadata(
					match { it.outline == "Final outline edit" },
					sceneItem.id,
				)
			}
		}

	@Test
	fun `External outline and notes are taken when there is no local edit`() = runTest(mainTestDispatcher) {
		coEvery { sceneEditor.loadSceneMetadata(any()) } returns SceneMetadata(outline = "Old outline", notes = "Old notes")
		val component = newComponent()
		context.resume()
		advanceUntilIdle()

		metadataUpdateFlow.emit(
			SceneMetadataUpdate(sceneItem.id, SceneMetadata(outline = "New outline", notes = "New notes"), UpdateSource.Editor)
		)
		advanceUntilIdle()

		assertEquals("New outline", component.state.value.metadata.outline)
		assertEquals("New notes", component.state.value.metadata.notes)
	}

	@Test
	fun `A pending local edit is kept over an external write`() = runTest(mainTestDispatcher) {
		coEvery { sceneEditor.loadSceneMetadata(any()) } returns SceneMetadata(outline = "Old outline", notes = "Old notes")
		val component = newComponent()
		context.resume()
		advanceUntilIdle()

		component.updateOutline("My outline")
		metadataUpdateFlow.emit(
			SceneMetadataUpdate(sceneItem.id, SceneMetadata(outline = "New outline", notes = "New notes"), UpdateSource.Editor)
		)
		runCurrent()

		assertEquals("My outline", component.state.value.metadata.outline)
		assertEquals("New notes", component.state.value.metadata.notes)

		advanceUntilIdle()
		coVerify {
			sceneEditor.storeMetadata(match { it.outline == "My outline" && it.notes == "New notes" }, sceneItem.id)
		}
	}
}
