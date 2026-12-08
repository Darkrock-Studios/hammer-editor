package components.nux

import com.darkrockstudios.apps.hammer.common.components.nux.screenTips
import com.darkrockstudios.apps.hammer.common.data.nux.NuxFilesystemDatasource
import com.darkrockstudios.apps.hammer.common.data.nux.NuxHint
import com.darkrockstudios.apps.hammer.common.data.nux.NuxPlatform
import com.darkrockstudios.apps.hammer.common.data.nux.NuxRepository
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import utils.ComponentTest
import utils.FixedRandom
import utils.inMemoryGlobalSettingsStore
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ScreenTipsTest : ComponentTest() {
	private val hints = listOf(NuxHint.TimelineEventHover, NuxHint.TimelineSwitcher)
	private lateinit var fileSystem: FakeFileSystem
	private lateinit var repository: NuxRepository

	@BeforeEach
	override fun setup() {
		super.setup()
		fileSystem = FakeFileSystem()
		repository = NuxRepository(
			NuxFilesystemDatasource(fileSystem, createTomlSerializer()),
			inMemoryGlobalSettingsStore(),
			platform = NuxPlatform.Desktop,
			random = FixedRandom.losing(),
		)
		setupComponentKoin(module { single { repository } })
	}

	private fun screenTips(ready: MutableStateFlow<Boolean> = MutableStateFlow(true)) = context.screenTips(
		repository = repository,
		hints = hints,
		scope = CoroutineScope(mainTestDispatcher),
		mainContext = mainTestDispatcher,
		key = "tips",
		ready = ready,
	)

	private suspend fun unseen() = repository.unseen(hints).first()

	@Test
	fun `A first visit offers every tip of the screen`() = runTest(mainTestDispatcher) {
		val tips = screenTips()
		advanceUntilIdle()

		assertEquals(hints, tips.offeredHints.value)
	}

	@Test
	fun `Nothing is offered while the screen is not ready`() = runTest(mainTestDispatcher) {
		val ready = MutableStateFlow(false)
		val tips = screenTips(ready)
		advanceUntilIdle()
		assertTrue(tips.offeredHints.value.isEmpty())

		ready.value = true
		advanceUntilIdle()

		assertEquals(hints, tips.offeredHints.value)
	}

	@Test
	fun `Dismissing a tip withdraws the rest for this visit and marks it seen`() = runTest(mainTestDispatcher) {
		val tips = screenTips()
		advanceUntilIdle()

		tips.dismissHint(NuxHint.TimelineEventHover)
		advanceUntilIdle()

		assertTrue(tips.offeredHints.value.isEmpty())
		assertEquals(listOf(NuxHint.TimelineSwitcher), unseen())
	}

	@Test
	fun `A tip that was not offered cannot be dismissed`() = runTest(mainTestDispatcher) {
		val tips = screenTips(MutableStateFlow(false))
		advanceUntilIdle()

		tips.dismissHint(NuxHint.TimelineEventHover)
		advanceUntilIdle()

		assertEquals(hints, unseen())
	}

	@Test
	fun `Turning tips off withdraws them`() = runTest(mainTestDispatcher) {
		val tips = screenTips()
		advanceUntilIdle()

		tips.turnOffTips()
		advanceUntilIdle()

		assertTrue(tips.offeredHints.value.isEmpty())
		assertTrue(unseen().isEmpty())
	}

	@Test
	fun `A configuration change keeps the dismissal`() = runTest(mainTestDispatcher) {
		val tips = screenTips()
		advanceUntilIdle()
		tips.dismissHint(NuxHint.TimelineEventHover)
		advanceUntilIdle()

		context = context.recreateForConfigurationChange()
		val again = screenTips()
		advanceUntilIdle()

		assertTrue(again.offeredHints.value.isEmpty())
	}
}
