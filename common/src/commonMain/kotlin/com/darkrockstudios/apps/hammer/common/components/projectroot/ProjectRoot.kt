package com.darkrockstudios.apps.hammer.common.components.projectroot

import com.arkivanov.decompose.router.slot.ChildSlot
import com.arkivanov.decompose.router.stack.ChildStack
import com.arkivanov.decompose.value.Value
import com.arkivanov.essenty.backhandler.BackHandlerOwner
import com.darkrockstudios.apps.hammer.*
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectTheme
import com.darkrockstudios.apps.hammer.common.AppCloseManager
import com.darkrockstudios.apps.hammer.common.components.ComponentToaster
import com.darkrockstudios.apps.hammer.common.components.actions.ActionRegistry
import com.darkrockstudios.apps.hammer.common.components.commandpalette.CheatSheet
import com.darkrockstudios.apps.hammer.common.components.commandpalette.CommandPalette
import com.darkrockstudios.apps.hammer.common.components.encyclopedia.Encyclopedia
import com.darkrockstudios.apps.hammer.common.components.globalsearch.GlobalSearch
import com.darkrockstudios.apps.hammer.common.components.images.ImageGallery
import com.darkrockstudios.apps.hammer.common.components.notes.Notes
import com.darkrockstudios.apps.hammer.common.components.projecthome.ProjectHome
import com.darkrockstudios.apps.hammer.common.components.projectsync.ProjectSynchronization
import com.darkrockstudios.apps.hammer.common.components.duplicateids.DuplicateIds
import com.darkrockstudios.apps.hammer.common.components.protocolmismatch.ProtocolMismatch
import com.darkrockstudios.apps.hammer.common.components.serverreauthentication.ServerReauthentication
import com.darkrockstudios.apps.hammer.common.components.storyeditor.StoryEditor
import com.darkrockstudios.apps.hammer.common.components.storyeditor.focusmode.FocusMode
import com.darkrockstudios.apps.hammer.common.components.timeline.TimeLine
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.dependencyinjection.HammerComponent
import org.jetbrains.compose.resources.StringResource

interface ProjectRoot : AppCloseManager, HammerComponent, BackHandlerOwner, ComponentToaster {
	fun onBack()
	val projectDef: ProjectDef

	/** Every project action; platform hosts dispatch key chords here. */
	val actions: ActionRegistry
	val routerState: Value<ChildStack<*, Destination<*>>>

	/** Keys of every destination still alive, including those kept below Home. */
	val liveDestinationKeys: Value<Set<String>>
	val modalRouterState: Value<ChildSlot<ProjectRootModalRouter.Config, ModalDestination>>

	/** The palette or cheat sheet; it shows over any modal. */
	val commandOverlayState: Value<ChildSlot<CommandOverlayRouter.Config, CommandOverlay>>
	val closeRequestHandlers: Value<Set<CloseConfirm>>
	val backEnabled: Value<Boolean>

	/** Observable form of [hasUnsavedBuffers]. */
	val unsavedBuffers: Value<Boolean>

	/**
	 * Whether a destination holds unsaved edits, as of the last navigation. Exact at Home, where
	 * the destinations kept below it are stopped and their edits cannot change.
	 */
	val unsavedEdits: Value<Boolean>
	val projectTheme: Value<ProjectThemeState>

	/** Ids of the plugins turned off for this project on this device. */
	val disabledPlugins: Value<Set<String>>
	val navRailState: Value<NavRailState>

	data class ProjectThemeState(val theme: ProjectTheme?)
	data class NavRailState(val expanded: Boolean)

	fun showEditor()
	fun showNotes()
	fun showEncyclopedia()
	fun showHome()
	fun showTimeLine()
	fun showDestination(type: DestinationTypes)
	fun toggleNavRailExpanded()
	fun isAtRoot(): Boolean

	fun showProjectSync()

	/**
	 * Gated sync entry point for server-linked projects: unsaved scenes and entity edits are
	 * confirmed through [closeRequestHandlers] first, then the sync modal opens.
	 */
	fun startProjectSync()
	fun dismissProjectSync()

	fun showGlobalSearch()
	fun showGlobalSearchForTag(tag: String)
	fun dismissGlobalSearch()

	fun showFocusMode(sceneItem: SceneItem)
	fun dismissFocusMode()

	/** Opens the image gallery to browse and manage the project's images. */
	fun showImageGallery()

	fun showCommandPalette()
	fun showCheatSheet()
	fun dismissCommandOverlay()

	/** Shows the item [link] names; false when the project has no such item. */
	suspend fun navigateToDeepLink(link: ProjectDeepLink): Boolean

	sealed class Destination<T : Router> : Router {
		abstract val component: T

		override fun isAtRoot(): Boolean {
			return (component as? Router)?.isAtRoot() ?: true
		}

		override fun shouldConfirmClose() = component.shouldConfirmClose()

		override fun discardUnsaved(item: CloseConfirm) = component.discardUnsaved(item)

		data class EditorDestination(override val component: StoryEditor) : Destination<StoryEditor>()

		data class NotesDestination(override val component: Notes) : Destination<Notes>()

		data class EncyclopediaDestination(override val component: Encyclopedia) : Destination<Encyclopedia>()

		data class TimeLineDestination(override val component: TimeLine) : Destination<TimeLine>()

		data class HomeDestination(override val component: ProjectHome) : Destination<ProjectHome>()

		fun getLocationType(): DestinationTypes {
			return when (this) {
				is EditorDestination -> DestinationTypes.Editor
				is EncyclopediaDestination -> DestinationTypes.Encyclopedia
				is NotesDestination -> DestinationTypes.Notes
				is TimeLineDestination -> DestinationTypes.TimeLine
				is HomeDestination -> DestinationTypes.Home
			}
		}
	}

	sealed class ModalDestination {
		data object None : ModalDestination()

		data class ProjectSync(val component: ProjectSynchronization) : ModalDestination()

		data class ServerReauth(val component: ServerReauthentication) : ModalDestination()

		data class GlobalSearchModal(val component: GlobalSearch) : ModalDestination()

		data class FocusModeModal(val component: FocusMode) : ModalDestination()

		data class ProtocolMismatchModal(val component: ProtocolMismatch) : ModalDestination()

		data class DuplicateIdsModal(val component: DuplicateIds) : ModalDestination()

		data class ImageGalleryModal(val component: ImageGallery) : ModalDestination()
	}

	sealed class CommandOverlay {
		data object None : CommandOverlay()

		data class PaletteOverlay(val component: CommandPalette) : CommandOverlay()

		data class CheatSheetOverlay(val component: CheatSheet) : CommandOverlay()
	}

	enum class DestinationTypes(val text: StringResource, val shortText: StringResource) {
		Home(Res.string.project_nav_home, Res.string.project_nav_home_short),
		Editor(Res.string.project_nav_scene_editor, Res.string.project_nav_scene_editor_short),
		Notes(Res.string.project_nav_notes, Res.string.project_nav_notes_short),
		Encyclopedia(Res.string.project_nav_encyclopedia, Res.string.project_nav_encyclopedia_short),
		TimeLine(Res.string.project_nav_time_line, Res.string.project_nav_time_line_short),
	}

	fun closeRequestDealtWith(item: CloseConfirm)
	fun requestClose()
	fun cancelCloseRequest()

	/** Drops the unsaved work behind [item] so a following sync or close cannot persist it. */
	suspend fun discardUnsaved(item: CloseConfirm)
}