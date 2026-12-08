package com.darkrockstudios.apps.hammer.common.components.projectselection.projectslist

import com.darkrockstudios.apps.hammer.common.components.nux.screenTips
import com.darkrockstudios.apps.hammer.common.data.nux.NuxHint
import com.darkrockstudios.apps.hammer.common.data.nux.NuxRepository
import com.arkivanov.decompose.ComponentContext
import com.arkivanov.decompose.value.Value
import com.arkivanov.decompose.value.getAndUpdate
import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.common.components.ComponentToaster
import com.darkrockstudios.apps.hammer.common.components.ComponentToasterImpl
import com.darkrockstudios.apps.hammer.common.components.SavableComponent
import com.darkrockstudios.apps.hammer.common.components.projecthome.ImportStoryUseCase
import com.darkrockstudios.apps.hammer.common.components.projectselection.GroupData
import com.darkrockstudios.apps.hammer.common.components.projectselection.MoveTarget
import com.darkrockstudios.apps.hammer.common.components.projectselection.ProjectData
import com.darkrockstudios.apps.hammer.common.components.savableState
import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.Info
import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.ProjectMetadata
import com.darkrockstudios.apps.hammer.common.data.CResult
import com.darkrockstudios.apps.hammer.common.data.ClientResult
import com.darkrockstudios.apps.hammer.common.data.ImportOptions
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.findImageFile
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.readImageFileStamp
import com.darkrockstudios.apps.hammer.common.data.importer.ImportPreview
import com.darkrockstudios.apps.hammer.common.data.importer.StoryImporterRegistry
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.migrator.DataMigrator
import com.darkrockstudios.apps.hammer.common.data.migrator.PROJECT_DATA_VERSION
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataConflictBroker
import com.darkrockstudios.apps.hammer.common.data.projectdata.readStoredProjectData
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.GroupDef
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsService
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.ProjectStatisticsCacheReader
import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.base.http.storyideas.StoryIdea
import com.darkrockstudios.apps.hammer.common.data.protocolmismatch.ProtocolMismatchRepository
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.AccountSyncLock
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.ClientAccountSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.ProjectSyncOutcome
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.ProjectSyncToggle
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.SyncAccountListener
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.SyncAccountUseCase
import com.darkrockstudios.apps.hammer.common.data.sync.ideassync.IdeaConflict
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogMessage
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.syncAccLogE
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.syncAccLogI
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.syncAccLogW
import com.darkrockstudios.apps.hammer.common.data.temporaryProjectTask
import com.darkrockstudios.apps.hammer.common.dependencyinjection.injectMainDispatcher
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.common.util.NetworkConnectivity
import com.darkrockstudios.apps.hammer.common.util.StrRes
import com.darkrockstudios.apps.hammer.common.util.lifecycleCoroutineScope
import com.darkrockstudios.apps.hammer.project_home_action_import_toast_failure
import com.darkrockstudios.apps.hammer.project_home_action_import_toast_success
import com.darkrockstudios.apps.hammer.projects_list_not_upgraded
import com.darkrockstudios.apps.hammer.projects_list_toast_delete_failed
import com.darkrockstudios.apps.hammer.projects_list_toast_leave_failed
import com.darkrockstudios.apps.hammer.projects_list_toast_sync_complete
import com.darkrockstudios.apps.hammer.projects_list_toast_sync_failed
import com.darkrockstudios.apps.hammer.sync_log_account_failed
import com.darkrockstudios.apps.hammer.sync_log_end_projects
import io.github.aakira.napier.Napier
import korlibs.datastructure.iterators.parallelMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.peanuuutz.tomlkt.Toml
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toPath
import org.koin.core.component.inject
import kotlin.coroutines.coroutineContext
import kotlin.time.Clock
import kotlin.time.Instant
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData as StoredData

