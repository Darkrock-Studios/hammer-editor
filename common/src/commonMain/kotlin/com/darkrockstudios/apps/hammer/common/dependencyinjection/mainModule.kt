package com.darkrockstudios.apps.hammer.common.dependencyinjection

import com.darkrockstudios.apps.hammer.base.di.dispatcherModule
import com.darkrockstudios.apps.hammer.base.http.NetworkJsonQualifier
import com.darkrockstudios.apps.hammer.base.http.createJsonSerializer
import com.darkrockstudios.apps.hammer.base.http.createNetworkJsonSerializer
import com.darkrockstudios.apps.hammer.common.components.images.ImagePickRequests
import com.darkrockstudios.apps.hammer.common.components.projecthome.ImportStoryUseCase
import com.darkrockstudios.apps.hammer.common.data.InstallExampleProjectUseCase
import com.darkrockstudios.apps.hammer.common.data.ProjectsDirectory
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.account.AccountReauthUseCase
import com.darkrockstudios.apps.hammer.common.data.account.AccountUseCase
import com.darkrockstudios.apps.hammer.common.data.changelog.ChangelogDatasource
import com.darkrockstudios.apps.hammer.common.data.changelog.ChangelogRepository
import com.darkrockstudios.apps.hammer.common.data.changelog.ResourceChangelogDatasource
import com.darkrockstudios.apps.hammer.common.data.drafts.SceneDraftRepository
import com.darkrockstudios.apps.hammer.common.data.drafts.SceneDraftsDatasource
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaDatasource
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaRepository
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaService
import com.darkrockstudios.apps.hammer.common.data.entitycatalog.BuildEntityCatalogUseCase
import com.darkrockstudios.apps.hammer.common.data.entitycatalog.EntityCatalog
import com.darkrockstudios.apps.hammer.common.data.exampleProjectModule
import com.darkrockstudios.apps.hammer.common.data.globalsearch.SearchProjectUseCase
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.nux.NuxDatasource
import com.darkrockstudios.apps.hammer.common.data.nux.NuxFilesystemDatasource
import com.darkrockstudios.apps.hammer.common.data.nux.NuxRepository
import com.darkrockstudios.apps.hammer.common.data.nux.ResolveIntroUseCase
import com.darkrockstudios.apps.hammer.common.data.globalsettings.datasource.GlobalSettingsDatasource
import com.darkrockstudios.apps.hammer.common.data.globalsettings.datasource.GlobalSettingsFilesystemDatasource
import com.darkrockstudios.apps.hammer.common.data.projectplugins.ProjectDisabledPluginsUseCase
import com.darkrockstudios.apps.hammer.common.data.projectplugins.ProjectPluginsDatasource
import com.darkrockstudios.apps.hammer.common.data.projectplugins.ProjectPluginsRepository
import com.darkrockstudios.apps.hammer.common.data.references.ImageReferenceRewriter
import com.darkrockstudios.apps.hammer.common.data.secrets.secretDatasourceModule
import com.darkrockstudios.apps.hammer.common.data.globalsettings.datasource.ServerSettingsDatasource
import com.darkrockstudios.apps.hammer.common.data.globalsettings.datasource.ServerSettingsFilesystemDatasource
import com.darkrockstudios.apps.hammer.common.data.globalsettings.datasource.authTokenDatasourceModule
import com.darkrockstudios.apps.hammer.common.data.groupmetadata.GroupMetadataDatasource
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.id.datasources.EncyclopediaIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.ImageIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.NotesIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.SceneDraftIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.SceneIdDatasource
import com.darkrockstudios.apps.hammer.common.data.id.datasources.TimeLineEventIdDatasource
import com.darkrockstudios.apps.hammer.common.data.ideasrepository.IdeasDatasource
import com.darkrockstudios.apps.hammer.common.data.ideasrepository.IdeasRepository
import com.darkrockstudios.apps.hammer.common.data.ideasrepository.PromoteIdeaUseCase
import com.darkrockstudios.apps.hammer.common.data.ideasrepository.StoryIdeaCodec
import com.darkrockstudios.apps.hammer.common.data.importer.MarkdownStoryImporter
import com.darkrockstudios.apps.hammer.common.data.importer.RtfStoryImporter
import com.darkrockstudios.apps.hammer.common.data.importer.StoryImporterRegistry
import com.darkrockstudios.apps.hammer.common.data.export.ExportStoryUseCase
import com.darkrockstudios.apps.hammer.common.data.export.StoryExporterRegistry
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.ImagesDatasource
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.ImagesRepository
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.ImagesService
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesDatasource
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.notesrepository.QuickNoteCaptureUseCase
import com.darkrockstudios.apps.hammer.common.data.projectbackup.ProjectBackupService
import com.darkrockstudios.apps.hammer.common.data.duplicateids.DuplicateIdService
import com.darkrockstudios.apps.hammer.common.data.duplicateids.ResolveDuplicateIdUseCase
import com.darkrockstudios.apps.hammer.common.data.duplicateids.ProjectFileRationalizer
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataConflictBroker
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataDatasource
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataRepository
import com.darkrockstudios.apps.hammer.common.data.projectmetadata.ProjectMetadataDatasource
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsService
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.ProjectStatisticsCacheReader
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.StatisticsDatasource
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.StatisticsRepository
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.ProjectStatisticsUseCase
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.StatisticsService
import com.darkrockstudios.apps.hammer.common.data.protocolmismatch.ProtocolMismatchRepository
import com.darkrockstudios.apps.hammer.common.server.HammerServiceClient
import com.darkrockstudios.apps.hammer.common.server.ServicesApi
import com.darkrockstudios.apps.hammer.common.data.references.AutoConfirmReferencesUseCase
import com.darkrockstudios.apps.hammer.common.data.references.BackfillEntryReferencesUseCase
import com.darkrockstudios.apps.hammer.common.data.references.CleanupReferencesOnEntryDeleteUseCase
import com.darkrockstudios.apps.hammer.common.data.references.NameMatcher
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.rename.RenameEntryUseCase
import com.darkrockstudios.apps.hammer.common.data.references.ReferenceIndexConfig
import com.darkrockstudios.apps.hammer.common.data.references.ReferenceIndexDatasource
import com.darkrockstudios.apps.hammer.common.data.references.ReferenceIndexRepository
import com.darkrockstudios.apps.hammer.common.data.references.ReferenceIndexService
import com.darkrockstudios.apps.hammer.common.data.references.ReferenceRemapper
import com.darkrockstudios.apps.hammer.common.data.references.SceneMetadataReferenceRemapper
import com.darkrockstudios.apps.hammer.common.data.references.ScrubInvalidReferencesUseCase
import com.darkrockstudios.apps.hammer.common.data.references.TimelineReferenceRemapper
import com.darkrockstudios.apps.hammer.common.data.references.WholeWordCaseSensitiveMatcher
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneContentRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneDatasource
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneEditorService
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneMetadataRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.scenemetadata.SceneMetadataDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.AccountSyncDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.ClientAccountSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.ProjectAttributeSyncPhase
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.groups.GroupSyncPhase
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.AccountSessionLock
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.AccountSyncLock
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.ProjectSyncToggle
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.SharedProjectParker
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.SyncAccountUseCase
import com.darkrockstudios.apps.hammer.common.data.sync.ideassync.ClientIdeasSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.ideassync.IdeasSyncDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ClientProjectSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.EntityReIdService
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.EntitySynchronizers
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectCreateResolver
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ProjectSyncGateRepository
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournalDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.BackupOperation
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.CollateIdsOperation
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.EntityDeleteOperation
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncStatisticsRefresher
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.EntityTransferOperation
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.FetchLocalDataOperation
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.FetchServerDataOperation
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.FinalizeSyncOperation
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.IdConflictResolutionOperation
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.PrepareForSyncOperation
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.ProjectDataSyncOperation
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.operations.WritingActivitySyncOperation
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers.ClientEncyclopediaSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers.ClientImageSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers.ClientNoteSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers.ClientSceneDraftSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers.ClientSceneSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers.ClientTimelineSynchronizer
import com.darkrockstudios.apps.hammer.common.data.tagindex.AccountTagService
import com.darkrockstudios.apps.hammer.common.data.tagindex.TagIndexService
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineDatasource
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineRepository
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimelineSelectionSetting
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimelineService
import com.darkrockstudios.apps.hammer.common.data.versioncheck.GithubVersionCheckDatasource
import com.darkrockstudios.apps.hammer.common.data.versioncheck.VersionCheckDatasource
import com.darkrockstudios.apps.hammer.common.data.versioncheck.VersionCheckRepository
import com.darkrockstudios.apps.hammer.common.data.writingactivity.WritingActivityDatasource
import com.darkrockstudios.apps.hammer.common.data.writingactivity.WritingActivityRepository
import com.darkrockstudios.apps.hammer.common.data.writingactivity.WritingSessionTracker
import com.darkrockstudios.apps.hammer.common.fileio.externalFileIoModule
import com.darkrockstudios.apps.hammer.common.fileio.okio.ContainedFileSystem
import com.darkrockstudios.apps.hammer.common.getCacheDirectory
import com.darkrockstudios.apps.hammer.common.getConfigDirectory
import com.darkrockstudios.apps.hammer.common.getPlatformFilesystem
import com.darkrockstudios.apps.hammer.common.platformDefaultDispatcher
import com.darkrockstudios.apps.hammer.common.platformIoDispatcher
import com.darkrockstudios.apps.hammer.common.platformMainDispatcher
import com.darkrockstudios.apps.hammer.common.server.ProjectDataApi
import com.darkrockstudios.apps.hammer.common.server.ServerAccountApi
import com.darkrockstudios.apps.hammer.common.server.ServerAdminApi
import com.darkrockstudios.apps.hammer.common.server.ServerIdeasApi
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import com.darkrockstudios.apps.hammer.common.server.ServerProjectsApi
import com.darkrockstudios.apps.hammer.common.server.WritingActivityApi
import com.darkrockstudios.apps.hammer.common.spellcheck.ProjectDictionaryUseCase
import com.darkrockstudios.apps.hammer.common.spellcheck.ProjectSpellCheckService
import com.darkrockstudios.apps.hammer.common.spellcheck.SpellCheckRepository
import com.russhwolf.settings.Settings
import io.ktor.client.HttpClient
import kotlinx.serialization.json.Json
import net.peanuuutz.tomlkt.Toml
import okio.FileSystem
import okio.Path
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import okio.Path.Companion.toPath
import org.koin.core.qualifier.named
import org.koin.dsl.bind
import org.koin.dsl.module
import org.koin.plugin.module.dsl.create
import org.koin.plugin.module.dsl.factory
import org.koin.plugin.module.dsl.scoped
import org.koin.plugin.module.dsl.single
import kotlin.time.Clock

