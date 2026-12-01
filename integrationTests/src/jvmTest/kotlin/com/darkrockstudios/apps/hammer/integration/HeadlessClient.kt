package com.darkrockstudios.apps.hammer.integration

import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.drafts.SceneDraftRepository
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.globalsettings.ServerSettings
import com.darkrockstudios.apps.hammer.common.data.closeProjectScope
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.openProjectScope
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneEditorService
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneRepository
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.ClientProjectSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.OnSyncLog
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import okio.Path
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.koin.core.scope.Scope
import org.koin.mp.KoinPlatform.getKoin

/**
 * Drives a fully wired client editor against the in-process Jetty server.
 *
 * Each instance:
 *   - creates a local project on the real filesystem (Okio `FileSystem.SYSTEM`),
 *   - writes [ServerSettings] pointing at the in-process server's port with the test's bearer token,
 *   - opens the project's Koin scope so the full sync pipeline is resolvable.
 *
 * The on-disk state under [projectPath] is what tests assert against.
 */
class HeadlessClient private constructor(
	val projectDef: ProjectDef,
	val scope: Scope,
) : KoinComponent {

	val projectPath: Path = projectDef.path.toOkioPath()

	val synchronizer: ClientProjectSynchronizer get() = scope.get()
	val sceneEditor: SceneRepository get() = scope.get()
	val sceneEditorService: SceneEditorService get() = scope.get()
	val draftRepository: SceneDraftRepository get() = scope.get()

	/**
	 * Runs a full sync against the server. Conflicts are routed through [resolveConflict],
	 * which selects which version "wins". Defaults to picking the server copy.
	 */
	suspend fun sync(
		onLog: OnSyncLog = { },
		resolveConflict: (ApiProjectEntity) -> ApiProjectEntity = { it },
	): Boolean {
		val s = synchronizer
		return s.sync(
			onProgress = { _, _ -> },
			onLog = onLog,
			onConflict = { conflict ->
				// `ClientProjectSynchronizer` expects the resolved entity back via the
				// internal channel rather than as a return value.
				s.resolveConflict(resolveConflict(conflict))
			},
			onComplete = { },
			onlyNew = false,
			onUnauthorized = { },
		)
	}

	private var closed = false

	/** Releases this editor's hold on the project scope, as closing the editor does. Idempotent. */
	fun close() {
		if (closed) return
		closed = true
		closeProjectScope(scope, projectDef)
	}

	/**
	 * Closes this client's project scope and opens a fresh one, as after its files were replaced.
	 * The def is read again, since a restore or account sync may have changed the id.
	 */
	suspend fun reopen(): HeadlessClient {
		close()
		val reread = checkNotNull(get<ProjectsRepository>().getProjects().find { it.path == projectDef.path }) {
			"Project '${projectDef.name}' is gone"
		}
		return opened(reread)
	}

	companion object {
		/** Opens the existing local project named [projectName], as the project list would. */
		suspend fun open(projectName: String): HeadlessClient {
			val projectDef = checkNotNull(getKoin().get<ProjectsRepository>().getProjects().find { it.name == projectName }) {
				"No local project '$projectName'"
			}
			return opened(projectDef)
		}

		/** Opens [projectDef]'s scope as an editor would. */
		private suspend fun opened(projectDef: ProjectDef): HeadlessClient {
			// `openProjectScope` is a suspend extension on KoinComponent; use a throwaway anchor.
			val anchor = object : KoinComponent {}
			return HeadlessClient(projectDef, with(anchor) { openProjectScope(projectDef) })
		}

		/**
		 * @param serverProjectId when set, the local project is created with this existing server
		 * project's id instead of a freshly minted one, i.e. a second device opening a project
		 * that already lives on the server. The local project name must differ from the first device's
		 * (they share one on-disk projects root) but both resolve to the same server project.
		 */
		suspend fun create(
			projectName: String,
			serverSettings: ServerSettings,
			serverProjectId: ProjectId? = null,
		): HeadlessClient {
			val koin = getKoin()
			val projectsRepository: ProjectsRepository = koin.get<ProjectsRepository>()
			val globalSettings: GlobalSettingsStore = koin.get<GlobalSettingsStore>()

			// A second device opening an existing server project must keep the never-synced
			// ProjectData baseline; only a genuinely new project gets the language seed.
			val createResult = projectsRepository.createProject(
				projectName,
				seedDefaultLanguage = serverProjectId == null,
				projectId = serverProjectId ?: ProjectId.randomUUID(),
			)
			check(isSuccess(createResult)) { "Failed to create local project: $createResult" }
			val projectDef: ProjectDef = createResult.data

			// Persist server settings BEFORE opening the scope so the sync pipeline
			// resolves an HttpClient that points at the test server.
			globalSettings.updateServerSettings(serverSettings)

			return opened(projectDef)
		}
	}
}
