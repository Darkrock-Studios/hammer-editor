package components.notes

import com.darkrockstudios.apps.hammer.common.components.actions.ActionRegistry
import com.darkrockstudios.apps.hammer.common.components.actions.ChordKey
import com.darkrockstudios.apps.hammer.common.components.actions.HammerActions
import com.darkrockstudios.apps.hammer.common.components.actions.KeyChord
import com.darkrockstudios.apps.hammer.common.components.images.ImagePickRequests
import com.darkrockstudios.apps.hammer.common.components.images.ImagePickTarget
import com.darkrockstudios.apps.hammer.common.components.images.PendingImageInsert
import com.darkrockstudios.apps.hammer.common.components.images.TextCaret
import com.darkrockstudios.apps.hammer.common.components.notes.ViewNoteComponent
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.ImagesService
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.image.ImageDef
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContainer
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContent
import com.darkrockstudios.apps.hammer.common.dependencyinjection.DISPATCHER_DEFAULT
import com.darkrockstudios.apps.hammer.common.dependencyinjection.DISPATCHER_MAIN
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.context.loadKoinModules
import org.koin.core.qualifier.named
import org.koin.dsl.bind
import org.koin.dsl.module
import utils.ComponentTest
import utils.TestComponentContext
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class ViewNoteComponentTest : ComponentTest() {

	private lateinit var notesRepository: NotesRepository
	private val pickRequests = ImagePickRequests()
	private val cat = ImageDef(id = 3, name = "Cat", fileExtension = "png")
	private val caret = TextCaret(line = 2, char = 5)
	private lateinit var notesListFlow: MutableSharedFlow<List<NoteContainer>>

	private var dismissViewCount = 0
	private var searchedTag: String? = null
	private val registry = ActionRegistry()

	@BeforeEach
	override fun setup() {
		super.setup()

		notesRepository = mockk(relaxed = true)
		notesListFlow = MutableSharedFlow(replay = 1)
		every { notesRepository.notesListFlow } returns notesListFlow
		setupComponentKoin(module {
			single { notesRepository } bind NotesRepository::class
			single { pickRequests }
			single<ImagesService> { mockk(relaxed = true) { coEvery { findImage(cat.id) } returns cat } }
		})

		dismissViewCount = 0
		searchedTag = null
	}

	private fun note(id: Int = 1, content: String = "original body", tags: Set<String> = setOf("alpha")) =
		NoteContent(id = id, created = Instant.fromEpochSeconds(1000), content = content, tags = tags)

	private fun newComponent(noteId: Int = 1, ctx: TestComponentContext = context) =
		ViewNoteComponent(
			componentContext = ctx,
			projectDef = projectDef,
			noteId = noteId,
			dismissView = { dismissViewCount++ },
			updateShouldClose = {},
			actions = registry,
			onShowGlobalSearchForTag = { searchedTag = it },
		)

	// Builds the component, stubs the note as already-cached, and drives the lifecycle to
	// RESUMED so onCreate -> loadInitialContent populates state.note synchronously.
	private fun startWith(theNote: NoteContent?): ViewNoteComponent {
		every { notesRepository.findNoteForId(1) } returns theNote
		val comp = newComponent()
		context.resume()
		return comp
	}

	@Test
	fun `loadInitialContent applies the cached note`() = runTest(mainTestDispatcher) {
		val comp = startWith(note(content = "hello", tags = setOf("a", "b")))

		assertEquals("hello", comp.noteText.value)
		assertEquals(setOf("a", "b"), comp.state.value.tags)
		assertEquals(note(content = "hello", tags = setOf("a", "b")), comp.state.value.note)
	}

	@Test
	fun `loadInitialContent falls back to an async load when the note is not cached`() =
		runTest(mainTestDispatcher) {
			// First lookup misses; loadNotes' callback runs, after which the note is available.
			every { notesRepository.findNoteForId(1) } returnsMany listOf(null, note(content = "late"))
			every { notesRepository.loadNotes(any()) } answers { firstArg<(() -> Unit)?>()?.invoke() }

			val comp = newComponent()
			context.resume()

			assertEquals("late", comp.noteText.value)
			assertEquals(note(content = "late"), comp.state.value.note)
		}

	@Test
	fun `a note changed elsewhere refreshes the open view`() = runTest(mainTestDispatcher) {
		val comp = startWith(note(content = "orig", tags = setOf("a")))
		advanceUntilIdle()

		val synced = note(content = "from server", tags = setOf("b"))
		notesListFlow.emit(listOf(NoteContainer(synced)))
		advanceUntilIdle()

		assertEquals(synced, comp.state.value.note)
		assertEquals("from server", comp.noteText.value)
		assertEquals(setOf("b"), comp.state.value.tags)
	}

	@Test
	fun `a note changed elsewhere while editing keeps the draft and moves the baseline`() =
		runTest(mainTestDispatcher) {
			val comp = startWith(note(content = "orig", tags = setOf("a")))
			comp.beginEdit()
			comp.onContentChanged("my draft")
			comp.onTagsChanged(setOf("wip"))
			advanceUntilIdle()

			val synced = note(content = "from server", tags = setOf("b"))
			notesListFlow.emit(listOf(NoteContainer(synced)))
			advanceUntilIdle()

			assertTrue(comp.state.value.isEditing)
			assertEquals("my draft", comp.noteText.value)
			assertEquals(setOf("wip"), comp.state.value.tags)
			assertEquals(synced, comp.state.value.note)

			comp.discardEdit()
			assertEquals("from server", comp.noteText.value)
			assertEquals(setOf("b"), comp.state.value.tags)
		}

	@Test
	fun `a note changed elsewhere replaces an untouched edit`() = runTest(mainTestDispatcher) {
		val comp = startWith(note(content = "orig", tags = setOf("a")))
		comp.beginEdit()
		advanceUntilIdle()

		val synced = note(content = "from server", tags = setOf("b"))
		notesListFlow.emit(listOf(NoteContainer(synced)))
		advanceUntilIdle()

		assertTrue(comp.state.value.isEditing)
		assertEquals("from server", comp.noteText.value)
		assertEquals(setOf("b"), comp.state.value.tags)
		assertFalse(comp.isEditingAndDirty())
	}

	@Test
	fun `a note deleted elsewhere closes the view`() = runTest(mainTestDispatcher) {
		startWith(note())
		advanceUntilIdle()

		notesListFlow.emit(emptyList())
		advanceUntilIdle()

		assertEquals(1, dismissViewCount)
	}

	@Test
	fun `a note deleted elsewhere while a dirty edit is open stays open`() = runTest(mainTestDispatcher) {
		val comp = startWith(note(content = "orig"))
		comp.beginEdit()
		comp.onContentChanged("my draft")
		advanceUntilIdle()

		notesListFlow.emit(emptyList())
		advanceUntilIdle()

		assertEquals(0, dismissViewCount)
		assertEquals("my draft", comp.noteText.value)
	}

	@Test
	fun `deleting the open note dismisses only once`() = runTest(mainTestDispatcher) {
		val comp = startWith(note())
		advanceUntilIdle()

		comp.deleteNote(1)
		notesListFlow.emit(emptyList())
		advanceUntilIdle()

		assertEquals(1, dismissViewCount)
	}

	@Test
	fun `deleteNote invokes dismissView on the main dispatcher`() {
		// dismissView drives Decompose navigation, which must run on the main thread.
		// Real, distinguishable dispatchers so the callback's thread is observable.
		val mainExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-main") }
		try {
			loadKoinModules(module {
				single<CoroutineContext>(named(DISPATCHER_MAIN)) { mainExecutor.asCoroutineDispatcher() }
				single<CoroutineContext>(named(DISPATCHER_DEFAULT)) { Dispatchers.Default }
			})
			every { notesRepository.findNoteForId(1) } returns note()

			var dismissThread: String? = null
			val comp = ViewNoteComponent(
				componentContext = context,
				projectDef = projectDef,
				noteId = 1,
				// The coroutine debug agent appends " @coroutine#N" to thread names
				dismissView = { dismissThread = Thread.currentThread().name.substringBefore(" @") },
				updateShouldClose = {},
				actions = registry,
				onShowGlobalSearchForTag = {},
			)
			context.resume()

			runBlocking { comp.deleteNote(1) }

			assertEquals("test-main", dismissThread)
		} finally {
			mainExecutor.shutdown()
		}
	}

	@Test
	fun `beginEdit enters edit mode`() = runTest(mainTestDispatcher) {
		val comp = startWith(note())
		assertFalse(comp.state.value.isEditing)

		comp.beginEdit()

		assertTrue(comp.state.value.isEditing)
	}

	@Test
	fun `isEditingAndDirty is false when not editing`() = runTest(mainTestDispatcher) {
		val comp = startWith(note(content = "body"))
		comp.onContentChanged("body changed by something else")

		assertFalse(comp.isEditingAndDirty())
	}

	@Test
	fun `isEditingAndDirty is true when editing and content differs`() = runTest(mainTestDispatcher) {
		val comp = startWith(note(content = "body"))
		comp.beginEdit()
		comp.onContentChanged("body!")

		assertTrue(comp.isEditingAndDirty())
	}

	@Test
	fun `isEditingAndDirty is false when editing but nothing changed`() = runTest(mainTestDispatcher) {
		val comp = startWith(note(content = "body", tags = setOf("t")))
		comp.beginEdit()

		assertFalse(comp.isEditingAndDirty())
	}

	@Test
	fun `discardEdit restores the original content and tags`() = runTest(mainTestDispatcher) {
		val comp = startWith(note(content = "orig", tags = setOf("a")))
		comp.beginEdit()
		comp.onContentChanged("scratch")
		comp.onTagsChanged(setOf("b"))

		comp.discardEdit()

		assertFalse(comp.state.value.isEditing)
		assertEquals("orig", comp.noteText.value)
		assertEquals(setOf("a"), comp.state.value.tags)
	}

	@Test
	fun `storeNoteUpdate persists the edited content and tags and exits edit mode`() =
		runTest(mainTestDispatcher) {
			val comp = startWith(note(content = "orig", tags = setOf("a")))
			comp.beginEdit()
			comp.onContentChanged("new body")
			comp.onTagsChanged(setOf("x", "y"))

			comp.storeNoteUpdate()

			coVerify { notesRepository.updateNote(note(content = "new body", tags = setOf("x", "y"))) }
			verify { notesRepository.loadNotes() }
			assertEquals("new body", comp.state.value.note?.content)
			assertEquals(setOf("x", "y"), comp.state.value.tags)
			assertFalse(comp.state.value.isEditing)
		}

	@Test
	fun `storeNoteUpdate does nothing when no note is loaded`() = runTest(mainTestDispatcher) {
		val comp = startWith(null)

		comp.storeNoteUpdate()

		coVerify(exactly = 0) { notesRepository.updateNote(any(), any()) }
	}

	@Test
	fun `removeTag removes the tag and persists for a non-editing note`() = runTest(mainTestDispatcher) {
		val comp = startWith(note(tags = setOf("keep", "drop")))

		comp.removeTag("drop")

		coVerify { notesRepository.updateNote(note(tags = setOf("keep"))) }
		assertEquals(setOf("keep"), comp.state.value.tags)
	}

	@Test
	fun `removeTag is a no-op while editing`() = runTest(mainTestDispatcher) {
		val comp = startWith(note(tags = setOf("keep", "drop")))
		comp.beginEdit()

		comp.removeTag("drop")

		coVerify(exactly = 0) { notesRepository.updateNote(any(), any()) }
	}

	@Test
	fun `removeTag is a no-op for a tag the note does not have`() = runTest(mainTestDispatcher) {
		val comp = startWith(note(tags = setOf("keep")))

		comp.removeTag("absent")

		coVerify(exactly = 0) { notesRepository.updateNote(any(), any()) }
	}

	@Test
	fun `deleteNote deletes, reloads, and dismisses the view`() = runTest(mainTestDispatcher) {
		val comp = startWith(note())

		comp.deleteNote(1)

		coVerify { notesRepository.deleteNote(1) }
		verify { notesRepository.loadNotes() }
		assertEquals(1, dismissViewCount)
	}

	@Test
	fun `confirmDelete and dismissConfirmDelete toggle the flag`() = runTest(mainTestDispatcher) {
		val comp = startWith(note())

		comp.confirmDelete()
		assertTrue(comp.state.value.confirmDelete)

		comp.dismissConfirmDelete()
		assertFalse(comp.state.value.confirmDelete)
	}

	@Test
	fun `confirmClose closes immediately when not dirty`() = runTest(mainTestDispatcher) {
		val comp = startWith(note())

		comp.confirmClose()

		assertFalse(comp.state.value.confirmClose)
		assertEquals(1, dismissViewCount)
	}

	@Test
	fun `confirmClose raises the dialog when editing and dirty`() = runTest(mainTestDispatcher) {
		val comp = startWith(note(content = "orig"))
		comp.beginEdit()
		comp.onContentChanged("dirty")

		comp.confirmClose()

		assertTrue(comp.state.value.confirmClose)
		assertEquals(0, dismissViewCount)
	}

	@Test
	fun `confirmDiscard raises the dialog when dirty and discards when clean`() =
		runTest(mainTestDispatcher) {
			val comp = startWith(note(content = "orig"))
			comp.beginEdit()
			comp.onContentChanged("dirty")

			comp.confirmDiscard()
			assertTrue(comp.state.value.confirmDiscard)

			// Once clean again, confirmDiscard discards directly rather than re-prompting.
			comp.onContentChanged("orig")
			comp.cancelDiscard()
			comp.confirmDiscard()
			assertFalse(comp.state.value.confirmDiscard)
			assertFalse(comp.state.value.isEditing)
		}

	@Test
	fun `showGlobalSearchForTag forwards the tag to the parent`() = runTest(mainTestDispatcher) {
		val comp = startWith(note())

		comp.showGlobalSearchForTag("magic")

		assertEquals("magic", searchedTag)
	}

	@Test
	fun `a back press while editing and dirty raises the discard dialog`() = runTest(mainTestDispatcher) {
		val comp = startWith(note(content = "orig"))
		comp.beginEdit()
		comp.onContentChanged("dirty")

		val handled = context.back()

		assertTrue(handled)
		assertTrue(comp.state.value.confirmDiscard)
	}

	@Test
	fun `a back press while editing and clean discards the edit`() = runTest(mainTestDispatcher) {
		val comp = startWith(note(content = "orig"))
		comp.beginEdit()

		context.back()

		assertFalse(comp.state.value.isEditing)
		assertFalse(comp.state.value.confirmDiscard)
	}

	@Test
	fun `menu items appear on start and clear on stop`() = runTest(mainTestDispatcher) {
		val comp = startWith(note())
		assertTrue(comp.state.value.menuItems.isNotEmpty())

		context.stop()

		assertTrue(comp.state.value.menuItems.isEmpty())
	}

	@Test
	fun `an in-progress edit survives process death and is restored`() = runTest(mainTestDispatcher) {
		// Edit, but do not save.
		val comp = startWith(note(content = "orig", tags = setOf("a")))
		comp.beginEdit()
		comp.onContentChanged("half-written thought")
		comp.onTagsChanged(setOf("wip"))

		// Simulate process death: serialize, then recreate from the saved container.
		val restoredContext = context.saveAndRecreate()
		// The stored note is unchanged on disk; the restored draft must win over it.
		every { notesRepository.findNoteForId(1) } returns note(content = "orig", tags = setOf("a"))
		val restored = newComponent(ctx = restoredContext)
		restoredContext.resume()

		assertTrue(restored.state.value.isEditing)
		assertEquals("half-written thought", restored.noteText.value)
		assertEquals(setOf("wip"), restored.state.value.tags)
	}

	@Test
	fun `a clean view is not treated as a restored edit after process death`() = runTest(mainTestDispatcher) {
		startWith(note(content = "orig"))
		// Never entered edit mode.

		val restoredContext = context.saveAndRecreate()
		every { notesRepository.findNoteForId(1) } returns note(content = "orig")
		val restored = newComponent(ctx = restoredContext)
		restoredContext.resume()

		assertFalse(restored.state.value.isEditing)
		assertEquals("orig", restored.noteText.value)
	}

	@Test
	fun `Mod+W closes a clean note`() = runTest(mainTestDispatcher) {
		startWith(note())

		assertTrue(registry.dispatch(KeyChord.mod(ChordKey.W)))

		assertEquals(1, dismissViewCount)
	}

	@Test
	fun `Mod+W on a dirty edit asks before closing`() = runTest(mainTestDispatcher) {
		val comp = startWith(note(content = "orig"))
		comp.beginEdit()
		comp.onContentChanged("dirty")

		assertTrue(registry.dispatch(KeyChord.mod(ChordKey.W)))

		assertTrue(comp.state.value.confirmClose)
		assertEquals(0, dismissViewCount)
	}

	@Test
	fun `Mod+W is not live once the note stops`() = runTest(mainTestDispatcher) {
		startWith(note())

		context.stop()

		assertFalse(registry.isLive(HammerActions.ItemClose.id))
	}

	// --- inserting images ----------------------------------------------------

	@Test
	fun `a picked image waits in the state until it is inserted`() = runTest(mainTestDispatcher) {
		val comp = startWith(note())
		comp.beginEdit()
		comp.pickImageForInsert(caret)
		advanceUntilIdle()

		pickRequests.deliver(ImagePickTarget.NoteImage(1), 3)
		advanceUntilIdle()
		assertEquals(PendingImageInsert(cat, caret), comp.state.value.pendingImageInsert)

		comp.consumePendingImageInsert()
		assertNull(comp.state.value.pendingImageInsert)
	}

	@Test
	fun `a second request while picking opens no second pick`() = runTest(mainTestDispatcher) {
		val comp = startWith(note())
		val requested = mutableListOf<ImagePickTarget>()
		backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { pickRequests.requests.collect { requested += it } }
		comp.beginEdit()

		comp.pickImageForInsert(caret)
		comp.pickImageForInsert(caret)
		advanceUntilIdle()

		assertEquals(listOf<ImagePickTarget>(ImagePickTarget.NoteImage(1)), requested)
	}

	@Test
	fun `an image can be picked again after a cancelled pick`() = runTest(mainTestDispatcher) {
		val comp = startWith(note())
		comp.beginEdit()
		comp.pickImageForInsert(caret)
		advanceUntilIdle()
		pickRequests.deliver(ImagePickTarget.NoteImage(1), null)
		advanceUntilIdle()
		assertNull(comp.state.value.pendingImageInsert)

		comp.pickImageForInsert(caret)
		advanceUntilIdle()
		pickRequests.deliver(ImagePickTarget.NoteImage(1), 3)
		advanceUntilIdle()

		assertEquals(PendingImageInsert(cat, caret), comp.state.value.pendingImageInsert)
	}

	@Test
	fun `an image pick survives process death`() = runTest(mainTestDispatcher) {
		val comp = startWith(note())
		comp.beginEdit()
		comp.pickImageForInsert(caret)
		advanceUntilIdle()

		val restoredContext = context.saveAndRecreate()
		context.destroy()
		val restored = newComponent(ctx = restoredContext)
		restoredContext.resume()
		advanceUntilIdle()
		pickRequests.deliver(ImagePickTarget.NoteImage(1), 3)
		advanceUntilIdle()

		assertEquals(PendingImageInsert(cat, caret), restored.state.value.pendingImageInsert)
	}

	@Test
	fun `a picked image not yet inserted survives process death`() = runTest(mainTestDispatcher) {
		val comp = startWith(note())
		comp.beginEdit()
		comp.pickImageForInsert(caret)
		advanceUntilIdle()
		pickRequests.deliver(ImagePickTarget.NoteImage(1), 3)
		advanceUntilIdle()

		val restoredContext = context.saveAndRecreate()
		context.destroy()
		val restored = newComponent(ctx = restoredContext)
		restoredContext.resume()
		advanceUntilIdle()

		assertEquals(PendingImageInsert(cat, caret), restored.state.value.pendingImageInsert)
	}

	@Test
	fun `an image picked after the edit ended is not left for the next edit`() = runTest(mainTestDispatcher) {
		val comp = startWith(note())
		comp.beginEdit()
		comp.pickImageForInsert(caret)
		advanceUntilIdle()
		comp.discardEdit()
		pickRequests.deliver(ImagePickTarget.NoteImage(1), 3)
		advanceUntilIdle()

		comp.beginEdit()

		assertNull(comp.state.value.pendingImageInsert)
	}
}
