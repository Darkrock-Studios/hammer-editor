package com.darkrockstudios.apps.hammer.common.components.storyeditor

import com.arkivanov.decompose.ComponentContext
import com.arkivanov.decompose.router.slot.ChildSlot
import com.arkivanov.decompose.router.slot.SlotNavigation
import com.arkivanov.decompose.router.slot.activate
import com.arkivanov.decompose.router.slot.childSlot
import com.arkivanov.decompose.router.stack.ChildStack
import com.arkivanov.decompose.value.MutableValue
import com.arkivanov.decompose.value.Value
import com.arkivanov.decompose.value.getAndUpdate
import com.arkivanov.decompose.value.subscribe
import com.darkrockstudios.apps.hammer.common.components.ProjectComponentBase
import com.darkrockstudios.apps.hammer.common.components.actions.ActionHandler
import com.darkrockstudios.apps.hammer.common.components.actions.ActionLayer
import com.darkrockstudios.apps.hammer.common.components.actions.ActionRegistrar
import com.darkrockstudios.apps.hammer.common.components.actions.HammerActions
import com.darkrockstudios.apps.hammer.common.components.actions.registerOverlayWhile
import com.darkrockstudios.apps.hammer.common.components.actions.registerWhileStarted
import com.darkrockstudios.apps.hammer.common.components.actions.stepAction
import com.darkrockstudios.apps.hammer.common.components.projectroot.CloseConfirm
import com.darkrockstudios.apps.hammer.common.components.storyeditor.outlineoverview.OutlineOverviewComponent
import com.darkrockstudios.apps.hammer.common.data.*
import com.darkrockstudios.apps.hammer.common.data.tree.ImmutableTree
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryDef
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneEditorService
import io.github.aakira.napier.Napier
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow

