package com.darkrockstudios.apps.hammer.story

import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.database.ProjectDao
import com.darkrockstudios.apps.hammer.database.StoryMatureWarningDao
import com.darkrockstudios.apps.hammer.project.OwnerId
import com.darkrockstudios.apps.hammer.project.UncheckedOwner

/** The stories their authors marked as mature, which public readers see only past an age warning. */
class StoryMatureWarningRepository(
	private val storyMatureWarningDao: StoryMatureWarningDao,
	private val projectDao: ProjectDao,
) {
	suspend fun isOn(projectRowId: Long): Boolean = storyMatureWarningDao.isOn(projectRowId)

	/** Whether the story [projectUuid] owned by [ownerId] carries the warning; false when there is no such story. */
	@OptIn(UncheckedOwner::class)
	suspend fun isOn(ownerId: Long, projectUuid: ProjectId): Boolean {
		val rowId = projectDao.getProjectIdOrNull(OwnerId.unchecked(ownerId), projectUuid) ?: return false
		return storyMatureWarningDao.isOn(rowId)
	}

	suspend fun setOn(projectRowId: Long, on: Boolean) = storyMatureWarningDao.setOn(projectRowId, on)

	/** Which of [projectUuids] carry the warning, lowercased, for the "18+" marks on story lists. */
	suspend fun flaggedAmong(projectUuids: Collection<String>): Set<String> =
		storyMatureWarningDao.flaggedAmong(projectUuids)
}
