package com.darkrockstudios.apps.hammer.common.components.projectroot

import com.arkivanov.decompose.ComponentContext
import com.arkivanov.decompose.router.stack.*
import com.arkivanov.decompose.value.Value
import com.arkivanov.decompose.value.operator.map
import com.darkrockstudios.apps.hammer.common.components.encyclopedia.Encyclopedia
import com.darkrockstudios.apps.hammer.common.components.encyclopedia.EncyclopediaComponent
import com.darkrockstudios.apps.hammer.common.components.actions.ActionRegistrar
import com.darkrockstudios.apps.hammer.common.components.notes.Notes
import com.darkrockstudios.apps.hammer.common.components.notes.NotesComponent
import com.darkrockstudios.apps.hammer.common.components.projecthome.ProjectHome
import com.darkrockstudios.apps.hammer.common.components.projecthome.ProjectHomeComponent
import com.darkrockstudios.apps.hammer.common.components.storyeditor.StoryEditor
import com.darkrockstudios.apps.hammer.common.components.storyeditor.StoryEditorComponent
import com.darkrockstudios.apps.hammer.common.components.timeline.TimeLine
import com.darkrockstudios.apps.hammer.common.components.timeline.TimeLineComponent
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryDef
import com.darkrockstudios.apps.hammer.common.data.globalsettings.InitialProjectScreen
import io.github.aakira.napier.Napier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlin.coroutines.CoroutineContext

