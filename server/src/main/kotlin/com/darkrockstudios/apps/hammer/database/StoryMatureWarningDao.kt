package com.darkrockstudios.apps.hammer.database

import com.darkrockstudios.apps.hammer.utilities.injectIoDispatcher
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent

/**
 * Which stories the author marked as mature. A public reader of such a story gets an age warning
 * instead of it until they say they are 18 or over. A story with no row has no warning, the default.
 * [projectId] is the project's row id.
 */
class StoryMatureWarningDao(
	database: Database,
) : KoinComponent {

	private val ioDispatcher by injectIoDispatcher()
	private val queries = database.serverDatabase.storyMatureWarningQueries

	suspend fun isOn(projectId: Long): Boolean = withContext(ioDispatcher) {
		queries.isOn(projectId).executeAsOne()
	}

	suspend fun setOn(projectId: Long, on: Boolean): Unit = withContext(ioDispatcher) {
		if (on) queries.setOn(projectId) else queries.clear(projectId)
	}

	/** Which of [projectUuids] carry the warning, for the "18+" marks on story lists. */
	suspend fun flaggedAmong(projectUuids: Collection<String>): Set<String> {
		if (projectUuids.isEmpty()) return emptySet()
		return withContext(ioDispatcher) {
			queries.flaggedAmong(projectUuids.map { it.lowercase() }).executeAsList().mapNotNullTo(mutableSetOf()) { it }
		}
	}
}
