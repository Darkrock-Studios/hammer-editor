package components.storyeditor.sceneeditor

import com.arkivanov.essenty.lifecycle.create
import com.darkrockstudios.apps.hammer.common.components.actions.ActionRegistry
import com.darkrockstudios.apps.hammer.common.components.actions.ChordKey
import com.darkrockstudios.apps.hammer.common.components.actions.HammerActions
import com.darkrockstudios.apps.hammer.common.components.actions.KeyChord
import com.darkrockstudios.apps.hammer.common.components.images.ImagePickRequests
import com.darkrockstudios.apps.hammer.common.components.images.ImagePickTarget
import com.darkrockstudios.apps.hammer.common.components.images.PendingImageInsert
import com.darkrockstudios.apps.hammer.common.components.images.TextCaret
import com.darkrockstudios.apps.hammer.common.components.storyeditor.sceneeditor.SceneEditorComponent
import com.darkrockstudios.apps.hammer.common.components.storyeditor.sceneeditor.increaseEditorTextSize
import com.darkrockstudios.apps.hammer.common.data.*
import com.darkrockstudios.apps.hammer.common.data.drafts.DraftDef
import com.darkrockstudios.apps.hammer.common.data.drafts.SceneDraftRepository
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaService
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettings
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.globalsettings.SpellCheckerSettings
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.ImagesService
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.image.ImageDef
import com.darkrockstudios.apps.hammer.common.data.references.AutoConfirmReferencesUseCase
import com.darkrockstudios.apps.hammer.common.data.references.ScrubInvalidReferencesUseCase
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneEditorService
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimelineService
import com.darkrockstudios.apps.hammer.common.data.tree.ImmutableTree
import com.darkrockstudios.apps.hammer.common.data.tree.TreeValue
import com.darkrockstudios.apps.hammer.common.dependencyinjection.APP_SCOPE
import com.darkrockstudios.apps.hammer.common.spellcheck.ProjectDictionaryUseCase
import com.darkrockstudios.apps.hammer.common.spellcheck.ProjectSpellCheckService
import com.darkrockstudios.libs.platformspellchecker.PlatformSpellChecker
import io.mockk.*
import io.mockk.coEvery
import kotlin.test.assertNull
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.qualifier.named
import org.koin.dsl.bind
import org.koin.dsl.module
import utils.ComponentTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import utils.TestComponentContext

@OptIn(ExperimentalCoroutinesApi::class)
// Most tests drive lifecycle by calling onCreate()/onStart()/onStop() directly rather than
// context.resume(), which keeps the eagerly-constructed child SceneMetadataPanelComponent dormant.
// The action tests start the context, since actions follow the real lifecycle, so the child's
// dependencies are registered too.
class SceneEditorComponentTest : ComponentTest() {

	private val sceneItem = SceneItem(projectDef, SceneItem.Type.Scene, id = 7, name = "Chapter One", order = 0)

	private lateinit var settingsStore: GlobalSettingsStore
	private lateinit var sceneEditor: SceneEditorService
	private lateinit var draftsRepository: SceneDraftRepository
	private lateinit var autoConfirm: AutoConfirmReferencesUseCase
	private lateinit var spellCheck: ProjectSpellCheckService
	private lateinit var projectDictionary: ProjectDictionaryUseCase

	private lateinit var settingsUpdates: MutableSharedFlow<GlobalSettings>
	private lateinit var dictionaryFlow: MutableSharedFlow<PlatformSpellChecker?>
	private val bufferCallback = slot<suspend (SceneBuffer) -> Unit>()
	private val sceneTreeCallback = slot<(SceneSummary) -> Unit>()
	private val settingsAction = slot<(GlobalSettings) -> GlobalSettings>()

	private val pickRequests = ImagePickRequests()
	private val cat = ImageDef(id = 3, name = "Cat", fileExtension = "png")
	private val caret = TextCaret(line = 2, char = 5)

	private var globalSettings = settings()

	private var closeCount = 0
	private var focusShownFor: SceneItem? = null
	private var readerShownFor: SceneItem? = null
	private var draftsShownFor: SceneItem? = null
	private val registry = ActionRegistry()

