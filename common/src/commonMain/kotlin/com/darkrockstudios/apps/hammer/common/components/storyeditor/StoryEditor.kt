package com.darkrockstudios.apps.hammer.common.components.storyeditor

import com.arkivanov.decompose.router.slot.ChildSlot
import com.arkivanov.decompose.router.stack.ChildStack
import com.arkivanov.decompose.value.Value
import com.arkivanov.essenty.backhandler.BackHandlerOwner
import com.darkrockstudios.apps.hammer.common.AppCloseManager
import com.darkrockstudios.apps.hammer.common.components.projectroot.Router
import com.darkrockstudios.apps.hammer.common.components.storyeditor.drafts.DraftCompare
import com.darkrockstudios.apps.hammer.common.components.storyeditor.drafts.DraftsList
import com.darkrockstudios.apps.hammer.common.components.storyeditor.outlineoverview.OutlineOverview
import com.darkrockstudios.apps.hammer.common.components.storyeditor.readermode.ReaderMode
import com.darkrockstudios.apps.hammer.common.components.storyeditor.sceneeditor.SceneEditor
import com.darkrockstudios.apps.hammer.common.components.storyeditor.scenelist.SceneList
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.dependencyinjection.HammerComponent
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.serialization.Serializable

interface StoryEditor : AppCloseManager, Router, HammerComponent, BackHandlerOwner {
	fun onBack()
	val listRouterState: Value<ChildStack<*, ChildDestination.List>>
	val detailsRouterState: Value<ChildStack<*, ChildDestination.Detail>>
	val dialogState: Value<ChildSlot<*, ChildDestination.DialogDestination>>

	data class State(
		val projectDef: ProjectDef,
		val isMultiPane: Boolean = false
	)

	val state: Value<State>

	val shouldCloseRoot: SharedFlow<Boolean>

	fun isDetailShown(): Boolean

	fun setMultiPane(isMultiPane: Boolean)
	fun closeDetails(): Boolean
	fun showScene(sceneItem: SceneItem)

	/** The scene in the scene editor, including when its drafts are open over it. */
	fun openScene(): SceneItem?

	/** Opens the reader at [sceneItem], or at the start of the story when null. */
	fun showReader(sceneItem: SceneItem?)

	sealed class ChildDestination {
		sealed class List : ChildDestination() {
			data class Scenes(val component: SceneList) : List()
			data object None : List()
		}

		sealed class Detail : ChildDestination() {
			data class EditorDestination(val component: SceneEditor) : Detail()
			data class DraftsDestination(val component: DraftsList) : Detail()
			data class DraftCompareDestination(val component: DraftCompare) : Detail()
			data class ReaderDestination(val component: ReaderMode) : Detail()
			data object None : Detail()
		}

		sealed class DialogDestination : ChildDestination() {
			data class OutlineDestination(val component: OutlineOverview) : DialogDestination()
			data object None : DialogDestination()
		}
	}

	@Serializable
	sealed class DialogConfig {
		@Serializable
		data object None : DialogConfig()

		@Serializable
		data object OutlineOverview : DialogConfig()
	}

	fun showOutlineOverview()
	fun dismissDialog()
}