class ProjectsListComponent(
	componentContext: ComponentContext,
	private val onProjectSelected: (projectDef: ProjectDef) -> Unit
) : ProjectsList,
	SavableComponent<ProjectsList.State>(componentContext),
	ComponentToaster by ComponentToasterImpl() {
	private val mainDispatcher by injectMainDispatcher()

	private val globalSettingsStore: GlobalSettingsStore by inject()
	private val projectsRepository: ProjectsRepository by inject()
	private val projectsSynchronizer: ClientAccountSynchronizer by inject()
	private val projectsService: ProjectsService by inject()
	private val syncToggle: ProjectSyncToggle by inject()
	private val syncAccountUseCase: SyncAccountUseCase by inject()
	private val protocolMismatchRepository: ProtocolMismatchRepository by inject()
	private val networkConnectivity: NetworkConnectivity by inject()
	private val statisticsCacheReader: ProjectStatisticsCacheReader by inject()
	private val importerRegistry: StoryImporterRegistry by inject()
	private val fileSystem: FileSystem by inject()
	private val toml: Toml by inject()
	private val strRes: StrRes by inject()
	private val nuxRepository: NuxRepository by inject()

	private val tips = screenTips(nuxRepository, TIPS, scope, mainDispatcher, TIPS_KEY)
	override val offeredHints = tips.offeredHints
	override fun dismissHint(hint: NuxHint) = tips.dismissHint(hint)
	override fun turnOffTips() = tips.turnOffTips()
	private val clock: Clock by inject()
	private val dataMigrator: DataMigrator by inject()
	private val accountSyncLock: AccountSyncLock by inject()

	private var loadProjectsJob: Job? = null
	private var syncProjectsJob: Job? = null
	private var importPreviewJob: Job? = null
	private val importPreviewLock = Mutex()
	private var syncScope: CoroutineScope? = null

	/** Raised by itself once, and again after each retry; a tap on an unreadable row raises it too. */
	private var unreadableDialogShown = false
	private var retryJob: Job? = null

	private val modalRouter = ProjectListModalRouter(
		componentContext = componentContext,
		onReauthSuccess = ::showProjectsSync,
	)
	override val modalRouterState = modalRouter.state

	private val _state by savableState {
		ProjectsList.State(
			projects = emptyList(),
			projectsPath = HPath(globalSettingsStore.globalSettings.projectsDirectory, "", true),
			isServerSynced = projectsSynchronizer.isServerSynchronized(),
		)
	}
	override val state: Value<ProjectsList.State> = _state
	override fun getStateSerializer() = ProjectsList.State.serializer()

	private fun watchSettingsUpdates() {
		scope.launch {
			globalSettingsStore.globalSettingsUpdates.collect { settings ->
				withContext(dispatcherMain) {
					val oldPath = state.value.projectsPath
					_state.getAndUpdate {
						val projectsPath = settings.projectsDirectory.toPath().toHPath()
						it.copy(
							projectsPath = projectsPath,
						)
					}

					if (oldPath.path != settings.projectsDirectory) {
						loadProjectList()
					}
				}
			}
		}

		scope.launch {
			globalSettingsStore.serverSettingsUpdates.collect { settings ->
				withContext(dispatcherMain) {
					_state.getAndUpdate {
						it.copy(
							isServerSynced = settings?.url != null,
						)
					}
				}
			}
		}
	}

	override fun onCreate() {
		super.onCreate()
		watchSettingsUpdates()
		initialProjectSync()
		watchProtocolMismatch()
		// A dialog held back by another one, such as the startup sync, shows once that one closes.
		modalRouterState.subscribe { slot ->
			if (slot.child?.instance is ProjectsList.ModalDestination.None) {
				scope.launch(mainDispatcher) { showUnreadableProjectsOnce(state.value.projects) }
			}
		}
	}

	private fun watchProtocolMismatch() {
		scope.launch {
			protocolMismatchRepository.mismatches.collect { info ->
				withContext(mainDispatcher) {
					modalRouter.showProtocolMismatch(info)
				}
			}
		}
	}

	override fun onResume() {
		super.onResume()
		loadProjectList()
	}

	private fun initialProjectSync() {
		scope.launch {
			globalSettingsStore.globalSettingsUpdates.first().let { settings ->
				if (
					projectsSynchronizer.isServerSynchronized() &&
					settings.automaticSyncing &&
					networkConnectivity.hasActiveConnection() &&
					projectsSynchronizer.initialSync.not()
				) {
					projectsSynchronizer.initialSync = true
					withContext(mainDispatcher) {
						showProjectsSync()
					}
				}
			}
		}
	}

	override fun onStart() {
		super.onStart()

		_state.getAndUpdate {
			it.copy(
				projectsPath = HPath(
					globalSettingsStore.globalSettings.projectsDirectory,
					"",
					true
				),
				isServerSynced = projectsSynchronizer.isServerSynchronized()
			)
		}
	}

	override fun loadProjectList() {
		val projectsDir = HPath(
			path = globalSettingsStore.globalSettings.projectsDirectory,
			name = "",
			isAbsolute = true
		)

		loadProjectsJob?.cancel()
		loadProjectsJob = scope.launch {
			val tree = projectsRepository.getProjectTree(projectsDir)
			val groups = tree.groups.map { GroupData(it, collapsed = it.id in tree.collapsed) }
			val notUpgraded = strRes.get(Res.string.projects_list_not_upgraded)
			val projectData = tree.projects.parallelMap { projectDef ->
				val metadata = try {
					projectsRepository.loadProjectMetadata(projectDef)
				} catch (e: IOException) {
					// Deleted, or became unreadable, since the scan; the next load lists it as unreadable.
					Napier.w("Failed to load metadata for project: ${projectDef.name}", e)
					return@parallelMap null
				}
				// The data migration left it as it was, having failed to read or upgrade it.
				if (metadata.info.dataVersion < PROJECT_DATA_VERSION) {
					return@parallelMap ProjectData(projectDef, metadata, unreadableReason = notUpgraded)
				}
				val storedData = loadStoredProjectData(projectDef)
				val cover = storedData.coverImageId?.let { findCover(projectDef, it) }
				ProjectData(
					definition = projectDef,
					metadata = metadata,
					storedData = storedData,
					totalWords = statisticsCacheReader.loadTotalWords(projectDef),
					coverImagePath = cover?.first,
					coverImageVersion = cover?.second,
				)
			}.filterNotNull().sortedByDescending { it.metadata.info.lastAccessed }
			val unreadableRows = tree.unreadable.map {
				// The real id is in the file that cannot be read; this one never leaves the list.
				val def = ProjectDef(ProjectId("unreadable:${it.path.path}"), it.name, it.path)
				// Nothing else of the project is read: its files may be as unreadable as this one.
				val metadata = ProjectMetadata(Info(created = Instant.DISTANT_PAST))
				ProjectData(def, metadata, unreadableReason = it.reason) to it.parentId
			}
			val placement = tree.placement + unreadableRows.associate { (row, parent) -> row.definition.id to parent }
			val projects = projectData + unreadableRows.map { (row, _) -> row }

			withContext(dispatcherMain) {
				_state.getAndUpdate {
					it.copy(projects = projects, groups = groups, placement = placement)
				}
				loadProjectsJob = null
				showUnreadableProjectsOnce(projects)
			}
		}
	}

	private fun showUnreadableProjectsOnce(projects: List<ProjectData>) {
		if (
			!unreadableDialogShown &&
			projects.any { it.unreadableReason != null } &&
			modalRouterState.value.child?.instance is ProjectsList.ModalDestination.None
		) {
			unreadableDialogShown = true
			modalRouter.showUnreadableProjects()
		}
	}

	/**
	 * Reads `settings.toml` (author, theme, word-count goal, cover) via the datasource's
	 * scope-less helper — the projects list previews many projects and a full
	 * per-project Koin scope per row would be wasteful. Blocking variant because
	 * [loadProjectList]'s parallelMap workers are not a coroutine context.
	 */
	private fun loadStoredProjectData(projectDef: ProjectDef): StoredData =
		readStoredProjectData(projectDef, fileSystem, toml).data

	/**
	 * The cover's path and a version token from its file stamp, found without a project scope for
	 * the same reason as [loadStoredProjectData]. Null when the image is not on this device.
	 */
	private fun findCover(projectDef: ProjectDef, coverImageId: Int): Pair<String, String?>? = try {
		findImageFile(projectDef, coverImageId, fileSystem)?.let { path ->
			val stamp = readImageFileStamp(path, fileSystem)
			path.path to stamp?.cacheToken
		}
	} catch (_: IOException) {
		null
	}

	private fun updateLastAccessed(projectDef: ProjectDef) {
		projectsRepository.updateProjectMetadata(projectDef) { metadata ->
			metadata.copy(
				info = metadata.info.copy(
					lastAccessed = clock.now()
				)
			)
		}
	}

	override fun selectProject(projectDef: ProjectDef) {
		// A retry may be migrating any project, the example included.
		if (retryJob?.isActive == true) return
		if (state.value.projects.any { it.definition == projectDef && it.unreadableReason != null }) {
			unreadableDialogShown = true
			modalRouter.showUnreadableProjects()
			return
		}
		updateLastAccessed(projectDef)
		onProjectSelected(projectDef)
	}

	override fun showCreate(parent: GroupDef?) {
		modalRouter.showProjectCreate(parent)
	}

	override fun hideCreate() {
		_state.getAndUpdate {
			it.copy(createDialogProjectName = "")
		}
		modalRouter.dismissProjectCreate()
	}

	override fun createProject(projectName: String, parent: GroupDef?) =
		runTreeAction("create project '$projectName'", dismiss = ::hideCreate) {
			projectsService.createProject(projectName, group = parent)
		}

	override fun deleteProject(projectDef: ProjectDef, alsoDeleteOnServer: Boolean) {
		scope.launch(dispatcherIo) {
			val deleted = projectsService.deleteProject(projectDef, alsoDeleteOnServer)

			if (deleted) {
				Napier.i("Project deleted: ${projectDef.name}")
			} else {
				showToast(scope, Res.string.projects_list_toast_delete_failed)
			}

			// A failed delete can still have removed part of the project.
			loadProjectList()
		}
	}

	override fun leaveProject(projectDef: ProjectDef) {
		scope.launch(dispatcherIo) {
			if (!projectsService.leaveProject(projectDef)) {
				showToast(scope, Res.string.projects_list_toast_leave_failed)
			}
			loadProjectList()
		}
	}

	override fun renameProject(projectDef: ProjectDef, newName: String) =
		runTreeAction("rename project '${projectDef.name}'") { projectsService.renameProject(projectDef, newName) }

	override fun setProjectSync(projectDef: ProjectDef, enabled: Boolean) {
		if (enabled) {
			changeProjectSync(projectDef, "on") { syncToggle.turnOn(it) }
		} else {
			modalRouter.showProjectSyncOff(projectDef)
		}
	}

	override fun confirmProjectSyncOff(projectDef: ProjectDef) {
		changeProjectSync(projectDef, "off") { syncToggle.turnOff(it) }
	}

	override fun dismissProjectSyncOff() = modalRouter.dismiss()

	private fun changeProjectSync(
		projectDef: ProjectDef,
		description: String,
		change: suspend (ProjectDef) -> ProjectSyncToggle.Result,
	) {
		scope.launch(dispatcherIo) {
			if (change(projectDef) == ProjectSyncToggle.Result.Failed) {
				Napier.w("Could not turn sync $description for '${projectDef.name}'")
			}
			loadProjectList()
		}
	}

	override fun moveProject(projectDef: ProjectDef, target: GroupDef?) =
		runTreeAction("move project '${projectDef.name}'") { projectsService.moveProject(projectDef, target) }

	override fun createGroup(name: String, parent: GroupDef?, description: String?) =
		runTreeAction("create group '$name'") {
			projectsRepository.createGroup(name, parent, description = description)
		}

	override fun renameGroup(groupDef: GroupDef, newName: String) =
		runTreeAction("rename group '${groupDef.name}'") { projectsRepository.renameGroup(groupDef, newName) }

	override fun moveGroup(groupDef: GroupDef, newParent: GroupDef?) =
		runTreeAction("move group '${groupDef.name}'") { projectsRepository.moveGroup(groupDef, newParent) }

	override fun deleteGroup(groupDef: GroupDef) =
		runTreeAction("delete group '${groupDef.name}'", dismissOnFailure = true) {
			projectsRepository.deleteGroup(groupDef)
		}

	override fun updateGroupDescription(groupDef: GroupDef, description: String?) =
		runTreeAction("update description of group '${groupDef.name}'") {
			projectsRepository.updateGroupDescription(groupDef, description)
		}

	/**
	 * Runs a project or group [action] off the main thread. Success closes the dialog with [dismiss]
	 * and reloads the list; failure toasts the reason and leaves the dialog open so the input is not lost.
	 */
	private fun runTreeAction(
		description: String,
		dismissOnFailure: Boolean = false,
		dismiss: () -> Unit = modalRouter::dismiss,
		action: () -> CResult<*>,
	) {
		scope.launch(dispatcherIo) {
			val result = action()
			withContext(dispatcherMain) {
				if (result.isSuccess || dismissOnFailure) dismiss()
			}
			when (result) {
				is ClientResult.Success -> loadProjectList()
				is ClientResult.Failure -> {
					Napier.w("Failed to $description: ${result.error}")
					result.displayMessage?.let { msg -> showToast(scope, msg) }
				}
			}
		}
	}

	override fun toggleGroupCollapsed(groupDef: GroupDef) {
		val collapsed = state.value.groups.find { it.definition.id == groupDef.id }?.collapsed?.not() ?: return
		_state.getAndUpdate { current ->
			current.copy(
				groups = current.groups.map { if (it.definition.id == groupDef.id) it.copy(collapsed = collapsed) else it }
			)
		}
		scope.launch(dispatcherIo) { projectsRepository.setGroupCollapsed(groupDef, collapsed) }
	}

	override fun showGroupCreate(parent: GroupDef?) = modalRouter.showGroupCreate(parent)

	override fun showGroupRename(groupDef: GroupDef) = modalRouter.showGroupRename(groupDef)

	override fun showGroupDelete(groupDef: GroupDef) = modalRouter.showGroupDelete(groupDef)

	override fun showGroupDescription(groupDef: GroupDef) = modalRouter.showGroupDescription(groupDef)

	override fun showMoveToGroup(target: MoveTarget) = modalRouter.showMoveToGroup(target)

	override fun dismissGroupModal() = modalRouter.dismiss()

	override fun retryUnreadableProjects() {
		modalRouter.dismiss()
		if (retryJob?.isActive == true) return
		retryJob = scope.launch {
			try {
				// The repair rewrites entries, so no account sync may download into them meanwhile.
				accountSyncLock.mutex.withLock {
					withContext(dispatcherIo) { dataMigrator.handleDataMigration() }
				}
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				Napier.w("Retrying the data migration failed", e)
			}
			withContext(dispatcherMain) {
				// Reset only now, so the dialog is not raised again while the migration runs.
				unreadableDialogShown = false
				loadProjectList()
			}
		}
	}

	override fun dismissUnreadableProjects() = modalRouter.dismiss()

	override suspend fun loadProjectMetadata(projectDef: ProjectDef): ProjectMetadata {
		return projectsRepository.loadProjectMetadata(projectDef)
	}

	override fun onProjectNameUpdate(newProjectName: String) {
		_state.getAndUpdate { it.copy(createDialogProjectName = newProjectName) }
	}

	override fun beginProjectImport() {
		modalRouter.dismissProjectCreate()
		_state.getAndUpdate {
			it.copy(createDialogProjectName = "", showImportFilePicker = true)
		}
	}

	override fun cancelImportFilePicker() {
		_state.getAndUpdate { it.copy(showImportFilePicker = false) }
	}

	// Parsing a full manuscript is not instant, and both entry points are called from the UI
	// thread, so the preview is always built off it and applied when it lands.
	override fun selectImportFile(name: String, content: ByteArray) {
		val sourceName = name.substringBeforeLast('.')
		val format = importerRegistry.formatForFileName(name)
		val initialOptions = ImportOptions(format = format)

		// Open on the picker closing rather than when the parse lands, so the dialog itself carries
		// the wait instead of the projects list sitting there looking like nothing happened.
		_state.getAndUpdate {
			it.copy(
				showImportFilePicker = false,
				showImportDialog = true,
				importOptions = initialOptions,
				importSourceName = sourceName,
				importProjectName = sourceName,
				importFileContent = content,
				importPreview = ImportPreview(emptyList()),
				isParsingImport = true,
			)
		}

		launchPreview {
			val preview = buildPreview(sourceName, content, initialOptions) ?: return@launchPreview
			val projectName = preview.title?.takeIf { it.isNotBlank() } ?: sourceName
			withContext(mainDispatcher) {
				_state.getAndUpdate {
					it.copy(
						importProjectName = projectName,
						importPreview = preview,
						isParsingImport = false,
					)
				}
			}
		}
	}

	override fun updateImportProjectName(name: String) {
		_state.getAndUpdate { it.copy(importProjectName = name) }
	}

	override fun updateImportOptions(options: ImportOptions) {
		val current = _state.value
		_state.getAndUpdate { it.copy(importOptions = options, isParsingImport = true) }

		launchPreview {
			// debounce: options update as you type
			delay(PREVIEW_DEBOUNCE_MS)
			val preview = buildPreview(
				sourceName = current.importSourceName,
				content = current.importFileContent,
				options = options,
			) ?: return@launchPreview
			withContext(mainDispatcher) {
				_state.getAndUpdate { it.copy(importPreview = preview, isParsingImport = false) }
			}
		}
	}

	private fun launchPreview(block: suspend CoroutineScope.() -> Unit) {
		importPreviewJob?.cancel()
		importPreviewJob = scope.launch(block = block)
	}

	/**
	 * Parses off the UI thread, returning null when the import fails or the caller was cancelled.
	 * The importers hand off to third-party parsers that can throw on a malformed file, and an
	 * escaping throw would take the component's whole scope down with it.
	 */
	private suspend fun buildPreview(
		sourceName: String,
		content: ByteArray,
		options: ImportOptions,
	): ImportPreview? {
		// The parse never suspends, so cancelling only takes effect around it; hold the lock so a
		// superseded parse can't run alongside its replacement.
		val preview = importPreviewLock.withLock {
			coroutineContext.ensureActive()
			withContext(dispatcherDefault) {
				try {
					importerRegistry.forFormat(options.format).preview(sourceName, content, options)
				} catch (e: CancellationException) {
					throw e
					// Import can fail many ways (parse, malformed file); report and show failure toast.
				} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
					Napier.e("Import: failed to parse '$sourceName'", e)
					null
				}
			}
		}
		if (preview == null) {
			withContext(mainDispatcher) {
				_state.getAndUpdate {
					it.copy(importPreview = ImportPreview(emptyList()), isParsingImport = false)
				}
				showToast(scope, Res.string.project_home_action_import_toast_failure)
			}
		}
		return preview
	}

	override fun cancelImportDialog() {
		importPreviewJob?.cancel()
		_state.getAndUpdate {
			it.copy(
				showImportDialog = false,
				importFileContent = ByteArray(0),
				importSourceName = "",
				importProjectName = "",
				importPreview = ImportPreview(emptyList()),
				isParsingImport = false,
			)
		}
	}

	override suspend fun confirmImportDialog() {
		// A re-parse triggered by a last-moment option change must not land after we snapshot.
		importPreviewJob?.join()
		val projectName = _state.value.importProjectName
		val previewToImport = _state.value.importPreview
		// That re-parse may have emptied the preview, and the button was enabled against the old one.
		if (previewToImport.isEmpty) {
			Napier.w("Import: nothing to import for '$projectName'")
			return
		}

		val result = projectsService.createProject(projectName)
		if (!isSuccess(result)) {
			result.displayMessage?.let { msg -> showToast(scope, msg) }
			Napier.e("Import: failed to create project '$projectName'")
			return
		}
		val newDef = result.data

		_state.getAndUpdate {
			it.copy(
				showImportDialog = false,
				importFileContent = ByteArray(0),
				importSourceName = "",
				importProjectName = "",
				importPreview = ImportPreview(emptyList()),
			)
		}

		try {
			withContext(dispatcherDefault) {
				temporaryProjectTask(newDef) { projScope ->
					val importStoryUseCase: ImportStoryUseCase = projScope.get()
					importStoryUseCase.execute(previewToImport)
				}
			}
			loadProjectList()
			withContext(mainDispatcher) {
				showToast(scope, Res.string.project_home_action_import_toast_success)
			}
			// Import can fail many ways (parse, IO); report and show failure toast.
		} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
			Napier.e("Import failed", e)
			withContext(mainDispatcher) {
				showToast(scope, Res.string.project_home_action_import_toast_failure)
			}
		}
	}

	private val syncListener = object : SyncAccountListener {
		override suspend fun onLog(message: SyncLogMessage) {
			onSyncLog(message)
		}

		override suspend fun onProjectsDiscovered(projects: List<ProjectDef>) {
			syncNewProjectStatus(projects)
		}

		override suspend fun onProjectProgress(projectDef: ProjectDef, progress: Float?) {
			syncProgressStatus(projectDef.name, ProjectsList.Status.Syncing, progress)
		}

		override suspend fun onProjectOutcome(projectDef: ProjectDef, outcome: ProjectSyncOutcome) {
			when (outcome) {
				ProjectSyncOutcome.Success,
				ProjectSyncOutcome.Unchanged ->
					syncProgressStatus(projectDef.name, ProjectsList.Status.Complete, progress = 1f)

				ProjectSyncOutcome.NeedsResolution ->
					syncProgressStatus(projectDef.name, ProjectsList.Status.NeedsResolution)

				ProjectSyncOutcome.Failed ->
					syncProgressStatus(projectDef.name, ProjectsList.Status.Failed)

				ProjectSyncOutcome.Skipped ->
					syncProgressStatus(projectDef.name, ProjectsList.Status.Pending)
			}
		}

		override suspend fun onUnauthorized() {
			showReauth()
		}

		override suspend fun onIdeaConflict(conflict: IdeaConflict): StoryIdea? =
			this@ProjectsListComponent.onIdeaConflict(conflict)
	}

	private suspend fun syncNewProjectStatus(projects: List<ProjectDef>) {
		val newStatuses = mutableMapOf<String, ProjectsList.ProjectSyncStatus>()
		projects.forEach { projDef ->
			newStatuses[projDef.name] = ProjectsList.ProjectSyncStatus(projectName = projDef.name)
		}

		withContext(mainDispatcher) {
			_state.getAndUpdate {
				it.copy(
					syncState = it.syncState.copy(
						syncComplete = false,
						projectsStatus = newStatuses
					)
				)
			}
		}
	}

	private suspend fun syncProgressStatus(
		projectName: String,
		status: ProjectsList.Status,
		progress: Float? = null
	) =
		withContext(mainDispatcher) {
			_state.getAndUpdate {
				val projStatus =
					it.syncState.projectsStatus[projectName]
						?: error("Project status not found for $projectName")

				val map = it.syncState.projectsStatus.toMutableMap()
				val updatedMap = projStatus.copy(
					status = status,
					progress = progress ?: projStatus.progress
				)
				map[projectName] = updatedMap

				it.copy(
					syncState = it.syncState.copy(
						projectsStatus = map
					)
				)
			}
		}

	private suspend fun showReauth() = withContext(mainDispatcher) {
		modalRouter.showServerReauthentication()
	}

	private var ideaConflictResponse: CompletableDeferred<StoryIdea?>? = null

	// Suspends the ideas sync phase until the user resolves the conflict in the sync dialog
	// (or the sync is canceled, which cancels the await).
	private suspend fun onIdeaConflict(conflict: IdeaConflict): StoryIdea? {
		val response = CompletableDeferred<StoryIdea?>()
		ideaConflictResponse = response
		withContext(mainDispatcher) {
			_state.getAndUpdate {
				it.copy(syncState = it.syncState.copy(ideaConflict = conflict))
			}
		}
		return try {
			response.await()
		} finally {
			ideaConflictResponse = null
			withContext(NonCancellable + mainDispatcher) {
				_state.getAndUpdate {
					it.copy(syncState = it.syncState.copy(ideaConflict = null))
				}
			}
		}
	}

	override fun resolveIdeaConflict(resolution: StoryIdea?) {
		ideaConflictResponse?.complete(resolution)
	}

	override fun syncProjects(callback: (Boolean) -> Unit) {
		syncProjectsJob?.cancel(CancellationException("Started another sync"))
		syncScope?.cancel(CancellationException("Started another sync"))
		val newScope = lifecycleCoroutineScope(dispatcherDefault)
		syncScope = newScope

		syncProjectsJob = newScope.launch {
			try {
				val allSuccess = syncAccountUseCase.execute(syncListener).allSuccess

				callback(allSuccess)

				onSyncLog(syncAccLogI(strRes.get(Res.string.sync_log_end_projects)))

				withContext(mainDispatcher) {
					_state.getAndUpdate {
						it.copy(
							syncState = it.syncState.copy(
								syncComplete = true
							)
						)
					}

					if (allSuccess && globalSettingsStore.globalSettings.autoCloseSyncDialog) {
						hideProjectsSync()
					}
				}
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				Napier.e("Projects sync failed", e)
				onSyncLog(
					syncAccLogE(strRes.get(Res.string.sync_log_account_failed, e.message ?: "Unknown error"))
				)
				callback(false)

				withContext(NonCancellable + mainDispatcher) {
					_state.getAndUpdate {
						val statuses = it.syncState.projectsStatus.toMutableMap()
						it.syncState.projectsStatus.values.forEach { status ->
							if (status.status == ProjectsList.Status.Pending || status.status == ProjectsList.Status.Syncing) {
								statuses[status.projectName] =
									status.copy(status = ProjectsList.Status.Failed)
							}
						}

						it.copy(
							syncState = it.syncState.copy(
								syncComplete = true,
								projectsStatus = statuses,
							),
						)
					}
				}
			} finally {
				// Also after a cancel: account sync may have changed ids before it stopped.
				withContext(NonCancellable + mainDispatcher) { loadProjectList() }
			}
		}
	}

	override fun cancelProjectsSync() {
		syncProjectsJob?.cancel(CancellationException("User canceled sync"))
		syncProjectsJob = null

		syncScope?.cancel(CancellationException("User canceled sync"))

		scope.launch(mainDispatcher) {
			onSyncLog(syncAccLogW("Sync canceled by user"))

			withContext(mainDispatcher) {
				_state.getAndUpdate {
					val statuses = it.syncState.projectsStatus.toMutableMap()
					it.syncState.projectsStatus.values.forEach { status ->
						if (status.status == ProjectsList.Status.Syncing || status.status == ProjectsList.Status.Pending) {
							statuses[status.projectName] = status.copy(
								status = ProjectsList.Status.Canceled
							)
						}
					}

					it.copy(
						syncState = it.syncState.copy(
							syncComplete = true,
							projectsStatus = statuses
						),
					)
				}
			}
		}
	}

	override fun hideProjectsSync() {
		resetSync()
		modalRouter.dismissProjectSync()
	}

	override fun showProjectsSync() {
		modalRouter.showProjectSync()

		scope.launch {
			syncProjects { success ->
				if (success) {
					showToast(scope, Res.string.projects_list_toast_sync_complete)
				} else {
					showToast(scope, Res.string.projects_list_toast_sync_failed)
				}
			}
		}
	}

	private suspend fun onSyncLog(syncLog: SyncLogMessage) {
		Napier.i(syncLog.message)
		withContext(mainDispatcher) {
			_state.getAndUpdate {
				it.copy(
					syncState = it.syncState.copy(
						syncLog = it.syncState.syncLog + syncLog
					),
				)
			}
		}
	}

	private fun resetSync() {
		_state.getAndUpdate {
			it.copy(
				syncState = ProjectsList.SyncState()
			)
		}
	}

	override fun showProjectRename(projectDef: ProjectDef) {
		modalRouter.showProjectRename(projectDef)
	}

	override fun dismissProjectRename() {
		modalRouter.dismissProjectRename()
	}

	override fun showProjectDelete(projectDef: ProjectDef) {
		scope.launch(dispatcherIo) {
			val owner = projectsService.leaveFrom(projectDef)
			if (owner != null) {
				withContext(mainDispatcher) { modalRouter.showProjectLeave(projectDef, owner.name) }
				return@launch
			}
			val offerServerDelete = projectsService.offersServerDelete(projectDef)
			val deletesOnServer = projectsService.deletesOnServer(projectDef)
			withContext(mainDispatcher) { modalRouter.showProjectDelete(projectDef, offerServerDelete, deletesOnServer) }
		}
	}

	override fun dismissProjectDelete() {
		modalRouter.dismissProjectDelete()
	}

	private companion object {
		const val PREVIEW_DEBOUNCE_MS = 150L
	}
}

private val TIPS = listOf(NuxHint.ProjectListNewGroup)
private const val TIPS_KEY = "ProjectsListComponent.tips"