	private fun settings(
		spellCheckEnabled: Boolean = true,
		metadataVisible: Boolean = true,
		fontSize: Float = GlobalSettings.DEFAULT_FONT_SIZE,
	) = GlobalSettings(
		projectsDirectory = "",
		editorFontSize = fontSize,
		metadataPanelVisible = metadataVisible,
		spellCheckSettings = SpellCheckerSettings(enabled = spellCheckEnabled, locale = mockk()),
	)

	@BeforeEach
	override fun setup() {
		super.setup()

		settingsStore = mockk(relaxed = true)
		sceneEditor = mockk(relaxed = true)
		every { sceneEditor.getCurrentSceneContentOrNull(any()) } returns "scene text"
		draftsRepository = mockk(relaxed = true)
		autoConfirm = mockk(relaxed = true)
		spellCheck = mockk(relaxed = true)

		settingsUpdates = MutableSharedFlow(extraBufferCapacity = 4)
		dictionaryFlow = MutableSharedFlow(extraBufferCapacity = 1)
		globalSettings = settings()

		every { settingsStore.globalSettings } answers { globalSettings }
		every { settingsStore.globalSettingsUpdates } returns settingsUpdates
		coEvery { settingsStore.updateSettings(capture(settingsAction)) } returns Unit
		every { spellCheck.dictionaryFlow } returns dictionaryFlow
		every {
			sceneEditor.subscribeToBufferUpdates(
				any(),
				any(),
				capture(bufferCallback)
			)
		} returns mockk(relaxed = true)
		every { sceneEditor.subscribeToSceneUpdates(any(), capture(sceneTreeCallback)) } returns mockk(relaxed = true)

		projectDictionary = mockk(relaxed = true)

		setupComponentKoin(module {
			single<GlobalSettingsStore> { settingsStore }
			single<ProjectSpellCheckService> { spellCheck }
			single { projectDictionary }
			single { pickRequests }
			single<ImagesService> { mockk(relaxed = true) { coEvery { findImage(cat.id) } returns cat } }
			single { sceneEditor } bind SceneEditorService::class
			single { draftsRepository } bind SceneDraftRepository::class
			single { autoConfirm } bind AutoConfirmReferencesUseCase::class
			single<ScrubInvalidReferencesUseCase> { mockk(relaxed = true) }
			single<CoroutineScope>(named(APP_SCOPE)) { scope }
			single<EncyclopediaService> { mockk(relaxed = true) { every { entryListFlow } returns MutableSharedFlow() } }
			single<TimelineService> { mockk { every { placementsFlow(any(), any()) } returns emptyFlow() } }
		})

		closeCount = 0
		focusShownFor = null
		readerShownFor = null
		draftsShownFor = null
	}

	private fun newComponent(ctx: TestComponentContext = context) = SceneEditorComponent(
		componentContext = ctx,
		originalSceneItem = sceneItem,
		actions = registry,
		closeSceneEditor = { closeCount++ },
		showDraftsList = { draftsShownFor = it },
		showFocusMode = { focusShownFor = it },
		showReader = { readerShownFor = it },
		showEntry = {},
		showGlobalSearchForTag = {},
		showTimelineEvent = {},
	)

	private fun buffer(source: UpdateSource) =
		SceneBuffer(content = SceneContent(scene = sceneItem, markdown = "text"), dirty = false, source = source)

	// A minimal tree (root -> the scene) so onSceneTreeUpdate's findBy can locate id 7.
	private fun treeOf(scene: SceneItem): ImmutableTree<SceneItem> {
		val node = TreeValue(value = scene, index = 1, parent = 0, children = persistentListOf(), depth = 1, totalChildren = 0)
		val root = TreeValue(
			value = SceneItem(projectDef, SceneItem.Type.Root, id = 0, name = "root", order = 0),
			index = 0, parent = -1, children = persistentListOf(node), depth = 0, totalChildren = 1,
		)
		return ImmutableTree(root = root, totalChildren = 1)
	}

	// --- initial state -------------------------------------------------------

