package com.darkrockstudios.apps.hammer.account

import com.darkrockstudios.apps.hammer.Account_portrait
import com.darkrockstudios.apps.hammer.database.AccountPortraitDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/** An author's portrait: set on the dashboard, shown on their author page. */
class PortraitService(
	private val portraitDao: AccountPortraitDao,
	private val clock: Clock,
) {
	/** Stores [upload] when [PortraitImage] accepts it; otherwise any current portrait stays. */
	suspend fun setPortrait(userId: Long, upload: ByteArray): PortraitImage.Result {
		val result = withContext(Dispatchers.Default) { PortraitImage.process(upload) }
		if (result is PortraitImage.Result.Accepted) {
			portraitDao.put(userId, result.bytes, result.contentType, clock.now())
		}
		return result
	}

	suspend fun portrait(userId: Long): Account_portrait? = portraitDao.get(userId)

	/** Changes whenever the portrait does, for links that browsers may cache; null when there is none. */
	suspend fun version(userId: Long): Long? = portraitDao.updated(userId)?.toEpochMilliseconds()

	suspend fun removePortrait(userId: Long) = portraitDao.delete(userId)
}
