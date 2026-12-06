package com.darkrockstudios.apps.hammer.common.data

import com.darkrockstudios.apps.hammer.base.http.writingactivity.DeviceLog
import com.darkrockstudios.apps.hammer.base.http.writingactivity.WritingSession
import com.darkrockstudios.apps.hammer.common.data.ExampleProjectRepository.Companion.EXAMPLE_DAYS
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.projectmetadata.ProjectMetadataDatasource
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournalDatasource
import com.darkrockstudios.apps.hammer.common.data.writingactivity.writeDeviceLog
import com.darkrockstudios.apps.hammer.common.dependencyinjection.injectDefaultDispatcher
import com.darkrockstudios.apps.hammer.common.dependencyinjection.injectMainDispatcher
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import io.github.aakira.napier.Napier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.datetime.*
import net.peanuuutz.tomlkt.Toml
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.module.Module
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant


expect val exampleProjectModule: Module

abstract class ExampleProjectRepository(
	protected val globalSettingsStore: GlobalSettingsStore,
	protected val fileSystem: FileSystem,
	private val toml: Toml,
	private val clock: Clock,
) : KoinComponent {
	protected val dispatcherMain by injectMainDispatcher()
	protected val dispatcherDefault by injectDefaultDispatcher()
	private val projectMetadataDatasource: ProjectMetadataDatasource by inject()
	private val scope = CoroutineScope(dispatcherDefault)

	fun shouldInstallFirstTime(): Boolean =
		!globalSettingsStore.globalSettings.nux.exampleProjectCreated

	/**
	 * The NUX flag alone is not enough (it is never cleared when the example is deleted or renamed),
	 * and the name alone is not enough (a user may name their own project this). Both together are.
	 */
	fun isExampleProject(projectDef: ProjectDef): Boolean =
		projectDef.name == PROJECT_NAME && globalSettingsStore.globalSettings.nux.exampleProjectCreated

	/**
	 * Replaces any existing example project, found at [existingProjectDir] when the caller knows where
	 * it is (it may have been moved into a group), with a fresh copy at the top level.
	 */
	fun install(existingProjectDir: HPath?) {
		removeExampleProject(existingProjectDir)
		platformInstall()
		// The bundled project.toml carries no id, so every install mints its own.
		val exampleDir = (projectsDir() / PROJECT_NAME).toHPath()
		if (fileSystem.exists(projectMetadataDatasource.getMetadataPath(exampleDir).toOkioPath())) {
			projectMetadataDatasource.loadProjectId(exampleDir)
		}

		scope.launch {
			fabricateExampleActivity()
			recordInstalled()
		}
	}

	/**
	 * The first-run install. Unlike [install] it never deletes: whatever already sits in the example's
	 * place, loadable or not, belongs to the user.
	 */
	fun installFirstTime() {
		if (fileSystem.exists(projectsDir() / PROJECT_NAME)) {
			Napier.i("Skipping the example project: its place is taken")
			return
		}
		install(null)
	}

	/** Whether the example was installed from an older [BUNDLE_REVISION] than this one. */
	fun isOutdated(): Boolean {
		val nux = globalSettingsStore.globalSettings.nux
		return nux.exampleProjectCreated && nux.exampleProjectRevision < BUNDLE_REVISION
	}

	fun hasSynced(projectDef: ProjectDef): Boolean =
		fileSystem.exists(projectDef.path.toOkioPath() / SyncJournalDatasource.SYNC_FILE_NAME)

	/** Records the example as installed from this [BUNDLE_REVISION]. */
	suspend fun recordInstalled() {
		globalSettingsStore.updateSettings {
			it.copy(nux = it.nux.copy(exampleProjectCreated = true, exampleProjectRevision = BUNDLE_REVISION))
		}
	}

	private fun removeExampleProject(existingProjectDir: HPath?) {
		fileSystem.deleteRecursively(existingProjectDir?.toOkioPath() ?: (projectsDir() / PROJECT_NAME))
	}

	protected abstract fun platformInstall()

	protected fun projectsDir(): Path =
		globalSettingsStore.globalSettings.projectsDirectory.toPath()

	@Suppress("TooGenericExceptionCaught") // Best-effort fabrication; any failure is logged
	private fun fabricateExampleActivity() {
		try {
			val sessions = generateExampleSessions(clock.now(), TimeZone.currentSystemDefault())
			val log = DeviceLog(deviceLabel = FABRICATED_DEVICE_LABEL, sessions = sessions)
			writeDeviceLog(projectsDir() / PROJECT_NAME, FABRICATED_DEVICE_ID, log, fileSystem, toml)
		} catch (e: Exception) {
			Napier.e("Failed to fabricate example writing activity", e)
		}
	}

	companion object {
		const val PROJECT_NAME = "Alice In Wonderland"
		const val EXAMPLE_PROJECT_FILE_NAME = "alice_in_wonderland_zip"

		/** Bump when the bundled project changes, so existing installs replace their copy on next start. */
		const val BUNDLE_REVISION = 1

		const val FABRICATED_DEVICE_ID = "example-author"
		const val FABRICATED_DEVICE_LABEL = "Example Author"
		const val EXAMPLE_SEED: Long = 0xA11CEL

		const val EXAMPLE_DAYS = 77 // 11 weeks

		/**
		 * Sprints-and-rest cadence over [EXAMPLE_DAYS] ending at [now], expressed
		 * in [tz]. Every session is sealed so [StatisticsService] counts it.
		 */
		internal fun generateExampleSessions(
			now: Instant,
			tz: TimeZone,
			seed: Long = EXAMPLE_SEED,
		): List<WritingSession> {
			val random = Random(seed)
			val today = now.toLocalDateTime(tz).date
			// Offsets in days back from today; 0 is today, EXAMPLE_DAYS-1 is the oldest day.
			// Walk backwards from today so the most recent day is always a writing day.
			val writingDays = mutableListOf<Int>()
			var cursor = 0
			while (cursor < EXAMPLE_DAYS) {
				val sprintLength = random.nextInt(2, 5) // 2..4 consecutive days
				repeat(sprintLength) {
					if (cursor < EXAMPLE_DAYS) {
						writingDays += cursor
						cursor++
					}
				}
				val restGap = random.nextInt(2, 6) // 2..5 day gap
				cursor += restGap
			}

			return writingDays.sorted().flatMap { offset ->
				val date = today.minus(offset, DateTimeUnit.DAY)
				val sessionCount = random.nextInt(1, 4) // 1..3 sessions
				List(sessionCount) {
					val startHour = random.nextInt(9, 21)
					val startMinute = random.nextInt(0, 60)
					val durationMinutes = random.nextInt(30, 91)
					val words = random.nextInt(1500, 2501)
					val startLocal: LocalDateTime = date.atTime(LocalTime(startHour, startMinute))
					val startInstant = startLocal.toInstant(tz)
					val endInstant = startInstant + durationMinutes.minutes
					WritingSession(
						startedAt = startInstant,
						endedAt = endInstant,
						wordsWritten = words,
						sealed = true,
					)
				}
			}.sortedBy { it.startedAt }
		}
	}
}