	@Test
	fun `initial state reflects the spell-check and metadata settings`() = runTest(mainTestDispatcher) {
		globalSettings = settings(spellCheckEnabled = false, metadataVisible = false)

		val comp = newComponent()

		assertFalse(comp.state.value.spellCheckingEnabled)
		assertFalse(comp.state.value.metadataPanelVisible)
	}

	@Test
	fun `the project language counts as loaded only once read, even when it is none`() = runTest(mainTestDispatcher) {
		val language = MutableSharedFlow<String?>()
		every { spellCheck.projectLanguage } returns language
		val comp = newComponent()
		comp.onCreate()
		advanceUntilIdle()

		assertFalse(comp.state.value.languageLoaded)

		language.emit(null)
		advanceUntilIdle()
		assertTrue(comp.state.value.languageLoaded)

		language.emit("fr")
		advanceUntilIdle()
		assertEquals("fr", comp.state.value.language)
	}

	@Test
	fun `addWordToDictionary delegates to the project dictionary`() = runTest(mainTestDispatcher) {
		val comp = newComponent()
		comp.onCreate()

		comp.addWordToDictionary("Kvothe")
		advanceUntilIdle()

		coVerify(exactly = 1) { projectDictionary.addWord("Kvothe") }
	}

	// --- scene name ----------------------------------------------------------

	@Test
	fun `name edit flags toggle`() = runTest(mainTestDispatcher) {
		val comp = newComponent()

		comp.beginSceneNameEdit()
		assertTrue(comp.state.value.isEditingName)

		comp.endSceneNameEdit()
		assertFalse(comp.state.value.isEditingName)
	}

	@Test
	fun `changeSceneName with a valid name renames the scene and updates the item`() =
		runTest(mainTestDispatcher) {
			val comp = newComponent()
			comp.beginSceneNameEdit()

			comp.changeSceneName("Chapter Two")

			coVerify { sceneEditor.renameScene(sceneItem, "Chapter Two") }
			assertEquals("Chapter Two", comp.state.value.sceneItem.name)
			assertFalse(comp.state.value.isEditingName)
		}

	@Test
	fun `changeSceneName with an invalid name does not rename and stays in edit mode`() =
		runTest(mainTestDispatcher) {
			val comp = newComponent()
			comp.beginSceneNameEdit()

			comp.changeSceneName("")

			coVerify(exactly = 0) { sceneEditor.renameScene(any(), any()) }
			assertTrue(comp.state.value.isEditingName)
			assertEquals("Chapter One", comp.state.value.sceneItem.name)
		}

	// --- delete / archive / discard -----------------------------------------

	@Test
	fun `delete flags toggle`() = runTest(mainTestDispatcher) {
		val comp = newComponent()

		comp.beginDelete()
		assertTrue(comp.state.value.confirmDelete)

		comp.endDelete()
		assertFalse(comp.state.value.confirmDelete)
	}

	@Test
	fun `doDelete deletes the scene, clears the prompt, and closes the editor`() =
		runTest(mainTestDispatcher) {
			val comp = newComponent()
			comp.beginDelete()

			comp.doDelete()
			advanceUntilIdle()

			coVerify { sceneEditor.deleteScene(sceneItem) }
			assertFalse(comp.state.value.confirmDelete)
			assertEquals(1, closeCount)
		}

	@Test
	fun `archive flags toggle`() = runTest(mainTestDispatcher) {
		val comp = newComponent()

		comp.beginArchive()
		assertTrue(comp.state.value.confirmArchive)

		comp.endArchive()
		assertFalse(comp.state.value.confirmArchive)
	}

	@Test
	fun `doArchive archives the scene, clears the prompt, and closes the editor`() =
		runTest(mainTestDispatcher) {
			val comp = newComponent()
			comp.beginArchive()

			comp.doArchive()
			advanceUntilIdle()

			coVerify { sceneEditor.archiveScene(sceneItem) }
			assertFalse(comp.state.value.confirmArchive)
			assertEquals(1, closeCount)
		}

