package com.darkrockstudios.apps.hammer.account

import com.darkrockstudios.apps.hammer.Account_portrait
import com.darkrockstudios.apps.hammer.database.AccountPortraitDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Clock

// One portrait at a time, process-wide: even subsampled, a decode can hold a raster of 100 MB or more.
private val portraitProcessing = Dispatchers.IO.limitedParallelism(1)

/** An author's portrait: set on the dashboard, shown as their avatar. */
class PortraitService(
	private val portraitDao: AccountPortraitDao,
	private val clock: Clock,
) {
	/** Stores [upload] when [PortraitImage] accepts it; otherwise any current portrait stays. */
	suspend fun setPortrait(userId: Long, upload: ByteArray): PortraitImage.Result {
		val result = withContext(portraitProcessing) { PortraitImage.process(upload) }
		if (result is PortraitImage.Result.Accepted) {
			portraitDao.put(userId, result.bytes, result.contentType, clock.now())
		}
		return result
	}

	suspend fun portrait(userId: Long): Account_portrait? = portraitDao.get(userId)

	/** Changes whenever the portrait does, for links and validators; null when there is none. */
	suspend fun version(userId: Long): Long? = portraitDao.updated(userId)?.toEpochMilliseconds()

	/** [version] for each of [userIds] that has a portrait, in one query. */
	suspend fun versions(userIds: Collection<Long>): Map<Long, Long> =
		portraitDao.updated(userIds).mapValues { it.value.toEpochMilliseconds() }

	suspend fun removePortrait(userId: Long) = portraitDao.delete(userId)
}
