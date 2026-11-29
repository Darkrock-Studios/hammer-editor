package components.notes

import com.darkrockstudios.apps.hammer.common.components.actions.ActionRegistry
import com.darkrockstudios.apps.hammer.common.components.images.ImagePickRequests
import com.darkrockstudios.apps.hammer.common.components.images.ImagePickTarget
import com.darkrockstudios.apps.hammer.common.components.images.PendingImageInsert
import com.darkrockstudios.apps.hammer.common.components.images.TextCaret
import com.darkrockstudios.apps.hammer.common.components.notes.CreateNoteComponent
import com.darkrockstudios.apps.hammer.common.data.CResult
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.ImagesService
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.image.ImageDef
import com.darkrockstudios.apps.hammer.common.data.notesrepository.InvalidNote
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NoteError
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContent
import com.darkrockstudios.apps.hammer.common.dependencyinjection.DISPATCHER_DEFAULT
import com.darkrockstudios.apps.hammer.common.dependencyinjection.DISPATCHER_MAIN
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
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
class CreateNoteComponentTest : ComponentTest() {

	private lateinit var notesRepository: NotesRepository
	private val pickRequests = ImagePickRequests()
	private val cat = ImageDef(id = 3, name = "Cat", fileExtension = "png")
	private val caret = TextCaret(line = 2, char = 5)

	private var dismissCreateCount = 0

	@BeforeEach
	override fun setup() {
		super.setup()

		notesRepository = mockk(relaxed = true)
		setupComponentKoin(module {
			single { notesRepository } bind NotesRepository::class
			single { pickRequests }
			single<ImagesService> { mockk(relaxed = true) { coEvery { findImage(cat.id) } returns cat } }
		})

		dismissCreateCount = 0
	}

	private fun newComponent(ctx: TestComponentContext = context) =
		CreateNoteComponent(
			componentContext = ctx,
			projectDef = projectDef,
			dismissCreate = { dismissCreateCount++ },
			updateShouldClose = {},
			actions = ActionRegistry(),
		)

	private fun started(): CreateNoteComponent {
		val comp = newComponent()
		context.resume()
		return comp
	}

	private fun noteContent(content: String) =
		NoteContent(id = 1, created = Instant.fromEpochSeconds(1), content = content)

	@Test
	fun `createNote dismisses, reloads, and returns NONE on success`() = runTest(mainTestDispatcher) {
		coEvery { notesRepository.createNote("body", emptySet()) } returns CResult.success(noteContent("body"))
		val comp = started()

		val error = comp.createNote("body", emptySet())

		assertEquals(NoteError.NONE, error)
		assertEquals(1, dismissCreateCount)
		verify { notesRepository.loadNotes() }
	}

	@Test
	fun `createNote returns the validation error and does not dismiss on failure`() =
		runTest(mainTestDispatcher) {
			coEvery { notesRepository.createNote("", emptySet()) } returns
				CResult.failure(InvalidNote(NoteError.EMPTY))
			val comp = started()

			val error = comp.createNote("", emptySet())

			assertEquals(NoteError.EMPTY, error)
			assertEquals(0, dismissCreateCount)
			verify(exactly = 0) { notesRepository.loadNotes() }
		}

	@Test
	fun `createNote invokes dismissCreate on the main dispatcher`() {
		// dismissCreate drives Decompose navigation, which must run on the main thread.
		// Real, distinguishable dispatchers so the callback's thread is observable.
		val mainExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-main") }
		try {
			loadKoinModules(module {
				single<CoroutineContext>(named(DISPATCHER_MAIN)) { mainExecutor.asCoroutineDispatcher() }
				single<CoroutineContext>(named(DISPATCHER_DEFAULT)) { Dispatchers.Default }
			})
			coEvery { notesRepository.createNote("body", emptySet()) } returns
				CResult.success(noteContent("body"))

			var dismissThread: String? = null
			val comp = CreateNoteComponent(
				componentContext = context,
				projectDef = projectDef,
				// The coroutine debug agent appends " @coroutine#N" to thread names
				dismissCreate = {
					dismissThread = Thread.currentThread().name.substringBefore(" @")
				},
				updateShouldClose = {},
				actions = ActionRegistry(),
			)
			context.resume()

			runBlocking { comp.createNote("body", emptySet()) }

			assertEquals("test-main", dismissThread)
		} finally {
			mainExecutor.shutdown()
		}
	}

	@Test
	fun `onTextChanged updates the note text`() = runTest(mainTestDispatcher) {
		val comp = started()

		comp.onTextChanged("hello")

		assertEquals("hello", comp.noteText.value)
	}

	@Test
	fun `clearText empties the note text`() = runTest(mainTestDispatcher) {
		val comp = started()
		comp.onTextChanged("hello")

		comp.clearText()

		assertEquals("", comp.noteText.value)
	}