	@Test
	fun `discard flags toggle`() = runTest(mainTestDispatcher) {
		val comp = newComponent()

		comp.beginDiscard()
		assertTrue(comp.state.value.confirmDiscard)

		comp.endDiscard()
		assertFalse(comp.state.value.confirmDiscard)
	}

	@Test
	fun `doDiscard discards the buffer, clears the prompt, and forces a refresh`() =
		runTest(mainTestDispatcher) {
			val comp = newComponent()
			comp.beginDiscard()

			comp.doDiscard()

			verify { sceneEditor.discardSceneBuffer(sceneItem) }
			assertFalse(comp.state.value.confirmDiscard)
			assertTrue(comp.lastForceUpdate.value > 0)
		}

	// --- drafts --------------------------------------------------------------

	@Test
	fun `save-draft flags toggle`() = runTest(mainTestDispatcher) {
		val comp = newComponent()

		comp.beginSaveDraft()
		assertTrue(comp.state.value.isSavingDraft)

		comp.endSaveDraft()
		assertFalse(comp.state.value.isSavingDraft)
	}

	@Test
	fun `saveDraft saves under the draft name and renames the metadata to the new name`() =
		runTest(mainTestDispatcher) {
			coEvery { draftsRepository.saveDraft(sceneItem, "draft one", "scene text") } returns
				DraftDef(id = 1, sceneId = 7, draftTimestamp = Instant.fromEpochSeconds(5), draftName = "draft one")
			val comp = newComponent()

			// Distinct names so we can tell draftName (used for the save) from newDraftName
			// (pushed into the metadata child).
			val result = comp.saveDraft(draftName = "draft one", newDraftName = "renamed draft")

			assertTrue(result)
			coVerify { draftsRepository.saveDraft(sceneItem, "draft one", "scene text") }
			assertEquals("renamed draft", comp.sceneMetadataComponent.state.value.metadata.currentDraftName)
		}

	@Test
	fun `saveDraft with a valid name but a failed save returns false`() = runTest(mainTestDispatcher) {
		coEvery { draftsRepository.saveDraft(sceneItem, "draft one", "scene text") } returns null
		val comp = newComponent()

		val result = comp.saveDraft("draft one", "draft one")

		assertFalse(result)
	}

	@Test
	fun `saveDraft with an invalid name returns false without saving`() = runTest(mainTestDispatcher) {
		val comp = newComponent()

		val result = comp.saveDraft("bad~name", "bad~name")

		assertFalse(result)
		coVerify(exactly = 0) { draftsRepository.saveDraft(any(), any(), any()) }
	}

	// --- content -------------------------------------------------------------

	@Test
	fun `onContentChanged forwards the content to the editor as an Editor update`() =
		runTest(mainTestDispatcher) {
			val comp = newComponent()
			val rich = mockk<PlatformRichText>()
			val content = slot<SceneContent>()

			comp.onContentChanged(rich)

			// SceneContent.equals ignores the scene field, so capture and assert it explicitly.
			verify { sceneEditor.onContentChanged(capture(content), UpdateSource.Editor) }
			assertEquals(sceneItem, content.captured.scene)
			assertEquals(rich, content.captured.platformRepresentation)
		}

	@Test
	fun `storeSceneContent auto-confirms references before flushing the buffer`() =
		runTest(mainTestDispatcher) {
			coEvery { sceneEditor.storeSceneBuffer(sceneItem) } returns true
			val comp = newComponent()

			val result = comp.storeSceneContent()

			assertTrue(result)
			// Ordering is load-bearing: the metadata write must piggyback the buffer save's dirty-mark.
			coVerifyOrder {
				autoConfirm(sceneItem)
				sceneEditor.storeSceneBuffer(sceneItem)
			}
		}

	// --- metadata + text size (settings writes) ------------------------------

	@Test
	fun `toggleMetadataModal flips the modal flag`() = runTest(mainTestDispatcher) {
		val comp = newComponent()
		assertFalse(comp.state.value.showMetadataModal)

		comp.toggleMetadataModal()
		assertTrue(comp.state.value.showMetadataModal)

		comp.toggleMetadataModal()
		assertFalse(comp.state.value.showMetadataModal)
	}

