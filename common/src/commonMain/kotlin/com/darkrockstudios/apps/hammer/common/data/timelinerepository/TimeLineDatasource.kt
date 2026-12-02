package com.darkrockstudios.apps.hammer.common.data.timelinerepository

import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.dependencyinjection.injectIoDispatcher
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.writeAtomically
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import net.peanuuutz.tomlkt.Toml
import okio.FileNotFoundException
import okio.FileSystem
import org.koin.core.component.KoinComponent

class TimeLineDatasource(
	private val fileSystem: FileSystem,
	private val toml: Toml,
) : KoinComponent {
	private val ioDispatcher by injectIoDispatcher()

	suspend fun loadTimeline(projectDef: ProjectDef): TimeLineContainer =
		withContext(ioDispatcher) {
			val path = getTimelineFile(projectDef)
			return@withContext loadTimeline(path, fileSystem, toml)
		}

	private suspend fun getTimelineFile(projectDef: ProjectDef): HPath =
		withContext(ioDispatcher) {
			val directory = getTimelineDir(projectDef).toOkioPath()

			if (!fileSystem.exists(directory)) {
				fileSystem.createDirectories(directory)
			}
			return@withContext getTimelineFilePath(projectDef)
		}

	suspend fun storeTimeline(timeLine: TimeLineContainer, projectDef: ProjectDef): Unit =
		withContext(ioDispatcher) {
			storeTimeline(getTimelineFile(projectDef), fileSystem, toml, timeLine)
		}

	companion object {
		private const val TIMELINE_FILENAME = "timeline.toml"
		const val TIMELINE_DIRECTORY = "timeline"

		fun getTimelineDir(projectDef: ProjectDef): HPath {
			return (projectDef.path.toOkioPath() / TIMELINE_DIRECTORY).toHPath()
		}

		fun getTimelineFilePath(projectDef: ProjectDef): HPath {
			return (getTimelineDir(projectDef).toOkioPath() / TIMELINE_FILENAME).toHPath()
		}

		/** Leaves null fields out of the file; decoding with any [Toml] still accepts them. */
		private fun timelineToml(toml: Toml): Toml = Toml(from = toml) { explicitNulls = false }

		/**
		 * Replaces the file atomically, so a reader sees the old timeline or the new one, never a
		 * half-written file, and a failed save keeps the old one. The caller makes sure the parent
		 * directory exists.
		 */
		fun storeTimeline(hpath: HPath, fileSystem: FileSystem, toml: Toml, container: TimeLineContainer) {
			fileSystem.writeAtomically(hpath.toOkioPath()) {
				writeUtf8(timelineToml(toml).encodeToString(container))
			}
		}

		/** Missing or corrupt file means an empty timeline. */
		fun loadTimeline(hpath: HPath, fileSystem: FileSystem, toml: Toml): TimeLineContainer =
			loadTimelineOrNull(hpath, fileSystem, toml) ?: TimeLineContainer(emptyList())

		/**
		 * Null when the file exists but can't be decoded, for callers that must not mistake
		 * an unreadable timeline for an empty one. A missing or blank file is an empty timeline.
		 */
		@Suppress("SwallowedException")
		fun loadTimelineOrNull(hpath: HPath, fileSystem: FileSystem, toml: Toml): TimeLineContainer? {
			val path = hpath.toOkioPath()
			if (!fileSystem.exists(path)) return TimeLineContainer(emptyList())

			return try {
				fileSystem.read(path) {
					val timelineToml = readUtf8()
					if (timelineToml.isNotBlank()) {
						toml.decodeFromString(timelineToml)
					} else {
						TimeLineContainer(emptyList())
					}
				}
			} catch (e: FileNotFoundException) {
				TimeLineContainer(emptyList())
			} catch (e: SerializationException) {
				null
			} catch (e: IllegalArgumentException) {
				null
			} catch (e: IllegalStateException) {
				null
			}
		}
	}
}