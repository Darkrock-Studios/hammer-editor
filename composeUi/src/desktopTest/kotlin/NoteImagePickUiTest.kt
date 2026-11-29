import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.KeyInjectionScope
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import com.arkivanov.decompose.DefaultComponentContext
import com.arkivanov.decompose.value.Value
import com.arkivanov.essenty.lifecycle.LifecycleRegistry
import com.arkivanov.essenty.lifecycle.destroy
import com.arkivanov.essenty.lifecycle.resume
import com.darkrockstudios.apps.hammer.common.components.actions.ActionRegistry
import com.darkrockstudios.apps.hammer.common.components.images.ImagePickRequests
import com.darkrockstudios.apps.hammer.common.components.images.ImagePickTarget
import com.darkrockstudios.apps.hammer.common.components.notes.CreateNoteComponent
import com.darkrockstudios.apps.hammer.common.components.notes.ViewNoteComponent
import com.darkrockstudios.apps.hammer.common.compose.LocalImageProvider
import com.darkrockstudios.apps.hammer.common.compose.markdowneditor.MARKDOWN_FORMAT_BAR_INSERT_IMAGE_TAG
import com.darkrockstudios.apps.hammer.common.compose.rememberRootSnackbarHostState
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.ImagesService
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.image.ImageDef
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContent
import com.darkrockstudios.apps.hammer.common.data.tagindex.TagIndexService
import com.darkrockstudios.apps.hammer.common.dependencyinjection.DISPATCHER_DEFAULT
import com.darkrockstudios.apps.hammer.common.dependencyinjection.DISPATCHER_IO
import com.darkrockstudios.apps.hammer.common.dependencyinjection.DISPATCHER_MAIN
import com.darkrockstudios.apps.hammer.common.notes.CreateNoteUi
import com.darkrockstudios.apps.hammer.common.notes.NOTES_CREATE_BODY_TAG
import com.darkrockstudios.apps.hammer.common.notes.ViewNoteUi
import com.darkrockstudios.apps.hammer.common.preview.KoinApplicationPreview
import com.darkrockstudios.apps.hammer.common.preview.fakeProjectDef
import com.darkrockstudios.apps.hammer.common.spellcheck.ProjectSpellCheckService
import com.darkrockstudios.texteditor.richstyle.ImageBlockResource
import com.darkrockstudios.texteditor.richstyle.ImageProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.koin.core.qualifier.named
import org.koin.dsl.module

