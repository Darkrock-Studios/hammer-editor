package synchronizer

import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers.*
import io.mockk.MockKAnnotations
import io.mockk.every
import io.mockk.impl.annotations.MockK
import org.koin.dsl.ScopeDSL

class MockSynchronizers(relaxed: Boolean) {
	@MockK
	lateinit var sceneSynchronizer: ClientSceneSynchronizer

	@MockK
	lateinit var noteSynchronizer: ClientNoteSynchronizer

	@MockK
	lateinit var timelineSynchronizer: ClientTimelineSynchronizer

	@MockK
	lateinit var encyclopediaSynchronizer: ClientEncyclopediaSynchronizer

	@MockK
	lateinit var sceneDraftSynchronizer: ClientSceneDraftSynchronizer

	@MockK
	lateinit var imageSynchronizer: ClientImageSynchronizer

	init {
		MockKAnnotations.init(this, relaxed = relaxed)
		every { sceneSynchronizer.groupsInnermostFirst(any()) } returns emptyList()
		every { sceneSynchronizer.groupsHolding(any(), any()) } returns emptySet()
		every { sceneSynchronizer.idsHoldingIdOf(any()) } returns emptySet()
	}

	val synchronizers = listOf(
		sceneSynchronizer,
		noteSynchronizer,
		timelineSynchronizer,
		encyclopediaSynchronizer,
		sceneDraftSynchronizer,
		imageSynchronizer,
	)
}

fun ScopeDSL.addSynchronizers(mockSynchronizers: MockSynchronizers) {
	scoped { mockSynchronizers.sceneSynchronizer }
	scoped { mockSynchronizers.noteSynchronizer }
	scoped { mockSynchronizers.timelineSynchronizer }
	scoped { mockSynchronizers.encyclopediaSynchronizer }
	scoped { mockSynchronizers.sceneDraftSynchronizer }
	scoped { mockSynchronizers.imageSynchronizer }
}