	@Test
	fun `toggleMetadataPanelVisible flips the persisted setting`() = runTest(mainTestDispatcher) {
		val comp = newComponent()

		comp.toggleMetadataPanelVisible()
		advanceUntilIdle()

		// metadataPanelVisible starts true; the persisted action flips it.
		assertFalse(settingsAction.captured(globalSettings).metadataPanelVisible)
	}

	@Test
	fun `resetTextSize persists the default font size`() = runTest(mainTestDispatcher) {
		val comp = newComponent()

		comp.resetTextSize()
		advanceUntilIdle()

		assertEquals(GlobalSettings.DEFAULT_FONT_SIZE, settingsAction.captured(globalSettings).editorFontSize)
	}

	@Test
	fun `increaseTextSize persists a larger font size`() = runTest(mainTestDispatcher) {
		val comp = newComponent()

		comp.increaseTextSize()
		advanceUntilIdle()

		val expected = increaseEditorTextSize(GlobalSettings.DEFAULT_FONT_SIZE)
		assertEquals(expected, settingsAction.captured(globalSettings).editorFontSize)
		assertTrue(expected > GlobalSettings.DEFAULT_FONT_SIZE)
	}

	// --- editor width (settings writes) --------------------------------------

	@Test
	fun `initial state seeds editorMaxWidth from settings`() = runTest(mainTestDispatcher) {
		globalSettings = settings().copy(editorMaxWidth = 900f)

		val comp = newComponent()

		assertEquals(900f, comp.state.value.editorMaxWidth)
	}

	@Test
	fun `setEditorMaxWidth persists the width`() = runTest(mainTestDispatcher) {
		val comp = newComponent()

		comp.setEditorMaxWidth(900f)
		advanceUntilIdle()

		assertEquals(900f, settingsAction.captured(globalSettings).editorMaxWidth)
	}

	@Test
	fun `setEditorMaxWidth clamps out-of-range widths`() = runTest(mainTestDispatcher) {
		val comp = newComponent()

		comp.setEditorMaxWidth(5000f)
		advanceUntilIdle()
		assertEquals(GlobalSettings.MAX_EDITOR_WIDTH, settingsAction.captured(globalSettings).editorMaxWidth)

		comp.setEditorMaxWidth(100f)
		advanceUntilIdle()
		assertEquals(GlobalSettings.MIN_EDITOR_WIDTH, settingsAction.captured(globalSettings).editorMaxWidth)
	}

	@Test
	fun `resetEditorMaxWidth persists the default width`() = runTest(mainTestDispatcher) {
		val comp = newComponent()

		comp.resetEditorMaxWidth()
		advanceUntilIdle()

		assertEquals(GlobalSettings.DEFAULT_EDITOR_WIDTH, settingsAction.captured(globalSettings).editorMaxWidth)
	}

	// --- forwarding ----------------------------------------------------------

	@Test
	fun `enterFocusMode forwards the scene to the parent`() = runTest(mainTestDispatcher) {
		val comp = newComponent()

		comp.enterFocusMode()
		assertEquals(sceneItem, focusShownFor)
	}

	@Test
	fun `readScene forwards the scene to the parent`() = runTest(mainTestDispatcher) {
		val comp = newComponent()

		comp.readScene()
		assertEquals(sceneItem, readerShownFor)
	}

	@Test
	fun `closeEditor invokes the parent callback`() = runTest(mainTestDispatcher) {
		val comp = newComponent()

		comp.closeEditor()

		assertEquals(1, closeCount)
	}

	// --- buffer + lifecycle --------------------------------------------------

	@Test
	fun `loadSceneContent loads the buffer and clears the loading flag`() = runTest(mainTestDispatcher) {
		val loaded = buffer(UpdateSource.Repository)
		coEvery { sceneEditor.loadSceneBufferAsync(sceneItem) } returns loaded
		val comp = newComponent()

		comp.loadSceneContent()
		advanceUntilIdle()

		assertEquals(loaded, comp.state.value.sceneBuffer)
		assertFalse(comp.state.value.isLoading)
	}

