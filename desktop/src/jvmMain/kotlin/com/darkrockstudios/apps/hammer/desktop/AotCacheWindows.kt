package com.darkrockstudios.apps.hammer.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import com.arkivanov.decompose.Cancellation
import com.darkrockstudios.apps.hammer.common.components.projectroot.ProjectRoot
import com.darkrockstudios.apps.hammer.common.components.storyeditor.StoryEditor

/** Tells the AOT cache this launch got as far as drawing a window, once this one has drawn its first frame. */
@Composable
internal fun ConfirmAotCacheLaunch() {
	LaunchedEffect(Unit) {
		// A frame starts only after the one before it is drawn.
		withFrameNanos { }
		withFrameNanos { }
		confirmAotCacheLaunch()
	}
}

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
