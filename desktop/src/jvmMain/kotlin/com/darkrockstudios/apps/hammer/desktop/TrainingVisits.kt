package com.darkrockstudios.apps.hammer.desktop

import com.arkivanov.decompose.Cancellation
import com.darkrockstudios.apps.hammer.common.components.projectroot.ProjectRoot
import com.darkrockstudios.apps.hammer.common.components.storyeditor.StoryEditor

/** Reports each [TrainingScreen] that [root]'s window shows. */
internal fun watchTrainingVisits(root: ProjectRoot, record: (TrainingScreen) -> Unit = ::recordTrainingVisit): Cancellation {
	var details: Cancellation? = null
	val destinations = root.routerState.subscribe { stack ->
		details?.cancel()
		details = null
		when (val destination = stack.active.instance) {
			is ProjectRoot.Destination.EditorDestination -> details = destination.component.detailsRouterState.subscribe {
				if (it.active.instance is StoryEditor.ChildDestination.Detail.EditorDestination) record(TrainingScreen.SceneEditor)
			}
			is ProjectRoot.Destination.NotesDestination -> record(TrainingScreen.Notes)
			is ProjectRoot.Destination.EncyclopediaDestination -> record(TrainingScreen.Encyclopedia)
			is ProjectRoot.Destination.TimeLineDestination -> record(TrainingScreen.Timeline)
			is ProjectRoot.Destination.HomeDestination -> Unit
		}
	}
	return Cancellation {
		destinations.cancel()
		details?.cancel()
	}
}
