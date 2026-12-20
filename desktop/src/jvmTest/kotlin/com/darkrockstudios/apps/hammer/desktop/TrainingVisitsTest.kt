package com.darkrockstudios.apps.hammer.desktop

import com.arkivanov.decompose.router.stack.ChildStack
import com.arkivanov.decompose.value.MutableValue
import com.darkrockstudios.apps.hammer.common.components.encyclopedia.Encyclopedia
import com.darkrockstudios.apps.hammer.common.components.notes.Notes
import com.darkrockstudios.apps.hammer.common.components.projecthome.ProjectHome
import com.darkrockstudios.apps.hammer.common.components.projectroot.ProjectRoot
import com.darkrockstudios.apps.hammer.common.components.storyeditor.StoryEditor
import com.darkrockstudios.apps.hammer.common.components.storyeditor.drafts.DraftsList
import com.darkrockstudios.apps.hammer.common.components.storyeditor.sceneeditor.SceneEditor
import com.darkrockstudios.apps.hammer.common.components.timeline.TimeLine
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals

class TrainingVisitsTest {
	/** A [T] that answers only the getters in [getters], by name. */
	private inline fun <reified T> fake(vararg getters: Pair<String, Any>): T {
		val answers = getters.toMap()
		return Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { proxy, method, args ->
			when (method.name) {
				"equals" -> proxy === args?.firstOrNull()
				"hashCode" -> System.identityHashCode(proxy)
				"toString" -> "fake ${T::class.simpleName}"
				else -> answers[method.name] ?: error("Unexpected call to ${method.name}")
			}
		} as T
	}

	private val details = MutableValue<ChildStack<*, StoryEditor.ChildDestination.Detail>>(
		ChildStack(configuration = "none", instance = StoryEditor.ChildDestination.Detail.None)
	)
	private val editor = ProjectRoot.Destination.EditorDestination(fake<StoryEditor>("getDetailsRouterState" to details))
	private val home = ProjectRoot.Destination.HomeDestination(fake<ProjectHome>())
	private val destinations = MutableValue<ChildStack<*, ProjectRoot.Destination<*>>>(ChildStack(configuration = "home", instance = home))
	private val root = fake<ProjectRoot>("getRouterState" to destinations)
	private val visits = mutableListOf<TrainingScreen>()

	private fun show(destination: ProjectRoot.Destination<*>) {
		destinations.value = ChildStack(configuration = destination.toString(), instance = destination)
	}

	private fun showDetail(detail: StoryEditor.ChildDestination.Detail) {
		details.value = ChildStack(configuration = detail.toString(), instance = detail)
	}

	@Test
	fun `each destination counts as its screen`() {
		watchTrainingVisits(root, visits::add)
		show(ProjectRoot.Destination.NotesDestination(fake<Notes>()))
		show(ProjectRoot.Destination.EncyclopediaDestination(fake<Encyclopedia>()))
		show(ProjectRoot.Destination.TimeLineDestination(fake<TimeLine>()))
		show(home)
		assertEquals(listOf(TrainingScreen.Notes, TrainingScreen.Encyclopedia, TrainingScreen.Timeline), visits)
	}

	@Test
	fun `the scene editor counts once a scene is open in it`() {
		watchTrainingVisits(root, visits::add)
		show(editor)
		showDetail(StoryEditor.ChildDestination.Detail.DraftsDestination(fake<DraftsList>()))
		assertEquals(emptyList(), visits)
		showDetail(StoryEditor.ChildDestination.Detail.EditorDestination(fake<SceneEditor>()))
		assertEquals(listOf(TrainingScreen.SceneEditor), visits)
	}

	@Test
	fun `nothing counts once the watch is cancelled`() {
		watchTrainingVisits(root, visits::add).cancel()
		show(ProjectRoot.Destination.NotesDestination(fake<Notes>()))
		assertEquals(emptyList(), visits)
	}
}
