package com.darkrockstudios.apps.hammer.android.preview

import com.darkrockstudios.apps.hammer.common.components.nux.NoScreenTips
import com.darkrockstudios.apps.hammer.common.components.nux.ScreenTipsHost
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.arkivanov.decompose.Child.Created
import com.arkivanov.decompose.router.slot.ChildSlot
import com.arkivanov.decompose.router.stack.ChildStack
import com.arkivanov.decompose.value.MutableValue
import com.arkivanov.decompose.value.Value
import com.arkivanov.essenty.backhandler.BackCallback
import com.arkivanov.essenty.backhandler.BackHandler
import com.darkrockstudios.apps.hammer.common.components.ToastMessage
import com.darkrockstudios.apps.hammer.common.components.projectselection.MoveTarget
import com.darkrockstudios.apps.hammer.common.components.projectselection.ProjectSelection
import com.darkrockstudios.apps.hammer.common.components.projectselection.ProjectSelection.Config
import com.darkrockstudios.apps.hammer.common.components.projectselection.ProjectSelection.Destination
import com.darkrockstudios.apps.hammer.common.components.projectselection.projectslist.ProjectListModalRouter
import com.darkrockstudios.apps.hammer.common.components.projectselection.projectslist.ProjectsList
import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.ProjectMetadata
import com.darkrockstudios.apps.hammer.base.http.storyideas.StoryIdea
import com.darkrockstudios.apps.hammer.common.data.ImportOptions
import com.darkrockstudios.apps.hammer.common.data.appupdate.AppUpdateState
import com.darkrockstudios.apps.hammer.common.data.Msg
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.GroupDef
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import com.darkrockstudios.apps.hammer.common.projectselection.ProjectSelectScaffold
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import org.jetbrains.compose.resources.StringResource


val projectListComponent: ProjectsList = object : ProjectsList, ScreenTipsHost by NoScreenTips {
	override val state: Value<ProjectsList.State> =
		MutableValue(
			ProjectsList.State(
				projectsPath = HPath("/", "root", true),
				loaded = true,
			)
		)
	override val modalRouterState: Value<ChildSlot<ProjectListModalRouter.Config, ProjectsList.ModalDestination>>
		get() = MutableValue(ChildSlot(null))

	override fun loadProjectList() {}
	override fun selectProject(projectDef: ProjectDef) {}
	override fun showCreate(parent: GroupDef?) {}
	override fun hideCreate() {}
	override fun createProject(projectName: String, parent: GroupDef?) {}
	override fun beginProjectImport() {}
	override fun cancelImportFilePicker() {}
	override fun selectImportFile(name: String, content: ByteArray) {}
	override fun updateImportProjectName(name: String) {}
	override fun updateImportOptions(options: ImportOptions) {}
	override fun cancelImportDialog() {}
	override suspend fun confirmImportDialog() {}
	override fun deleteProject(projectDef: ProjectDef, alsoDeleteOnServer: Boolean) {}
	override fun leaveProject(projectDef: ProjectDef) {}
	override fun renameProject(projectDef: ProjectDef, newName: String) {}
	override fun setProjectSync(projectDef: ProjectDef, enabled: Boolean) {}
	override fun confirmProjectSyncOff(projectDef: ProjectDef) {}
	override fun dismissProjectSyncOff() {}
	override fun syncProjects(callback: (Boolean) -> Unit) {}
	override fun showProjectsSync() {}
	override fun hideProjectsSync() {}
	override fun cancelProjectsSync() {}
	override fun resolveIdeaConflict(resolution: StoryIdea?) {}
	override suspend fun loadProjectMetadata(projectDef: ProjectDef): ProjectMetadata? = null
	override fun onProjectNameUpdate(newProjectName: String) {}
	override fun showProjectRename(projectDef: ProjectDef) {}
	override fun dismissProjectRename() {}
	override fun showProjectDelete(projectDef: ProjectDef) {}
	override fun dismissProjectDelete() {}
	override fun moveProject(projectDef: ProjectDef, target: GroupDef?) {}
	override fun createGroup(name: String, parent: GroupDef?, description: String?) {}
	override fun renameGroup(groupDef: GroupDef, newName: String) {}
	override fun moveGroup(groupDef: GroupDef, newParent: GroupDef?) {}
	override fun deleteGroup(groupDef: GroupDef) {}
	override fun toggleGroupCollapsed(groupDef: GroupDef) {}
	override fun updateGroupDescription(groupDef: GroupDef, description: String?) {}
	override fun showGroupCreate(parent: GroupDef?) {}
	override fun showGroupRename(groupDef: GroupDef) {}
	override fun showGroupDelete(groupDef: GroupDef) {}
	override fun showGroupDescription(groupDef: GroupDef) {}
	override fun showMoveToGroup(target: MoveTarget) {}
	override fun dismissGroupModal() {}
	override fun retryUnreadableProjects() {}
	override fun dismissUnreadableProjects() {}

	override val toast = MutableSharedFlow<ToastMessage>()
	override fun showToast(scope: CoroutineScope, message: StringResource, vararg params: Any) {}
	override fun showToast(scope: CoroutineScope, message: String) {}
	override fun showToast(scope: CoroutineScope, message: Msg) {}
	override suspend fun showToast(message: StringResource, vararg params: Any) {}
	override suspend fun showToast(message: String) {}
	override suspend fun showToast(message: Msg) {}
}

val dummyBackHandler = object : BackHandler {
	override fun isRegistered(callback: BackCallback) = false
	override fun register(callback: BackCallback) {}
	override fun unregister(callback: BackCallback) {}
}

val component = object : ProjectSelection {
	override val stack: Value<ChildStack<Config, Destination>> =
		MutableValue<ChildStack<Config, Destination>>(
			ChildStack(
				Created(
					configuration = Config.ProjectsList,
					instance = Destination.ProjectsListDestination(projectListComponent)
				)
			)
		)

	override val navRailState: Value<ProjectSelection.NavRailState> =
		MutableValue(ProjectSelection.NavRailState(expanded = false))

	override val changelog: Value<ProjectSelection.ChangelogState> =
		MutableValue(ProjectSelection.ChangelogState())

	override val appUpdate: Value<AppUpdateState> = MutableValue(AppUpdateState.Unsupported)

	override val introStage: Value<ProjectSelection.IntroStage> = MutableValue(ProjectSelection.IntroStage.Done)

	override fun isAtRoot() = false
	override fun onBack() {}
	override fun showLocation(location: ProjectSelection.Locations) {}
	override fun toggleNavRailExpanded() {}
	override fun openLatestRelease() {}
	override fun dismissChangelog() {}
	override fun showChangelog() {}
	override fun updateApp() {}
	override fun dismissUpdate() {}
	override val backHandler = dummyBackHandler
}

@Preview
@Composable
private fun ProjectSelectActivityPreview() {
	ProjectSelectScaffold(component)
}