	@Test
	fun `a non-editor buffer update stores the buffer and forces a refresh`() = runTest(mainTestDispatcher) {
		coEvery { sceneEditor.loadSceneBufferAsync(sceneItem) } returns buffer(UpdateSource.Repository)
		val comp = newComponent()
		comp.onCreate()
		advanceUntilIdle()

		val update = buffer(UpdateSource.Sync)
		bufferCallback.captured.invoke(update)
		advanceUntilIdle()

		assertEquals(update, comp.state.value.sceneBuffer)
		assertTrue(comp.lastForceUpdate.value > 0)
	}

	@Test
	fun `an editor buffer update stores the buffer without forcing a refresh`() = runTest(mainTestDispatcher) {
		coEvery { sceneEditor.loadSceneBufferAsync(sceneItem) } returns buffer(UpdateSource.Repository)
		val comp = newComponent()
		comp.onCreate()
		advanceUntilIdle()

		val update = buffer(UpdateSource.Editor)
		bufferCallback.captured.invoke(update)
		advanceUntilIdle()

		assertEquals(update, comp.state.value.sceneBuffer)
		assertEquals(0, comp.lastForceUpdate.value)
	}

	@Test
	fun `an external scene rename from the tree updates the scene item`() = runTest(mainTestDispatcher) {
		coEvery { sceneEditor.loadSceneBufferAsync(sceneItem) } returns buffer(UpdateSource.Repository)
		val comp = newComponent()
		comp.onCreate()
		advanceUntilIdle()

		val renamed = sceneItem.copy(name = "Renamed Externally")
		sceneTreeCallback.captured.invoke(SceneSummary(treeOf(renamed), persistentSetOf()))

		assertEquals("Renamed Externally", comp.state.value.sceneItem.name)
		assertEquals("Renamed Externally", comp.sceneMetadataComponent.state.value.sceneItem.name)
	}

	@Test
	fun `settings updates flip spell-check, metadata, and font size in state`() = runTest(mainTestDispatcher) {
		val comp = newComponent()
		comp.onCreate()
		advanceUntilIdle()

		settingsUpdates.emit(settings(spellCheckEnabled = false, metadataVisible = false, fontSize = 22f))
		advanceUntilIdle()

		assertFalse(comp.state.value.spellCheckingEnabled)
		assertFalse(comp.state.value.metadataPanelVisible)
		assertEquals(22f, comp.state.value.textSize)
	}

	@Test
	fun `menu items appear on start and clear on stop`() = runTest(mainTestDispatcher) {
		val comp = newComponent()

		comp.onStart()
		assertTrue(comp.state.value.menuItems.isNotEmpty())

		comp.onStop()
		assertTrue(comp.state.value.menuItems.isEmpty())
	}

	// --- actions -------------------------------------------------------------

	private fun startedComponent() = newComponent().also { context.start() }

	@Test
	fun `Mod+W closes the scene editor`() = runTest(mainTestDispatcher) {
		startedComponent()

		val handled = registry.dispatch(KeyChord.mod(ChordKey.W))

		assertTrue(handled)
		assertEquals(1, closeCount)
	}

	@Test
	fun `Mod+Shift+Enter enters focus mode for this scene`() = runTest(mainTestDispatcher) {
		startedComponent()

		registry.dispatch(KeyChord.mod(ChordKey.Enter, shift = true))

		assertEquals(sceneItem, focusShownFor)
	}

	@Test
	fun `Mod+Shift+R reads this scene`() = runTest(mainTestDispatcher) {
		startedComponent()

		registry.dispatch(KeyChord.mod(ChordKey.R, shift = true))

		assertEquals(sceneItem, readerShownFor)
	}

	@Test
	fun `Mod+Shift+D begins saving a draft`() = runTest(mainTestDispatcher) {
		val comp = startedComponent()

		registry.dispatch(KeyChord.mod(ChordKey.D, shift = true))

		assertTrue(comp.state.value.isSavingDraft)
	}

	@Test
	fun `Mod+Shift+H shows this scene's drafts`() = runTest(mainTestDispatcher) {
		startedComponent()

		registry.dispatch(KeyChord.mod(ChordKey.H, shift = true))

		assertEquals(sceneItem, draftsShownFor)
	}

