package com.darkrockstudios.apps.hammer.common.components.projecthome

import com.arkivanov.decompose.ComponentContext
import com.arkivanov.decompose.router.stack.ChildStack
import com.arkivanov.decompose.value.MutableValue
import com.arkivanov.decompose.value.Value
import com.arkivanov.decompose.value.getAndUpdate
import com.arkivanov.decompose.value.subscribe
import com.darkrockstudios.apps.hammer.*
import com.darkrockstudios.apps.hammer.common.components.ComponentToaster
import com.darkrockstudios.apps.hammer.common.components.ComponentToasterImpl
import com.darkrockstudios.apps.hammer.common.components.ProjectComponentBase
import com.darkrockstudios.apps.hammer.common.components.nux.screenTips
import com.darkrockstudios.apps.hammer.common.components.projectroot.CloseConfirm
import com.darkrockstudios.apps.hammer.common.data.*
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaService
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryDef
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.ImagesService
import com.darkrockstudios.apps.hammer.common.data.nux.NuxHint
import com.darkrockstudios.apps.hammer.common.data.nux.NuxRepository
import com.darkrockstudios.apps.hammer.common.data.projectbackup.ProjectBackupDef
import com.darkrockstudios.apps.hammer.common.data.projectbackup.ProjectBackupService
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataRepository
import com.darkrockstudios.apps.hammer.common.data.projectplugins.ProjectDisabledPluginsUseCase
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.EntryAppearance
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.ProjectStatisticsUseCase
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.StatisticsService
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.deriveWritingStats
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.parseDailyWordTotals
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneEditorService
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ClientProjectSynchronizer
import com.darkrockstudios.apps.hammer.common.data.tagindex.TagIndexService
import com.darkrockstudios.apps.hammer.common.data.export.ExportStoryUseCase
import com.darkrockstudios.apps.hammer.common.data.export.StoryExporterRegistry
import com.darkrockstudios.apps.hammer.common.data.export.exportFileName
import com.darkrockstudios.apps.hammer.common.dependencyinjection.injectMainDispatcher
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import com.darkrockstudios.apps.hammer.common.util.formatLocal
import io.github.aakira.napier.Napier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import org.koin.core.component.inject
import kotlin.time.Clock

