package components.images

import com.arkivanov.essenty.statekeeper.StateKeeperDispatcher
import com.darkrockstudios.apps.hammer.common.components.images.ImageInsertSession
import com.darkrockstudios.apps.hammer.common.components.images.ImagePickRequests
import com.darkrockstudios.apps.hammer.common.components.images.ImagePickTarget
import com.darkrockstudios.apps.hammer.common.components.images.PendingImageInsert
import com.darkrockstudios.apps.hammer.common.components.images.TextCaret
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.ImagesService
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.image.ImageDef
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class ImageInsertSessionTest {

	private val target = ImagePickTarget.NoteImage(noteId = 1)
	private val cat = ImageDef(id = 3, name = "Cat", fileExtension = "png")
	private val caret = TextCaret(line = 2, char = 5)
	private val requests = ImagePickRequests()

	/** Looking an image up waits on this, as loading the project's images from disk would. */
	private val imagesLoaded = CompletableDeferred<Unit>()
	private var stored: ImageDef? = cat
	private val imagesService = mockk<ImagesService> {
		coEvery { ensureImagesLoaded() } coAnswers {
			imagesLoaded.await()
			listOf(cat)
		}
		coEvery { findImage(cat.id) } answers { stored }
	}
	private var pending: PendingImageInsert? = null

	private fun TestScope.session(stateKeeper: StateKeeperDispatcher): ImageInsertSession {
		val dispatcher = UnconfinedTestDispatcher(testScheduler)
		return ImageInsertSession(
			target = target,
			requests = lazyOf(requests),
			imagesService = lazyOf(imagesService),
			stateKeeper = stateKeeper,
			scope = CoroutineScope(backgroundScope.coroutineContext + dispatcher),
			mainDispatcher = dispatcher,
			onPendingChange = { pending = it },
		).also { it.restore() }
	}

	@Test
	fun `a picked image still being looked up survives process death`() = runTest {
		val stateKeeper = StateKeeperDispatcher()
		session(stateKeeper).start(caret)
		requests.deliver(target, cat.id)
		assertNull(pending)

		val saved = stateKeeper.save()
		imagesLoaded.complete(Unit)
		pending = null
		session(StateKeeperDispatcher(saved))

		assertEquals(PendingImageInsert(cat, caret), pending)
	}

	@Test
	fun `another image can be picked after one still being looked up is restored`() = runTest {
		val stateKeeper = StateKeeperDispatcher()
		session(stateKeeper).start(caret)
		requests.deliver(target, cat.id)
		val saved = stateKeeper.save()
		imagesLoaded.complete(Unit)
		val requested = mutableListOf<ImagePickTarget>()
		backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { requests.requests.collect { requested += it } }
		val restored = session(StateKeeperDispatcher(saved))
		restored.clear()

		restored.start(caret)

		assertEquals(listOf<ImagePickTarget>(target), requested)
	}

	@Test
	fun `a new pick does not move a restored image still being looked up`() = runTest {
		val stateKeeper = StateKeeperDispatcher()
		session(stateKeeper).start(caret)
		requests.deliver(target, cat.id)
		val restored = session(StateKeeperDispatcher(stateKeeper.save()))

		restored.start(TextCaret(line = 9, char = 9))
		imagesLoaded.complete(Unit)

		assertEquals(PendingImageInsert(cat, caret), pending)
	}

	@Test
	fun `a new pick is ignored until the waiting image is cleared`() = runTest {
		imagesLoaded.complete(Unit)
		val requested = mutableListOf<ImagePickTarget>()
		backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { requests.requests.collect { requested += it } }
		val stateKeeper = StateKeeperDispatcher()
		val session = session(stateKeeper)
		session.start(caret)
		requests.deliver(target, cat.id)

		session.start(TextCaret(line = 9, char = 9))
		assertEquals(1, requested.size)
		session(StateKeeperDispatcher(stateKeeper.save()))
		assertEquals(PendingImageInsert(cat, caret), pending)

		session.clear()
		session.start(caret)
		assertEquals(2, requested.size)
	}

	@Test
	fun `an image cleared while it is looked up does not come back`() = runTest {
		val session = session(StateKeeperDispatcher())
		session.start(caret)
		requests.deliver(target, cat.id)

		session.clear()
		imagesLoaded.complete(Unit)

		assertNull(pending)
	}

	@Test
	fun `a cleared image is not restored`() = runTest {
		imagesLoaded.complete(Unit)
		val stateKeeper = StateKeeperDispatcher()
		val session = session(stateKeeper)
		session.start(caret)
		requests.deliver(target, cat.id)
		assertEquals(PendingImageInsert(cat, caret), pending)

		session.clear()
		session(StateKeeperDispatcher(stateKeeper.save()))

		assertNull(pending)
	}

	@Test
	fun `a waiting image deleted before it is restored is dropped`() = runTest {
		imagesLoaded.complete(Unit)
		val stateKeeper = StateKeeperDispatcher()
		session(stateKeeper).start(caret)
		requests.deliver(target, cat.id)
		val saved = stateKeeper.save()
		pending = null
		stored = null

		session(StateKeeperDispatcher(saved))

		assertNull(pending)
	}

	@Test
	fun `a second request while picking keeps the first one's caret`() = runTest {
		imagesLoaded.complete(Unit)
		val session = session(StateKeeperDispatcher())
		session.start(caret)

		session.start(TextCaret(line = 9, char = 9))
		requests.deliver(target, cat.id)

		assertEquals(PendingImageInsert(cat, caret), pending)
	}

	@Test
	fun `an image picked after its edit was cleared has no caret`() = runTest {
		imagesLoaded.complete(Unit)
		val session = session(StateKeeperDispatcher())
		session.start(caret)

		session.clear()
		requests.deliver(target, cat.id)

		assertEquals(PendingImageInsert(cat, caret = null), pending)
	}
}