class StoryEditorComponent(
	componentContext: ComponentContext,
	projectDef: ProjectDef,
	private val actions: ActionRegistrar,
	showFocusMode: (SceneItem) -> Unit,
	showEntry: (EntryDef) -> Unit,
	showGlobalSearchForTag: (String) -> Unit,
	showTimelineEvent: (eventId: Int) -> Unit,
) : ProjectComponentBase(projectDef, componentContext), StoryEditor {

	private val sceneEditor: SceneEditorService by projectInject()

	private val selectedSceneItemFlow = MutableSharedFlow<SceneItem?>(
		replay = 1,
		onBufferOverflow = BufferOverflow.DROP_OLDEST
	)

	private val _shouldCloseRoot = MutableSharedFlow<Boolean>(
		replay = 1,
		onBufferOverflow = BufferOverflow.DROP_OLDEST
	)
	override val shouldCloseRoot = _shouldCloseRoot

	private val detailsRouter =
		DetailsRouter(
			componentContext = this,
			projectDef = projectDef,
			selectedSceneItem = selectedSceneItemFlow,
			actions = actions,
			closeDetails = ::closeDetails,
			openFocusMode = showFocusMode,
			openEntry = showEntry,
			openGlobalSearchForTag = showGlobalSearchForTag,
			openTimelineEvent = showTimelineEvent,
		)

	private val listRouter =
		ListRouter(
			componentContext = this,
			projectDef = projectDef,
			selectedSceneItem = selectedSceneItemFlow,
			onSceneSelected = ::onSceneSelected,
			openSceneEditor = ::showScene,
			showOutlineOverview = ::showOutlineOverview,
			showReaderMode = { showReader(null) },
			actions = actions,
		)

	private val dialogNavigation = SlotNavigation<StoryEditor.DialogConfig>()
	private val dialogRouter = componentContext.childSlot(
		source = dialogNavigation,
		key = "dialogRouter",
		initialConfiguration = { StoryEditor.DialogConfig.None },
		handleBackButton = false,
		serializer = StoryEditor.DialogConfig.serializer(),
	) { config, componentContext ->
		createDialogChild(config, componentContext)
	}

	private fun createDialogChild(
		dialogConfig: StoryEditor.DialogConfig,
		componentContext: ComponentContext
	): StoryEditor.ChildDestination.DialogDestination {
		return when (dialogConfig) {
			StoryEditor.DialogConfig.None ->
				StoryEditor.ChildDestination.DialogDestination.None

			StoryEditor.DialogConfig.OutlineOverview ->
				StoryEditor.ChildDestination.DialogDestination.OutlineDestination(
					OutlineOverviewComponent(componentContext, projectDef, ::dismissDialog, ::showScene)
				)
		}
	}

	override val listRouterState: Value<ChildStack<*, StoryEditor.ChildDestination.List>> = listRouter.state
	override val detailsRouterState: Value<ChildStack<*, StoryEditor.ChildDestination.Detail>> = detailsRouter.state
	override val dialogState: Value<ChildSlot<*, StoryEditor.ChildDestination.DialogDestination>> = dialogRouter

	override fun isDetailShown(): Boolean {
		return detailsRouterState.value.active.instance !is StoryEditor.ChildDestination.Detail.None
	}

	private val _state = MutableValue(StoryEditor.State(projectDef))
	override val state: Value<StoryEditor.State> = _state

	init {
		actions.registerWhileStarted(
			lifecycle,
			ActionLayer.Module,
			mapOf(
				HammerActions.ItemNext.id to sceneStep { sceneAfter(it) },
				HammerActions.ItemPrev.id to sceneStep { sceneBefore(it) },
				HammerActions.StoryNextGroup.id to sceneStep { firstSceneOfNextGroup(it) },
				HammerActions.StoryPrevGroup.id to sceneStep { firstSceneOfPreviousGroup(it) },
				HammerActions.StoryToggleOutline.id to ActionHandler { toggleOutlineOverview() },
				HammerActions.StoryReadingMode.id to ActionHandler { toggleReadingMode() },
			),
		)
		actions.registerOverlayWhile(
			lifecycle,
			dialogRouter,
			mapOf(HammerActions.StoryToggleOutline.id to ActionHandler { toggleOutlineOverview() }),
		) { slot ->
			slot.child?.instance.let { it != null && it !is StoryEditor.ChildDestination.DialogDestination.None }
		}
	}

	/** Moves from the open scene editor to the scene [target] picks; not live without one to move to. */
	private fun sceneStep(target: ImmutableTree<SceneItem>.(sceneId: Int) -> SceneItem?): ActionHandler = stepAction(
		target = next@{
			val open = detailsRouter.state.value.active.configuration as? DetailsRouter.Config.SceneEditor
				?: return@next null
			sceneEditor.getSceneTree().target(open.sceneDef.id)
		},
		go = ::showScene,
	)

	private fun toggleOutlineOverview() {
		if (dialogState.value.child?.instance is StoryEditor.ChildDestination.DialogDestination.OutlineDestination) {
			dismissDialog()
		} else {
			showOutlineOverview()
		}
	}

	/** Leaves an open reader for the scene it is showing, or closes it when there is none to edit. */
	private fun toggleReadingMode() {
		val reader = detailsRouter.activeReader()
		if (reader == null) {
			showReader(null)
			return
		}
		reader.editScene()
		if (detailsRouter.activeReader() === reader) reader.close()
	}

	override fun closeDetails(): Boolean {
		return if (isMultiPaneMode() && detailsRouter.isShown()) {
			closeDetailsInMultipane()
			true
		} else if (detailsRouter.isShown()) {
			closeDetailsAndShowListInSinglepane()
			true
		} else {
			false
		}
	}

	private fun closeDetailsInMultipane() {
		detailsRouter.closeScene()
	}

	private fun closeDetailsAndShowListInSinglepane() {
		listRouter.show()
		detailsRouter.closeScene()
	}

	// While the reader is open the scene list is its table of contents.
	private fun onSceneSelected(sceneItem: SceneItem) {
		if (detailsRouter.activeReader() != null) {
			showReader(sceneItem)
		} else {
			showScene(sceneItem)
		}
	}

	override fun showScene(sceneItem: SceneItem) {
		detailsRouter.showScene(sceneItem)
		showDetailsPane()
	}

	override fun openScene(): SceneItem? = detailsRouter.openScene()

	override fun showReader(sceneItem: SceneItem?) {
		detailsRouter.showReader(sceneItem)
		showDetailsPane()
	}

	private fun showDetailsPane() {
		if (isMultiPaneMode()) {
			listRouter.show()
		} else {
			listRouter.moveToBackStack()
		}
	}

	override fun setMultiPane(isMultiPane: Boolean) {
		_state.getAndUpdate { it.copy(isMultiPane = isMultiPane) }

		if (isMultiPane) {
			switchToMultiPane()
		} else {
			switchToSinglePane()
		}
	}

	private fun switchToMultiPane() {
		listRouter.show()
	}

	private fun switchToSinglePane() {
		if (detailsRouter.isShown()) {
			listRouter.moveToBackStack()
		} else {
			listRouter.show()
		}
	}

	private fun isMultiPaneMode(): Boolean = _state.value.isMultiPane

	override fun hasUnsavedBuffers(): Boolean {
		return sceneEditor.hasDirtyBuffers()
	}

	override fun isAtRoot(): Boolean {
		return !isDetailShown()
	}

	override fun onBack() {
		if (!detailsRouter.isAtRoot()) {
			detailsRouter.onBack()
		} else {
			closeDetails()
		}
	}

	override suspend fun storeDirtyBuffers() {
		sceneEditor.storeAllBuffers()
	}

	override fun shouldConfirmClose() = emptySet<CloseConfirm>()

	override fun showOutlineOverview() {
		dialogNavigation.activate(StoryEditor.DialogConfig.OutlineOverview)
	}

	override fun dismissDialog() {
		dialogNavigation.activate(StoryEditor.DialogConfig.None)
	}

	override fun onCreate() {
		super.onCreate()

		detailsRouter.state.subscribe(lifecycle) {
			(it.active.configuration as? DetailsRouter.Config.SceneEditor)?.let { sceneEditor ->
				selectedSceneItemFlow.tryEmit(sceneEditor.sceneDef)
			}
			_shouldCloseRoot.tryEmit(!isDetailShown())
		}

		sceneEditor.subscribeToSceneUpdates(scope, ::onSceneTreeUpdate)
	}

	private fun onSceneTreeUpdate(sceneSummary: SceneSummary) {
		// If we've got a scene detail showing, and the tree updated,
		// see if the scene is no longer in the tree, that means it was
		// deleted, and we need to close the scene details
		if (detailsRouter.isShown()) {
			val sceneItem = when (val config = detailsRouter.state.value.active.configuration) {
				is DetailsRouter.Config.DraftCompare -> config.sceneDef
				is DetailsRouter.Config.DraftsList -> config.sceneDef
				is DetailsRouter.Config.SceneEditor -> config.sceneDef
				is DetailsRouter.Config.Reader -> null
				DetailsRouter.Config.None -> null
			}

			if (sceneItem != null) {
				val foundNode = sceneSummary.sceneTree.findBy { it.id == sceneItem.id }
				if (foundNode == null) {
					Napier.i { "Scene was deleted, closing Scene detail" }
					closeDetails()
				}
			}
		}
	}
}