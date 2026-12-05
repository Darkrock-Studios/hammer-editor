package com.darkrockstudios.apps.hammer.common.components.storyeditor

import com.arkivanov.decompose.ComponentContext
import com.arkivanov.decompose.router.stack.*
import com.arkivanov.decompose.value.Value
import com.darkrockstudios.apps.hammer.common.components.actions.ActionRegistrar
import com.darkrockstudios.apps.hammer.common.components.storyeditor.drafts.DraftCompare
import com.darkrockstudios.apps.hammer.common.components.storyeditor.drafts.DraftCompareComponent
import com.darkrockstudios.apps.hammer.common.components.storyeditor.drafts.DraftsList
import com.darkrockstudios.apps.hammer.common.components.storyeditor.drafts.DraftsListComponent
import com.darkrockstudios.apps.hammer.common.components.storyeditor.readermode.ReaderMode
import com.darkrockstudios.apps.hammer.common.components.storyeditor.readermode.ReaderModeComponent
import com.darkrockstudios.apps.hammer.common.components.storyeditor.sceneeditor.SceneEditor
import com.darkrockstudios.apps.hammer.common.components.storyeditor.sceneeditor.SceneEditorComponent
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.drafts.DraftDef
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryDef
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.serialization.Serializable

internal class DetailsRouter(
	componentContext: ComponentContext,
	private val projectDef: ProjectDef,
	private val selectedSceneItem: MutableSharedFlow<SceneItem?>,
	private val actions: ActionRegistrar,
	private val closeDetails: () -> Unit,
	private val openFocusMode: (SceneItem) -> Unit,
	private val openEntry: (EntryDef) -> Unit,
	private val openGlobalSearchForTag: (String) -> Unit,
	private val openTimelineEvent: (eventId: Int) -> Unit,
) {

	private val navigation = StackNavigation<Config>()

	private val stack = componentContext.childStack(
		source = navigation,
		initialConfiguration = Config.None,
		key = "DetailsRouter",
		childFactory = ::createChild,
		serializer = Config.serializer(),
	)

	val state: Value<ChildStack<Config, StoryEditor.ChildDestination.Detail>>
		get() = stack

	private fun createChild(
		config: Config,
		componentContext: ComponentContext
	): StoryEditor.ChildDestination.Detail =
		when (config) {
			is Config.None -> StoryEditor.ChildDestination.Detail.None
			is Config.SceneEditor -> StoryEditor.ChildDestination.Detail.EditorDestination(
				sceneEditor(componentContext = componentContext, sceneDef = config.sceneDef)
			)

			is Config.DraftsList -> StoryEditor.ChildDestination.Detail.DraftsDestination(
				draftsList(componentContext = componentContext, sceneDef = config.sceneDef)
			)

			is Config.DraftCompare -> StoryEditor.ChildDestination.Detail.DraftCompareDestination(
				draftCompare(
					componentContext = componentContext,
					sceneDef = config.sceneDef,
					draftDef = config.draftDef
				)
			)

			is Config.Reader -> StoryEditor.ChildDestination.Detail.ReaderDestination(
				readerMode(componentContext = componentContext, sceneDef = config.sceneDef)
			)
		}

	private fun sceneEditor(componentContext: ComponentContext, sceneDef: SceneItem): SceneEditor =
		SceneEditorComponent(
			componentContext = componentContext,
			originalSceneItem = sceneDef,
			actions = actions,
			closeSceneEditor = closeDetails,
			showDraftsList = ::showDraftsList,
			showFocusMode = openFocusMode,
			showReader = ::showReader,
			showEntry = openEntry,
			showGlobalSearchForTag = openGlobalSearchForTag,
			showTimelineEvent = openTimelineEvent,
		)

	private fun draftsList(componentContext: ComponentContext, sceneDef: SceneItem): DraftsList =
		DraftsListComponent(
			componentContext = componentContext,
			sceneItem = sceneDef,
			closeDrafts = ::closeDrafts,
			compareDraft = ::compareDraft
		)

	private fun draftCompare(
		componentContext: ComponentContext,
		sceneDef: SceneItem,
		draftDef: DraftDef
	): DraftCompare =
		DraftCompareComponent(
			componentContext = componentContext,
			sceneItem = sceneDef,
			draftDef = draftDef,
			cancelCompare = ::cancelDraftCompare,
			backToEditor = ::backToEditor
		)

	private fun readerMode(componentContext: ComponentContext, sceneDef: SceneItem?): ReaderMode =
		ReaderModeComponent(
			componentContext = componentContext,
			projectDef = projectDef,
			initialScene = sceneDef,
			closeReader = closeDetails,
			openSceneEditor = ::showScene,
			onSceneInView = { selectedSceneItem.tryEmit(it) },
		)

	fun activeReader(): ReaderMode? =
		(stack.value.active.instance as? StoryEditor.ChildDestination.Detail.ReaderDestination)?.component

	// An open reader is reused: its config holds only the scene it was opened at.
	fun showReader(sceneDef: SceneItem?) {
		val reader = activeReader()
		if (reader != null) {
			sceneDef?.let(reader::showScene)
			return
		}

		navigation.navigate(
			transformer = { stack ->
				stack.dropLastWhile { it !is Config.None }
					.plus(Config.Reader(sceneDef = sceneDef))
			},
			onComplete = { _, _ -> }
		)
	}

	fun showScene(sceneDef: SceneItem) {
		val top = stack.value.active.configuration
		if (top is Config.SceneEditor && top.sceneDef.id == sceneDef.id) return

		navigation.navigate(
			transformer = { stack ->
				stack.dropLastWhile { it !is Config.None }
					.plus(
						Config.SceneEditor(
							sceneDef = sceneDef
						)
					)
			},
			onComplete = { _, _ -> }
		)
	}

	private fun showDraftsList(sceneDef: SceneItem) {
		navigation.push(
			Config.DraftsList(
				sceneDef = sceneDef
			)
		)
	}

	private fun compareDraft(sceneDef: SceneItem, draftDef: DraftDef) {
		navigation.push(
			Config.DraftCompare(
				sceneDef = sceneDef,
				draftDef = draftDef
			)
		)
	}

	private fun closeDrafts() {
		navigation.popWhile { it is Config.DraftsList }
	}

	private fun cancelDraftCompare() {
		navigation.popWhile { it is Config.DraftCompare }
	}

	private fun backToEditor() {
		navigation.popWhile { it !is Config.SceneEditor }
	}

	fun onBack() {
		navigation.pop()
	}

	fun isAtRoot(): Boolean {
		return stack.active.configuration is Config.SceneEditor ||
				stack.active.configuration is Config.Reader ||
				stack.active.configuration is Config.None
	}

	fun closeScene() {
		navigation.popWhile { it !is Config.None }
		selectedSceneItem.tryEmit(null)
	}

	fun openScene(): SceneItem? =
		stack.value.items.firstNotNullOfOrNull { (it.configuration as? Config.SceneEditor)?.sceneDef }

	fun isShown(): Boolean =
		when (stack.value.active.configuration) {
			is Config.None -> false
			else -> true
		}

	@Serializable
	sealed class Config {
		@Serializable
		data object None : Config()

		@Serializable
		data class SceneEditor(val sceneDef: SceneItem) : Config()

		@Serializable
		data class DraftsList(val sceneDef: SceneItem) : Config()

		@Serializable
		data class DraftCompare(val sceneDef: SceneItem, val draftDef: DraftDef) : Config()

		@Serializable
		data class Reader(val sceneDef: SceneItem?) : Config()
	}
}