internal class ProjectRootRouter(
	componentContext: ComponentContext,
	private val projectDef: ProjectDef,
	private val actions: ActionRegistrar,
	private val updateShouldClose: () -> Unit,
	private val requestProjectSync: () -> Unit,
	private val showGlobalSearch: () -> Unit,
	private val onShowGlobalSearchForTag: (String) -> Unit,
	private val showImageGallery: () -> Unit,
	private val showFocusMode: (SceneItem) -> Unit,
	private val showEntry: (EntryDef) -> Unit,
	private val showScene: (SceneItem) -> Unit,
	private val showTimelineSettings: (timelineId: String) -> Unit,
	private val showTimelineEvent: (eventId: Int) -> Unit,
	private val onCloseProject: (() -> Unit),
	private val scope: CoroutineScope,
	private val dispatcherMain: CoroutineContext,
	initialScreen: InitialProjectScreen = InitialProjectScreen.Home,
) : Router {

	private val navigation = StackNavigation<Config>()

	private val fullStack: Value<ChildStack<Config, ProjectRoot.Destination<*>>> =
		componentContext.childStack(
			source = navigation,
			initialStack = {
				when (initialScreen) {
					InitialProjectScreen.Home -> listOf(Config.HomeConfig(projectDef))
					InitialProjectScreen.Editor -> listOf(
						Config.HomeConfig(projectDef),
						Config.EditorConfig(projectDef = projectDef),
					)
				}
			},
			key = "ProjectRootRouter",
			childFactory = ::createChild,
			serializer = Config.serializer()
		)

	// Destinations left for Home stay below it, so they return as they were left; Back stops at Home.
	val state: Value<ChildStack<Config, ProjectRoot.Destination<*>>> = fullStack.map { stack ->
		val home = stack.backStack.indexOfLast { it.configuration is Config.HomeConfig }
		stack.copy(backStack = if (home < 0) emptyList() else stack.backStack.drop(home))
	}

	val liveDestinationKeys: Value<Set<String>> = fullStack.map { stack -> stack.items.mapTo(HashSet()) { it.key } }

	private fun createChild(
		config: Config,
		componentContext: ComponentContext
	): ProjectRoot.Destination<*> =
		when (config) {
			is Config.EditorConfig -> ProjectRoot.Destination.EditorDestination(
				editorComponent(config, componentContext)
			)

			is Config.NotesConfig -> ProjectRoot.Destination.NotesDestination(
				notes(config, componentContext)
			)

			is Config.EncyclopediaConfig -> ProjectRoot.Destination.EncyclopediaDestination(
				encyclopedia(config, componentContext)
			)

			is Config.TimeLineConfig -> ProjectRoot.Destination.TimeLineDestination(
				timeLine(config, componentContext)
			)

			is Config.HomeConfig -> ProjectRoot.Destination.HomeDestination(
				home(config, componentContext)
			)
		}

	private fun editorComponent(config: Config.EditorConfig, componentContext: ComponentContext): StoryEditor {
		val editor = StoryEditorComponent(
			componentContext = componentContext,
			projectDef = config.projectDef,
			actions = actions,
			showFocusMode = showFocusMode,
			showEntry = showEntry,
			showGlobalSearchForTag = onShowGlobalSearchForTag,
			showTimelineEvent = showTimelineEvent,
		)

		scope.launch {
			editor.shouldCloseRoot.collect {
				withContext(dispatcherMain) {
					updateShouldClose()
				}
			}
		}

		return editor
	}

	private fun notes(config: Config.NotesConfig, componentContext: ComponentContext): Notes {
		Napier.d("create notes")
		return NotesComponent(
			componentContext = componentContext,
			projectDef = config.projectDef,
			updateShouldClose = updateShouldClose,
			actions = actions,
			onShowGlobalSearchForTag = onShowGlobalSearchForTag,
		)
	}

	private fun encyclopedia(config: Config.EncyclopediaConfig, componentContext: ComponentContext): Encyclopedia {
		return EncyclopediaComponent(
			componentContext = componentContext,
			projectDef = config.projectDef,
			updateShouldClose = updateShouldClose,
			actions = actions,
			showScene = showScene,
			onShowGlobalSearchForTag = onShowGlobalSearchForTag,
			showTimelineEvent = showTimelineEvent,
		)
	}

	private fun timeLine(config: Config.TimeLineConfig, componentContext: ComponentContext): TimeLine {
		return TimeLineComponent(
			componentContext = componentContext,
			projectDef = config.projectDef,
			updateShouldClose = updateShouldClose,
			actions = actions,
			onShowGlobalSearchForTag = onShowGlobalSearchForTag,
			onShowScene = showScene,
			onShowEntry = showEntry,
			onShowTimelineSettings = showTimelineSettings,
		)
	}

	private fun home(config: Config.HomeConfig, componentContext: ComponentContext): ProjectHome {
		return ProjectHomeComponent(
			componentContext = componentContext,
			projectDef = config.projectDef,
			requestProjectSync = requestProjectSync,
			onShowGlobalSearch = showGlobalSearch,
			onShowGlobalSearchForTag = onShowGlobalSearchForTag,
			onShowImageGallery = showImageGallery,
			onShowScene = showScene,
			onShowEntry = showEntry,
			onCloseProject = onCloseProject,
			updateShouldClose = updateShouldClose,
		)
	}


	fun showEditor() {
		navigation.bringToFront(Config.EditorConfig(projectDef = projectDef))
	}

	fun showNotes() {
		navigation.bringToFront(Config.NotesConfig(projectDef = projectDef))
		Napier.d("notes brought to front")
	}

	fun showEncyclopedia() {
		navigation.bringToFront(Config.EncyclopediaConfig(projectDef = projectDef))
	}

	fun showTimeLine() {
		navigation.bringToFront(Config.TimeLineConfig(projectDef = projectDef))
	}

	fun showHome() {
		navigation.bringToFront(Config.HomeConfig(projectDef = projectDef))
	}

	override fun isAtRoot(): Boolean {
		return state.value.active.configuration is Config.HomeConfig
	}

	override fun shouldConfirmClose(): Set<CloseConfirm> {
		return fullStack.value.items.flatMap {
			it.instance.shouldConfirmClose()
		}.toSet()
	}

	override fun discardUnsaved(item: CloseConfirm) {
		fullStack.value.items.forEach { it.instance.discardUnsaved(item) }
	}

	fun onBack() {
		if (!isAtRoot()) navigation.pop()
	}

	init {
		navigation.subscribe { updateShouldClose() }
	}

	@Serializable
	sealed class Config {
		@Serializable
		data class EditorConfig(val projectDef: ProjectDef) : Config()

		@Serializable
		data class NotesConfig(val projectDef: ProjectDef) : Config()

		@Serializable
		data class EncyclopediaConfig(val projectDef: ProjectDef) : Config()

		@Serializable
		data class TimeLineConfig(val projectDef: ProjectDef) : Config()

		@Serializable
		data class HomeConfig(val projectDef: ProjectDef) : Config()
	}
}