/**
 * Inserting a picked image on the note screens, over real components. A rotation on Android recreates
 * the UI over the same component while the gallery is open.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
class NoteImagePickUiTest {

	@get:Rule
	val compose = createComposeRule()

	private val requests = ImagePickRequests()
	private val galleryScope = CoroutineScope(Dispatchers.Unconfined)
	private var galleryRequests = 0
	private val imagesService = mockk<ImagesService>(relaxed = true) {
		coEvery { findImage(any()) } answers { ImageDef(id = firstArg(), name = "Cat", fileExtension = "png") }
	}
	private val lifecycle = LifecycleRegistry()
	private var uiGeneration by mutableIntStateOf(0)
	private lateinit var noteText: Value<String>

	private val note = NoteContent(id = 1, created = Instant.fromEpochSeconds(1), content = "Below")
	private val notesRepository = mockk<NotesRepository>(relaxed = true) {
		every { findNoteForId(1) } returns note
		every { notesListFlow } returns MutableSharedFlow()
	}

	private val imageProvider = object : ImageProvider {
		override fun resolve(source: String): State<ImageBlockResource> = mutableStateOf(ImageBlockResource.Loading)
	}

	@Before
	fun setup() {
		galleryScope.launch { requests.requests.collect { galleryRequests++ } }
	}

	@After
	fun tearDown() {
		galleryScope.cancel()
		lifecycle.destroy()
	}

	@Composable
	private fun <T : Any> Host(create: () -> T, screen: @Composable (T) -> Unit) {
		KoinApplicationPreview(
			application = {
				modules(module {
					single<CoroutineContext>(named(DISPATCHER_MAIN)) { Dispatchers.Unconfined }
					single<CoroutineContext>(named(DISPATCHER_DEFAULT)) { Dispatchers.Unconfined }
					single<CoroutineContext>(named(DISPATCHER_IO)) { Dispatchers.Unconfined }
					single { requests }
					single { imagesService }
					single { notesRepository }
					single<TagIndexService> { mockk(relaxed = true) }
					single<ProjectSpellCheckService> {
						mockk(relaxed = true) { every { spellCheckAllowed } returns emptyFlow() }
					}
				})
			},
		) {
			val component = remember { create().also { lifecycle.resume() } }
			CompositionLocalProvider(LocalImageProvider provides imageProvider) {
				key(uiGeneration) { screen(component) }
			}
		}
	}

	private fun showCreateNote(text: String = "Below") {
		compose.setContent {
			Host(
				create = {
					CreateNoteComponent(
						componentContext = DefaultComponentContext(lifecycle),
						projectDef = fakeProjectDef(),
						dismissCreate = {},
						updateShouldClose = {},
						actions = ActionRegistry(),
					).also {
						noteText = it.noteText
						it.onTextChanged(text)
					}
				},
			) { CreateNoteUi(it, Modifier, rememberRootSnackbarHostState()) }
		}
	}

	private fun showEditNote() {
		compose.setContent {
			Host(
				create = {
					ViewNoteComponent(
						componentContext = DefaultComponentContext(lifecycle),
						projectDef = fakeProjectDef(),
						noteId = note.id,
						dismissView = {},
						updateShouldClose = {},
						actions = ActionRegistry(),
						onShowGlobalSearchForTag = {},
					).also {
						noteText = it.noteText
						it.beginEdit()
					}
				},
			) { component ->
				SharedTransitionLayout {
					AnimatedVisibility(visible = true) {
						ViewNoteUi(
							component = component,
							modifier = Modifier,
							rootSnackbar = rememberRootSnackbarHostState(),
							sharedTransitionScope = this@SharedTransitionLayout,
							animatedVisibilityScope = this@AnimatedVisibility,
						)
					}
				}
			}
		}
	}

	private fun clickInsertImage() {
		// The format buttons scroll sideways; the image button can sit past the edge.
		compose.onNodeWithTag(MARKDOWN_FORMAT_BAR_INSERT_IMAGE_TAG, useUnmergedTree = true)
			.performScrollTo()
			.performClick()
		compose.waitForIdle()
	}

	private fun recreateUi() {
		compose.runOnIdle { uiGeneration++ }
		compose.waitForIdle()
	}

	private fun pressInBody(keys: KeyInjectionScope.() -> Unit) {
		compose.onNodeWithTag(NOTES_CREATE_BODY_TAG).performClick()
		compose.onNodeWithTag(NOTES_CREATE_BODY_TAG).performKeyInput(keys)
		compose.waitForIdle()
	}

	private fun assertImageFollows(text: String) {
		val draft = noteText.value
		val image = draft.indexOf("hammer://image/")
		assertTrue(text in draft && image > draft.indexOf(text), draft)
	}

	/** Answers as the gallery does; a null [imageId] cancels the pick. */
	private fun deliver(imageId: Int?, target: ImagePickTarget = ImagePickTarget.NewNoteImage) {
		compose.runOnIdle { requests.deliver(target, imageId) }
		compose.waitForIdle()
	}

	/** The draft, as it would be saved, has exactly these images and still has its text. */
	private fun assertInserted(vararg imageIds: Int) {
		val text = noteText.value
		val inserted = Regex("""hammer://image/(\d+)""").findAll(text).map { it.groupValues[1].toInt() }.toList()
		assertEquals(imageIds.toList(), inserted.sorted(), text)
		assertTrue(text.contains("Below"), text)
	}

	@Test
	fun `creating a note, an image picked after the UI is recreated is inserted`() {
		showCreateNote()

		clickInsertImage()
		recreateUi()
		deliver(3)

		assertInserted(3)
	}

	@Test
	fun `editing a note, an image picked after the UI is recreated is inserted`() {
		showEditNote()

		clickInsertImage()
		recreateUi()
		deliver(3, ImagePickTarget.NoteImage(note.id))

		assertInserted(3)
	}

	@Test
	fun `an inserted image is not inserted again when the UI is recreated`() {
		showCreateNote()

		clickInsertImage()
		deliver(3)
		recreateUi()

		assertInserted(3)
	}

	@Test
	fun `clicking insert image twice before picking inserts the image once`() {
		showCreateNote()

		clickInsertImage()
		clickInsertImage()
		deliver(3)

		assertEquals(1, galleryRequests)
		assertInserted(3)
	}

	@Test
	fun `the insert image shortcut is ignored while a pick is in progress`() {
		showCreateNote()

		clickInsertImage()
		compose.onNodeWithTag(NOTES_CREATE_BODY_TAG).performClick()
		compose.onNodeWithTag(NOTES_CREATE_BODY_TAG).performKeyInput {
			withKeyDown(Key.CtrlLeft) {
				withKeyDown(Key.ShiftLeft) { pressKey(Key.I) }
			}
		}
		compose.waitForIdle()
		deliver(3)

		assertEquals(1, galleryRequests)
		assertInserted(3)
	}

	@Test
	fun `an image can be inserted after a cancelled pick`() {
		showCreateNote()

		clickInsertImage()
		deliver(null)
		clickInsertImage()
		deliver(3)

		assertInserted(3)
	}

	@Test
	fun `another image can be inserted after the first`() {
		showCreateNote()

		clickInsertImage()
		deliver(3)
		clickInsertImage()
		deliver(4)

		assertInserted(3, 4)
	}

	@Test
	fun `an image picked after the UI is recreated goes where the caret was`() {
		showCreateNote("First\n\nMiddle\n\nLast")
		pressInBody {
			withKeyDown(Key.CtrlLeft) { pressKey(Key.MoveHome) }
			// The blank line between paragraphs is a line of its own.
			repeat(2) { pressKey(Key.DirectionDown) }
			pressKey(Key.MoveEnd)
		}

		clickInsertImage()
		recreateUi()
		deliver(3)

		assertImageFollows("Middle")
		val draft = noteText.value
		assertTrue(draft.indexOf("hammer://image/") < draft.indexOf("Last"), draft)
	}

	@Test
	fun `an image picked after the UI is recreated is inserted below a leading table`() {
		showCreateNote("| A | B |\n| --- | --- |\n| 1 | 2 |\n\nLast")
		pressInBody { withKeyDown(Key.CtrlLeft) { pressKey(Key.MoveEnd) } }

		clickInsertImage()
		recreateUi()
		deliver(3)

		assertImageFollows("Last")
	}

	@Test
	fun `an image picked on a new last line stays last when the UI is recreated`() {
		showCreateNote("First\n\nLast")
		pressInBody {
			withKeyDown(Key.CtrlLeft) { pressKey(Key.MoveEnd) }
			pressKey(Key.Enter)
		}

		clickInsertImage()
		recreateUi()
		deliver(3)

		assertImageFollows("Last")
	}
}
