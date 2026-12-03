package com.darkrockstudios.apps.hammer.database

import com.darkrockstudios.apps.hammer.Account_portrait
import com.darkrockstudios.apps.hammer.utilities.injectIoDispatcher
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import kotlin.time.Instant

class AccountPortraitDao(
	database: Database,
) : KoinComponent {

	private val ioDispatcher by injectIoDispatcher()
	private val queries = database.serverDatabase.accountPortraitQueries

	suspend fun get(userId: Long): Account_portrait? = withContext(ioDispatcher) {
		queries.getByUserId(userId).executeAsOneOrNull()
	}

	/** When the portrait last changed, or null when there is none. */
	suspend fun updated(userId: Long): Instant? = withContext(ioDispatcher) {
		queries.getUpdated(userId).executeAsOneOrNull()
	}

	/** When each of [userIds] that has a portrait last changed it. */
	suspend fun updated(userIds: Collection<Long>): Map<Long, Instant> {
		if (userIds.isEmpty()) return emptyMap()
		return withContext(ioDispatcher) {
			queries.getUpdatedForUsers(userIds).executeAsList().associate { it.user_id to it.updated }
		}
	}

	suspend fun put(userId: Long, image: ByteArray, contentType: String, updated: Instant) = withContext(ioDispatcher) {
		queries.upsert(userId = userId, image = image, contentType = contentType, updated = updated)
	}

	suspend fun delete(userId: Long) = withContext(ioDispatcher) {
		queries.deleteForUser(userId)
	}
}