class ProjectHomeComponent(
	componentContext: ComponentContext,
	projectDef: ProjectDef,
	private val requestProjectSync: () -> Unit,
	private val onShowGlobalSearch: () -> Unit,
	private val onShowGlobalSearchForTag: (String) -> Unit,
	private val onShowImageGallery: () -> Unit,
	private val onShowScene: (SceneItem) -> Unit,
	private val onShowEntry: (EntryDef) -> Unit,
	private val onCloseProject: (() -> Unit)? = null,
	private val updateShouldClose: () -> Unit = {},
) : ProjectComponentBase(projectDef, componentContext), ProjectHome,
	ComponentToaster by ComponentToasterImpl() {

	private val mainDispatcher by injectMainDispatcher()

	private val globalSettingsStore: GlobalSettingsStore by inject()
	private val projectsRepository: ProjectsRepository by inject()
	private val projectBackupService: ProjectBackupService by inject()
	private val exporters: StoryExporterRegistry by inject()
	private val sceneEditorRepository: SceneEditorService by projectInject()
	private val exportStoryUseCase: ExportStoryUseCase by projectInject()
	private val encyclopediaService: EncyclopediaService by projectInject()
	private val projectSynchronizer: ClientProjectSynchronizer by projectInject()
	private val statisticsService: StatisticsService by projectInject()
	private val projectStatistics: ProjectStatisticsUseCase by projectInject()
	private val tagIndexService: TagIndexService by projectInject()
	private val projectDisabledPlugins: ProjectDisabledPluginsUseCase by projectInject()
	private val projectDataRepository: ProjectDataRepository by projectInject()
	private val imagesService: ImagesService by projectInject()
	private val nuxRepository: NuxRepository by inject()

	private val tips = screenTips(nuxRepository, TIPS, scope, dispatcherMain)
	override val offeredHints = tips.offeredHints
	override fun dismissHint(hint: NuxHint) = tips.dismissHint(hint)
	override fun turnOffTips() = tips.turnOffTips()

	// Read on export lookups, which cannot wait on a file.
	private var disabledPlugins = emptySet<String>()

	private val contentRouter = ProjectHomeContentRouter(componentContext, projectDef)
	override val contentRouterState: Value<ChildStack<ProjectHomeContentRouter.Config, ProjectHome.ContentDestination>> =
		contentRouter.state.also { it.subscribe(lifecycle) { updateShouldClose() } }

	private val _state = MutableValue(
		ProjectHome.State(
			projectDef = projectDef,
			numberOfScenes = 0,
			created = "",
			isLoadingStats = true
		)
	)
	override val state: Value<ProjectHome.State> = _state

	// The options to restore when the dialog is dismissed without confirming, so
	// cancelled edits don't become the next export's defaults. Lives outside State:
	// it is dialog-session bookkeeping, not something the UI renders.
	private var exportOptionsBeforeDialog: ExportOptions? = null
	private var manuscriptContactBeforeDialog: ManuscriptContact? = null

	// The use case reads the contact from global settings, so an export waits for a confirmed save.
	private var manuscriptContactSave: Job? = null

	override fun beginProjectExport() {
		// A scene limit from a previous export would silently narrow this one.
		val options = _state.value.exportOptions.withAvailableFormat().copy(sceneIds = null)
		val contact = globalSettingsStore.globalSettings.manuscriptContact
		exportOptionsBeforeDialog = options
		manuscriptContactBeforeDialog = contact
		_state.getAndUpdate {
			it.copy(
				showExportDialog = true,
				exportOptions = options,
				manuscriptContact = contact,
			)
		}
		// The tree walk reads from the repository and can be large; keep it off the click handler.
		scope.launch {
			val scenes = exportableScenes(sceneEditorRepository.getSceneTree())
			withContext(mainDispatcher) {
				_state.getAndUpdate { it.copy(exportableScenes = scenes) }
			}
		}
	}

	override fun cancelExportDialog() {
		_state.getAndUpdate {
			it.copy(
				showExportDialog = false,
			)
		}
	}

	override fun updateExportOptions(options: ExportOptions) {
		_state.getAndUpdate {
			it.copy(exportOptions = options.withAvailableFormat())
		}
	}

	override fun updateManuscriptContact(contact: ManuscriptContact) {
		_state.getAndUpdate { it.copy(manuscriptContact = contact) }
	}

	override fun exportDialogDismissed() {
		// Runs after the close animation, so restoring options and dropping the scene
		// snapshot can't visibly change the still-composed dialog content.
		val restore = exportOptionsBeforeDialog
		val restoreContact = manuscriptContactBeforeDialog
		exportOptionsBeforeDialog = null
		manuscriptContactBeforeDialog = null
		_state.getAndUpdate {
			it.copy(
				exportOptions = restore ?: it.exportOptions,
				manuscriptContact = restoreContact ?: it.manuscriptContact,
				exportableScenes = emptyList(),
			)
		}
	}

	override fun confirmExportDialog(options: ExportOptions) {
		// Confirmed edits are the new defaults; nothing to restore on dismissal.
		exportOptionsBeforeDialog = null
		manuscriptContactBeforeDialog = null
		saveManuscriptContact(_state.value.manuscriptContact)
		// Keep the dialog open through the file picker and export so it can show the working state.
		_state.getAndUpdate {
			it.copy(
				exportOptions = options.withAvailableFormat(),
				showExportFilePicker = true,
			)
		}
	}

	private fun saveManuscriptContact(contact: ManuscriptContact) {
		if (contact == globalSettingsStore.globalSettings.manuscriptContact) return
		manuscriptContactSave = scope.launch {
			try {
				globalSettingsStore.updateSettings { it.copy(manuscriptContact = contact) }
			} catch (e: CancellationException) {
				throw e
			} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
				// An unwritable settings file must not block the export, which keeps the previously saved contact.
				Napier.e("Failed to save the manuscript contact", e)
				showToast(scope, Res.string.project_home_action_export_toast_contact_failure)
			}
		}
	}

	/** These options, with the default format in place of one the project cannot export to. */
	private fun ExportOptions.withAvailableFormat(): ExportOptions =
		if (exporters.isRegistered(format, disabledPlugins)) this else copy(format = ExportOptions().format)

	private fun dropUnavailableExportFormat() {
		exportOptionsBeforeDialog = exportOptionsBeforeDialog?.withAvailableFormat()
		_state.getAndUpdate { it.copy(exportOptions = it.exportOptions.withAvailableFormat()) }
	}

	override fun endProjectExport() {
		_state.getAndUpdate {
			it.copy(
				showExportDialog = false,
				showExportFilePicker = false,
				isExporting = false,
			)
		}
	}

	override suspend fun exportProject(path: String, options: ExportOptions): HPath {
		val hpath = HPath(
			path = path,
			name = "",
			isAbsolute = true
		)
		withContext(mainDispatcher) { setExporting() }
		return try {
			manuscriptContactSave?.join()
			exportStoryUseCase.execute(hpath, options)
		} finally {
			withContext(mainDispatcher) { endProjectExport() }
		}
	}

	override suspend fun exportProjectToFile(filePath: String, options: ExportOptions): HPath {
		val hpath = HPath(
			path = filePath,
			name = "",
			isAbsolute = true,
		)
		withContext(mainDispatcher) { setExporting() }
		return try {
			manuscriptContactSave?.join()
			exportStoryUseCase.executeToFile(hpath, options)
		} finally {
			withContext(mainDispatcher) { endProjectExport() }
		}
	}

	private fun setExporting() {
		_state.getAndUpdate { it.copy(isExporting = true) }
	}

	override fun startProjectSync() = requestProjectSync()

	override fun showGlobalSearch() = onShowGlobalSearch()

	override fun showGlobalSearchForTag(tag: String) = onShowGlobalSearchForTag(tag)

	override fun showImageGallery() = onShowImageGallery()

	override fun showLongestScene() {
		val id = _state.value.longestSceneId ?: return
		val sceneItem = sceneEditorRepository.getSceneItemFromId(id) ?: return
		onShowScene(sceneItem)
	}

	override fun showLastEditedScene() {
		val id = _state.value.lastEditedSceneId ?: return
		val sceneItem = sceneEditorRepository.getSceneItemFromId(id) ?: return
		onShowScene(sceneItem)
	}

	override fun showEntry(entry: EntryAppearance) {
		val def = encyclopediaService.findEntryDef(entry.entryId) ?: return
		onShowEntry(def)
	}

	override fun supportsBackup(): Boolean = projectBackupService.supportsBackup()

	override fun createBackup(callback: (ProjectBackupDef?) -> Unit) {
		scope.launch {
			val backup = projectBackupService.createBackup(projectDef)

			withContext(mainDispatcher) {
				callback(backup)

				val msg = if (backup != null) {
					ClientMessage.Resource(
						Res.string.project_home_action_backup_toast_success,
						backup.path.name
					)
				} else {
					ClientMessage.Resource(Res.string.project_home_action_backup_toast_failure)
				}
				showToast(scope, msg)
			}
		}
	}

	override fun onCreate() {
		super.onCreate()

		subscribeToStats()
		loadData()
		listenForSyncEvents()
		scope.launch {
			coverImageFlow(projectDataRepository, imagesService).collect { cover ->
				withContext(dispatcherMain) {
					_state.getAndUpdate { it.copy(coverImage = cover) }
				}
			}
		}
		scope.launch {
			// The registry's changes never emit when it has no sources.
			combine(exporters.changes.onStart { emit(Unit) }, projectDisabledPlugins.disabledPlugins) { _, disabled ->
				disabled
			}.collect { disabled ->
				withContext(dispatcherMain) {
					disabledPlugins = disabled
					dropUnavailableExportFormat()
				}
			}
		}
	}

	override fun onResume() {
		super.onResume()
		// Stats are marked dirty on every scene save; trigger a recalc so
		// the dashboard reflects edits made since this home was last shown
		// (e.g. user popped back from the editor with new lastEdited data).
		scope.launch { projectStatistics.load() }
	}

	private fun subscribeToStats() {
		scope.launch {
			statisticsService.statsFlow.collect { stats ->
				val dailyTotals = parseDailyWordTotals(stats.dailyWordTotals)
				val today = Clock.System.todayIn(TimeZone.currentSystemDefault())
				val derived = deriveWritingStats(dailyTotals, today)
				withContext(dispatcherMain) {
					_state.getAndUpdate {
						it.copy(
							numberOfScenes = stats.numberOfScenes,
							totalWords = stats.totalWords,
							wordsByChapter = stats.wordsByChapter,
							encyclopediaEntriesByType = stats.encyclopediaEntriesByType
								.mapKeys { (key, _) -> EntryType.valueOf(key) },
							longestSceneId = stats.longestSceneId,
							longestSceneName = stats.longestSceneName,
							longestSceneWords = stats.longestSceneWords,
							lastEditedSceneId = stats.lastEditedSceneId,
							lastEditedSceneName = stats.lastEditedSceneName,
							shortestSceneWords = stats.shortestSceneWords,
							medianSceneWords = stats.medianSceneWords,
							sceneWordsStdDev = stats.sceneWordsStdDev,
							numberOfNotes = stats.numberOfNotes,
							numberOfTimelineEvents = stats.numberOfTimelineEvents,
							dailyWordTotals = dailyTotals,
							wordsPerDevice = stats.wordsPerDevice,
							wordsPerAuthor = stats.wordsPerAuthor,
							topAppearances = stats.topAppearances,
							totalEntryConnections = stats.totalEntryConnections,
							wordCountGoal = stats.wordCountGoal,
							writingActivity = derived,
							hasServer = globalSettingsStore.serverSettings != null,
							isLoadingStats = false
						)
					}
				}
			}
		}

		scope.launch {
			statisticsService.isDirty.collect { isDirty ->
				withContext(dispatcherMain) {
					_state.getAndUpdate { it.copy(isStatsDirty = isDirty) }
				}
			}
		}

		scope.launch {
			statisticsService.isCalculating.collect { isCalculating ->
				withContext(dispatcherMain) {
					_state.getAndUpdate { it.copy(isLoadingStats = isCalculating) }
				}
			}
		}

		scope.launch {
			tagIndexService.tagIndex.collect { index ->
				val breakdowns = index.toBreakdowns()
				val usesByType = index.totalUsesByType()
				withContext(dispatcherMain) {
					_state.getAndUpdate {
						it.copy(tagBreakdowns = breakdowns, tagUsesByType = usesByType)
					}
				}
			}
		}
	}

	private fun listenForSyncEvents() {
		scope.launch {
			projectsRepository.syncEnabledUpdates(projectDef).collect { enabled ->
				withContext(dispatcherMain) {
					_state.getAndUpdate { it.copy(syncEnabled = enabled) }
				}
			}
		}
		scope.launch {
			projectSynchronizer.syncCompleteEvent.receiveAsFlow().collect { success ->
				if (success) {
					loadData()
				}
			}
		}
	}

	private fun loadData() {
		scope.launch(dispatcherDefault) {
			withContext(dispatcherMain) {
				_state.getAndUpdate {
					it.copy(isLoadingStats = true)
				}
			}

			// Load metadata (created date) directly - not cached
			val metadata = sceneEditorRepository.getMetadata()
			val created = metadata.info.created.formatLocal("dd MMM `yy")

			withContext(dispatcherMain) {
				_state.getAndUpdate {
					it.copy(created = created)
				}
			}

			// Load statistics from service (cached or calculated)
			projectStatistics.load()
		}
	}

	override fun refreshStatistics() {
		scope.launch {
			_state.getAndUpdate { it.copy(isLoadingStats = true) }
			projectStatistics.recalculate()
		}
	}

	override fun isAtRoot() = contentRouter.isAtRoot()
	override fun shouldConfirmClose() = emptySet<CloseConfirm>()
	override fun getExportStoryFileName(format: String) =
		exportFileName(projectDef.name, exporters.forFormatOrDefault(format, disabledPlugins).fileExtension)

	override fun showProjectStats() = contentRouter.showProjectStats()
	override fun showProjectSettings() = contentRouter.showProjectSettings()

	override fun showTimelineSettings(timelineId: String) {
		showProjectSettings()
		(contentRouter.state.value.active.instance as? ProjectHome.ContentDestination.ProjectSettings)
			?.component?.timelineSettings?.editTimeline(timelineId)
	}

	override fun closeProject() {
		onCloseProject?.invoke()
	}

	override fun onBack() = contentRouter.onBack()
}

private val TIPS = listOf(
	NuxHint.ProjectHomeHelp,
	NuxHint.ProjectHomeExport,
	NuxHint.ProjectHomeSettings,
	NuxHint.ProjectHomeImages,
)
