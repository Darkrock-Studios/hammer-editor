package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.common.data.sync.accountsync.ClientAccountSynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogLevel
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncLogMessage
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.common.util.StrRes
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path
import okio.Path.Companion.toPath
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.koin.core.context.loadKoinModules
import org.koin.core.context.unloadKoinModules
import org.koin.dsl.module
import org.koin.test.get
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A new project named like a project renamed on another install, through the real account
 * synchronizer and a real server. As in [GroupsTwoInstallSyncTest], an install is a projects root.
 */
class ProjectNameTakenTwoInstallSyncTest : RoundTripTestBase() {

	private val installA: Path = "/clientA/projects".toPath()
	private val installB: Path = "/clientB/projects".toPath()

	private val settingsStore: GlobalSettingsStore get() = get()
	private val projectsRepository: ProjectsRepository get() = get()

	/** Sync log lines name their string resource, so a run's log reads without Compose Resources. */
	private val keyedStrRes = module {
		single<StrRes> {
			object : StrRes {
				override suspend fun get(str: StringResource): String = str.key
				override suspend fun get(str: StringResource, vararg args: Any): String =
					"${str.key}(${args.joinToString()})"
				override suspend fun get(str: PluralStringResource, quantity: Int, vararg args: Any): String =
					"${str.key}[$quantity](${args.joinToString()})"
			}
		}
	}

	@BeforeEach
	fun loadKeyedStrRes() {
		loadKoinModules(keyedStrRes)
	}

	@AfterEach
	fun unloadKeyedStrRes() {
		unloadKoinModules(keyedStrRes)
	}

	private suspend fun switchInstall(root: Path) {
		fileSystem.createDirectories(root)
		settingsStore.updateSettings { it.copy(projectsDirectory = root.toString()) }
		settingsStore.updateServerSettings(makeServerSettings())
		withTimeout(5_000) {
			while (projectsRepository.getProjectsDirectory().toOkioPath() != root) delay(10)
		}
	}

	/** Runs account sync on [install]; fails on an unsuccessful sync, and on any ERROR line unless [allowErrors]. */
	private suspend fun sync(install: Path, label: String, allowErrors: Boolean = false): List<SyncLogMessage> {
		switchInstall(install)
		val log = mutableListOf<SyncLogMessage>()
		val ok = get<ClientAccountSynchronizer>().syncProjects(onLog = { log += it }, onUnauthorized = {})
		println("---- $label ----")
		log.forEach { println("  [${it.level}] ${it.message}") }
		assertTrue(ok, "$label: account sync failed")
		if (!allowErrors) {
			assertEquals(emptyList(), log.filter { it.level == SyncLogLevel.ERROR }, "$label: sync logged errors")
		}
		return log
	}

	private suspend fun projectIdsByName(install: Path): Map<String, ProjectId> {
		switchInstall(install)
		return projectsRepository.getProjectTree().projects.associate { it.name to it.id }
	}

	@Test
	@Timeout(value = 120)
	fun `a new project named like a project renamed elsewhere is renamed aside and both converge`() = runBlocking {
		switchInstall(installA)
		assertTrue(isSuccess(projectsRepository.createProject("Draft", seedDefaultLanguage = false)))
		sync(installA, "A pushes Draft")
		sync(installB, "B pulls Draft")

		switchInstall(installA)
		val draft = projectsRepository.getProjectTree().projects.single { it.name == "Draft" }
		assertTrue(isSuccess(projectsRepository.renameProject(draft, "Novel")))
		sync(installA, "A pushes the rename to Novel")

		// B has not seen the rename, and its own new project takes the name first.
		switchInstall(installB)
		assertTrue(isSuccess(projectsRepository.createProject("Novel", seedDefaultLanguage = false)))
		val newNovel = projectsRepository.getProjectTree().projects.single { it.name == "Novel" }
		// Taking "Novel" for Draft is refused while B's own Novel holds the folder name.
		val first = sync(installB, "B: rename blocked, new Novel renamed aside", allowErrors = true)
		assertTrue(
			first.any { it.message == "sync_log_account_project_renamed_name_taken(Novel, Novel (2))" },
			"B should rename its new project aside",
		)

		sync(installB, "B takes Novel for Draft")
		sync(installA, "A pulls Novel (2)")

		val expected = mapOf("Novel" to draft.id, "Novel (2)" to newNovel.id)
		assertEquals(expected, projectIdsByName(installA), "install A")
		assertEquals(expected, projectIdsByName(installB), "install B")
	}
}