	@Test
	fun `closeCreate dismisses immediately when the text is blank`() = runTest(mainTestDispatcher) {
		val comp = started()

		comp.closeCreate()

		assertEquals(1, dismissCreateCount)
		assertFalse(comp.state.value.confirmDiscard)
	}

	@Test
	fun `closeCreate raises the discard dialog when there is text`() = runTest(mainTestDispatcher) {
		val comp = started()
		comp.onTextChanged("unsaved")

		comp.closeCreate()

		assertEquals(0, dismissCreateCount)
		assertTrue(comp.state.value.confirmDiscard)
	}

	@Test
	fun `confirmDiscard and cancelDiscard toggle the flag`() = runTest(mainTestDispatcher) {
		val comp = started()

		comp.confirmDiscard()
		assertTrue(comp.state.value.confirmDiscard)

		comp.cancelDiscard()
		assertFalse(comp.state.value.confirmDiscard)
	}

	@Test
	fun `the back handler is enabled only while there is text`() = runTest(mainTestDispatcher) {
		val comp = started()
		assertFalse(context.backDispatcher.isEnabled)

		comp.onTextChanged("typing")
		assertTrue(context.backDispatcher.isEnabled)

		comp.clearText()
		assertFalse(context.backDispatcher.isEnabled)
	}

	@Test
	fun `a back press raises the discard dialog`() = runTest(mainTestDispatcher) {
		val comp = started()
		comp.onTextChanged("unsaved")

		val handled = context.back()

		assertTrue(handled)
		assertTrue(comp.state.value.confirmDiscard)
	}

	@Test
	fun `the draft text survives process death`() = runTest(mainTestDispatcher) {
		val comp = started()
		comp.onTextChanged("half a thought")

		val restoredContext = context.saveAndRecreate()
		val restored = newComponent(restoredContext)
		restoredContext.resume()

		assertEquals("half a thought", restored.noteText.value)
	}

	// --- inserting images ----------------------------------------------------

	@Test
	fun `a picked image waits in the state until it is inserted`() = runTest(mainTestDispatcher) {
		val comp = started()
		comp.pickImageForInsert(caret)
		advanceUntilIdle()

		pickRequests.deliver(ImagePickTarget.NewNoteImage, 3)
		advanceUntilIdle()
		assertEquals(PendingImageInsert(cat, caret), comp.state.value.pendingImageInsert)

		comp.consumePendingImageInsert()
		assertNull(comp.state.value.pendingImageInsert)
	}

	@Test
	fun `a second request while picking opens no second pick`() = runTest(mainTestDispatcher) {
		val comp = started()
		val requested = mutableListOf<ImagePickTarget>()
		backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { pickRequests.requests.collect { requested += it } }

		comp.pickImageForInsert(caret)
		comp.pickImageForInsert(caret)
		advanceUntilIdle()

		assertEquals(listOf<ImagePickTarget>(ImagePickTarget.NewNoteImage), requested)
	}

	@Test
	fun `an image can be picked again after a cancelled pick`() = runTest(mainTestDispatcher) {
		val comp = started()
		comp.pickImageForInsert(caret)
		advanceUntilIdle()
		pickRequests.deliver(ImagePickTarget.NewNoteImage, null)
		advanceUntilIdle()
		assertNull(comp.state.value.pendingImageInsert)

		comp.pickImageForInsert(caret)
		advanceUntilIdle()
		pickRequests.deliver(ImagePickTarget.NewNoteImage, 3)
		advanceUntilIdle()

		assertEquals(PendingImageInsert(cat, caret), comp.state.value.pendingImageInsert)
	}

	@Test
	fun `an image pick survives process death`() = runTest(mainTestDispatcher) {
		val comp = started()
		comp.pickImageForInsert(caret)
		advanceUntilIdle()

		val restoredContext = context.saveAndRecreate()
		context.destroy()
		val restored = newComponent(restoredContext)
		restoredContext.resume()
		advanceUntilIdle()
		pickRequests.deliver(ImagePickTarget.NewNoteImage, 3)
		advanceUntilIdle()

		assertEquals(PendingImageInsert(cat, caret), restored.state.value.pendingImageInsert)
	}

	@Test
	fun `a picked image not yet inserted survives process death`() = runTest(mainTestDispatcher) {
		val comp = started()
		comp.pickImageForInsert(caret)
		advanceUntilIdle()
		pickRequests.deliver(ImagePickTarget.NewNoteImage, 3)
		advanceUntilIdle()

		val restoredContext = context.saveAndRecreate()
		context.destroy()
		val restored = newComponent(restoredContext)
		restoredContext.resume()
		advanceUntilIdle()

		assertEquals(PendingImageInsert(cat, caret), restored.state.value.pendingImageInsert)
	}
}