	@Test
	fun `Mod+Shift+M toggles the scene info modal on a narrow layout`() = runTest(mainTestDispatcher) {
		val comp = startedComponent()
		comp.setLayoutMode(false)

		registry.dispatch(KeyChord.mod(ChordKey.M, shift = true))
		val afterFirst = comp.state.value.showMetadataModal
		registry.dispatch(KeyChord.mod(ChordKey.M, shift = true))

		assertTrue(afterFirst)
		assertFalse(comp.state.value.showMetadataModal)
	}

	@Test
	fun `item actions are live only while started`() = runTest(mainTestDispatcher) {
		newComponent()
		context.lifecycle.create()
		val beforeStart = registry.isLive(HammerActions.ItemClose.id)

		context.start()
		val whileStarted = registry.isLive(HammerActions.ItemClose.id)
		context.stop()

		assertFalse(beforeStart)
		assertTrue(whileStarted)
		assertFalse(registry.isLive(HammerActions.ItemClose.id))
		assertFalse(registry.dispatch(KeyChord.mod(ChordKey.W)))
		assertEquals(0, closeCount)
	}

	@Test
	fun `menu items carry their action ids`() = runTest(mainTestDispatcher) {
		val comp = newComponent()

		comp.onStart()

		val actionIds = comp.state.value.menuItems.associate { it.id to it.actionId }
		assertEquals(HammerActions.ItemClose.id, actionIds["scene-editor-close"])
		assertEquals(HammerActions.EditSave.id, actionIds["scene-editor-save"])
		assertEquals(HammerActions.StoryViewDrafts.id, actionIds[SceneEditorComponent.VIEW_DRAFTS_MENU_ITEM_ID])
		assertEquals(HammerActions.StoryNewDraft.id, actionIds["scene-editor-save-draft"])
		assertEquals(HammerActions.StoryToggleSceneInfo.id, actionIds["scene-editor-toggle-metadata"])
		assertEquals(HammerActions.StoryFocusMode.id, actionIds["scene-editor-focus-mode"])
		assertEquals(HammerActions.StoryReadingMode.id, actionIds["scene-editor-read"])
	}

	// --- inserting images ----------------------------------------------------

	@Test
	fun `a picked image waits in the state until it is inserted`() = runTest(mainTestDispatcher) {
		val comp = newComponent()
		context.resume()
		comp.pickImageForInsert(caret)
		advanceUntilIdle()

		pickRequests.deliver(ImagePickTarget.EditorInsert(sceneItem.id), cat.id)
		advanceUntilIdle()
		assertEquals(PendingImageInsert(cat, caret), comp.state.value.pendingImageInsert)

		comp.consumePendingImageInsert()
		assertNull(comp.state.value.pendingImageInsert)
	}

	@Test
	fun `an image pick survives process death`() = runTest(mainTestDispatcher) {
		val comp = newComponent()
		context.resume()
		comp.pickImageForInsert(caret)
		advanceUntilIdle()

		val restoredContext = context.saveAndRecreate()
		context.destroy()
		val restored = newComponent(restoredContext)
		restoredContext.resume()
		advanceUntilIdle()
		pickRequests.deliver(ImagePickTarget.EditorInsert(sceneItem.id), cat.id)
		advanceUntilIdle()

		assertEquals(PendingImageInsert(cat, caret), restored.state.value.pendingImageInsert)
	}

	@Test
	fun `a picked image not yet inserted survives process death`() = runTest(mainTestDispatcher) {
		val comp = newComponent()
		context.resume()
		comp.pickImageForInsert(caret)
		advanceUntilIdle()
		pickRequests.deliver(ImagePickTarget.EditorInsert(sceneItem.id), cat.id)
		advanceUntilIdle()

		val restoredContext = context.saveAndRecreate()
		context.destroy()
		val restored = newComponent(restoredContext)
		restoredContext.resume()
		advanceUntilIdle()

		assertEquals(PendingImageInsert(cat, caret), restored.state.value.pendingImageInsert)
	}
}