const val DISPATCHER_MAIN = "main-dispatcher"
const val DISPATCHER_DEFAULT = "default-dispatcher"
const val DISPATCHER_IO = "io-dispatcher"

/** Unguarded platform [FileSystem] for user-chosen external write targets (exports). */
const val RAW_FILESYSTEM = "raw-filesystem"

/**
 * This is the main module containing most of the DI objects
 */
val mainModule = module {
	includes(externalFileIoModule)
	includes(authTokenDatasourceModule)
	includes(secretDatasourceModule)
	includes(exampleProjectModule)

	// Dispatchers live in a plugin-less module (see dispatcherModule): three same-type
	// qualified definitions would otherwise collapse to one K/N hint signature under
	// compileSafety and break the iOS klib link.
	includes(
		dispatcherModule(
			mainQualifier = DISPATCHER_MAIN,
			defaultQualifier = DISPATCHER_DEFAULT,
			ioQualifier = DISPATCHER_IO,
			mainDispatcher = platformMainDispatcher,
			defaultDispatcher = platformDefaultDispatcher,
			ioDispatcher = platformIoDispatcher,
		)
	)

	single { Clock.System } bind Clock::class

	single<NameMatcher> { WholeWordCaseSensitiveMatcher() }
	single { ReferenceIndexConfig.default() }

	includes(platformModule)

	single<ProtocolMismatchRepository>()
	single { createHttpClient(get(), get(NetworkJsonQualifier)) } bind HttpClient::class
	single<ServerAccountApi>()
	single<HammerServiceClient> { ServicesApi(get(), get(), get()) }
	single<ServerProjectApi> {
		ServerProjectApi(
			httpClient = get(),
			globalSettingsStore = get(),
			json = get(NetworkJsonQualifier),
			strRes = get(),
		)
	}
	single<ServerProjectsApi>()
	single<WritingActivityApi>()
	single<ProjectDataApi> {
		ProjectDataApi(
			httpClient = get(),
			globalSettingsStore = get(),
			json = get(NetworkJsonQualifier),
			strRes = get(),
		)
	}
	single<ServerIdeasApi> {
		ServerIdeasApi(
			httpClient = get(),
			globalSettingsStore = get(),
			json = get(NetworkJsonQualifier),
			strRes = get(),
		)
	}
	single<ServerAdminApi>()

	single<ServerSettingsFilesystemDatasource>() bind ServerSettingsDatasource::class
	single<GlobalSettingsFilesystemDatasource>()
	single<GlobalSettingsStore>()
	single<NuxFilesystemDatasource>() bind NuxDatasource::class
	single { NuxRepository(get(), get()) }
	factory<ResolveIntroUseCase>()
	factory<InstallExampleProjectUseCase>()
	single<ProjectPluginsDatasource>()
	single<ProjectPluginsRepository>()

	// Only the protocol mismatch dialog checks GitHub, and only once the user has already
	// connected to a sync server. Nothing on the app-load path may use this.
	single<GithubVersionCheckDatasource> {
		GithubVersionCheckDatasource(http = get(), json = get(NetworkJsonQualifier))
	} bind VersionCheckDatasource::class
	single<VersionCheckRepository>()

	single<ResourceChangelogDatasource>() bind ChangelogDatasource::class
	single<ChangelogRepository>()

	factory<AccountUseCase>()
	factory<AccountReauthUseCase>()
	single<AccountSyncLock>()
	single<AccountSessionLock>()
	factory<SyncAccountUseCase>()
	factory<ProjectSyncToggle>()
	factory<SharedProjectParker>()
	single<ProjectSyncGateRepository>()

	single(named(RAW_FILESYSTEM)) { getPlatformFilesystem() } bind FileSystem::class

	// Default filesystem: guards every write against the app's managed storage roots.
	single<FileSystem> {
		val koin = getKoin()
		ContainedFileSystem(getPlatformFilesystem()) { managedStorageRoots(koin) }
	}

	single {
		ProjectsRepository(get(), get(), get(), get(), get(), get(), get()).also {
			// Registered as the repository is made, so ids re-minted at startup carry choices along.
			get<ProjectPluginsRepository>().followProjectChanges(it)
		}
	}

	single<StoryIdeaCodec>()
	single<ProjectsDirectory> {
		val settingsStore = get<GlobalSettingsStore>()
		ProjectsDirectory { settingsStore.globalSettings.projectsDirectory.toPath().toHPath() }
	}
	single<IdeasDatasource>()
	single<IdeasSyncDatasource>()
	single<IdeasRepository>()
	factory<PromoteIdeaUseCase>()
	factory<QuickNoteCaptureUseCase>()

	single<AccountTagService>()

	single { create(::createTomlSerializer) } bind Toml::class

	single { create(::createJsonSerializer) } bind Json::class
	single(NetworkJsonQualifier) { createNetworkJsonSerializer() }

	single<ClientIdeasSynchronizer>()
	single<AccountSyncDatasource>()
	single<ProjectCreateResolver>()
	single<GroupSyncPhase>()
	single<ProjectAttributeSyncPhase>()
	single<ClientAccountSynchronizer>()
	single<ProjectsService>()

	single<ProjectBackupService>()

	single<ProjectMetadataDatasource>()
	single<GroupMetadataDatasource>()

	single<ProjectStatisticsCacheReader>()

	single { create(::Settings) } bind Settings::class
	single<TimelineSelectionSetting>()

	includes(migratorModule)

	single<SpellCheckRepository>()

	single { StoryImporterRegistry(listOf(MarkdownStoryImporter(), RtfStoryImporter())) }
	// Formats come from bound StoryExporters and from ExporterSources such as runtime plugins; the built-in ones are always present.
	single { StoryExporterRegistry(getAll(), getAll()) }

	scope<ProjectDefScope> {
		scoped<ProjectDef> { checkNotNull(getSource<ProjectDefScope>()).projectDef }

		scoped<SceneDatasource>()
		scoped<SceneContentRepository>()
		scoped<SceneRepository>()
		scoped<SceneEditorService>()
		scoped<ImportStoryUseCase>()
		// Export writes to a user-chosen path, so it uses the unguarded filesystem.
		scoped {
			ExportStoryUseCase(
				sceneEditorRepository = get(),
				exporters = get(),
				projectPlugins = get(),
				projectDataDatasource = get(),
				imagesRepository = get(),
				fileSystem = get(named(RAW_FILESYSTEM)),
				localeResolver = get(),
				strRes = get(),
				globalSettingsStore = get(),
			)
		}
		scoped<SceneDraftsDatasource>()
		scoped<SceneDraftRepository>()
		scoped<SceneMetadataDatasource>()
		scoped<SceneMetadataRepository>()

		factory<SceneIdDatasource>()
		factory<NotesIdDatasource>()
		factory<EncyclopediaIdDatasource>()
		factory<TimeLineEventIdDatasource>()
		factory<SceneDraftIdDatasource>()
		factory<ImageIdDatasource>()
		scoped<IdAllocator>()

		scoped<NotesDatasource>()
		scoped<NotesRepository>()

		factory<ImagesDatasource>()
		scoped<ImagesRepository>()
		scoped<ImagesService>()
		scoped<ImagePickRequests>()

		factory<EncyclopediaDatasource>()
		scoped<EncyclopediaRepository>()
		scoped<EncyclopediaService>()

		scoped<TimeLineDatasource>()
		scoped<TimeLineRepository>()
		scoped<TimelineService>()

		scoped<SearchProjectUseCase>()

		scoped<StatisticsDatasource>()
		scoped<StatisticsRepository>()
		scoped<StatisticsService>()
		scoped<ProjectStatisticsUseCase>()
		scoped<SyncStatisticsRefresher>()

		scoped<WritingActivityDatasource>()
		scoped<WritingActivityRepository>()
		scoped<WritingSessionTracker>()

		scoped<ProjectDataDatasource>()
		scoped<ProjectDataRepository>()
		scoped { ProjectDisabledPluginsUseCase(get(), get(), get(), getAll()) }
		scoped<ProjectDataConflictBroker>()
		scoped<ProjectSpellCheckService>()
		factory<ProjectDictionaryUseCase>()

		scoped<ReferenceIndexDatasource>()
		scoped<ReferenceIndexRepository>()
		scoped<ReferenceIndexService>()

		scoped<TagIndexService>()
		scoped<BuildEntityCatalogUseCase>() bind EntityCatalog::class
		scoped<ScrubInvalidReferencesUseCase>()
		scoped<AutoConfirmReferencesUseCase>()
		scoped<BackfillEntryReferencesUseCase>()
		scoped<RenameEntryUseCase>()
		scoped<CleanupReferencesOnEntryDeleteUseCase>()
		scoped<SceneMetadataReferenceRemapper>() bind ReferenceRemapper::class
		scoped<ImageReferenceRewriter>()
		scoped<TimelineReferenceRemapper>()

		scoped<SyncJournalDatasource>()

		scoped<ClientSceneSynchronizer>()
		scoped<ClientNoteSynchronizer>()
		scoped<ClientTimelineSynchronizer>()
		scoped<ClientEncyclopediaSynchronizer>()
		scoped<ClientSceneDraftSynchronizer>()
		scoped<ClientImageSynchronizer>()

		factory<PrepareForSyncOperation>()
		factory<FetchLocalDataOperation>()
		factory<FetchServerDataOperation>()
		factory<CollateIdsOperation>()
		factory<BackupOperation>()
		factory<IdConflictResolutionOperation>()
		factory<EntityDeleteOperation>()
		factory<EntityTransferOperation>()
		factory<WritingActivitySyncOperation>()
		factory<ProjectDataSyncOperation>()
		factory<FinalizeSyncOperation>()

		scoped<SyncJournal>()
		scoped<ClientProjectSynchronizer>()

		scoped<ProjectFileRationalizer>()
		scoped<DuplicateIdService>()
		scoped<ResolveDuplicateIdUseCase>()

		scoped<EntitySynchronizers>()
		scoped<EntityReIdService>()
	}
}

/**
 * Managed storage roots checked by [ContainedFileSystem]: cache, config, and the
 * (user-relocatable, resolved per call) projects directory. Projects resolution
 * degrades gracefully — store, then persisted settings, then default — so a guarded
 * write can resolve the root before settings are loaded.
 *
 * This chain does NOT make construction-time writes safe: Koin re-enters a still-
 * constructing singleton instead of throwing, so a guarded write fired from
 * [GlobalSettingsStore]'s own construction recurses here forever (the fallbacks never
 * run). The real guarantee is upstream — the store performs no guarded writes during
 * construction (see GlobalSettingsFilesystemDatasource). Keep it that way.
 */
internal fun managedStorageRoots(koin: org.koin.core.Koin): List<Path> {
	val cacheRoot = getCacheDirectory().toPath()
	val configRoot = getConfigDirectory().toPath()

	val projectsRoot = runCatching {
		koin.get<GlobalSettingsStore>().globalSettings.projectsDirectory.toPath()
	}.recoverCatching {
		koin.get<GlobalSettingsDatasource>().loadSettings().projectsDirectory.toPath()
	}.getOrElse {
		GlobalSettingsStore.defaultProjectDir()
	}

	return listOf(cacheRoot, configRoot, projectsRoot)
}