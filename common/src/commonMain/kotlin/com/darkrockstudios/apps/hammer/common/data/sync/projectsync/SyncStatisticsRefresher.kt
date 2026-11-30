package com.darkrockstudios.apps.hammer.common.data.sync.projectsync

import com.darkrockstudios.apps.hammer.common.data.projectstatistics.ProjectStatisticsUseCase
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.StatisticsRepository
import com.darkrockstudios.apps.hammer.common.data.references.ReferenceIndexRepository
import io.github.aakira.napier.Napier
import kotlin.coroutines.cancellation.CancellationException

/**
 * Keeps a project's cached statistics and reference index in step with a sync. An edit on this device
 * marks them stale through the editor, but a sync writes what it brings in straight to disk, so it has
 * to mark them itself.
 *
 * The sync's steps call in before they change local data, so the mark is saved even if the sync stops
 * before it finishes; at the end, [refreshIfStale] recounts once, so the project list shows the synced
 * numbers without the project being opened.
 */
class SyncStatisticsRefresher(
	private val statisticsRepository: StatisticsRepository,
	private val referenceIndexRepository: ReferenceIndexRepository,
	private val projectStatisticsUseCase: ProjectStatisticsUseCase,
) {
	// Unlike the caches' own marks, a recount partway through the sync doesn't clear this.
	private var contentStale = false

	/**
	 * The sync stored, replaced, removed or re-IDed something the caches count (a scene, encyclopedia
	 * entry, note or timeline event), or is about to.
	 */
	suspend fun contentChanged() {
		contentStale = true
		mark { referenceIndexRepository.markDirtyNow() }
		mark { statisticsRepository.markDirtyNow() }
	}

	/** The sync is about to change the project's word count goal. */
	suspend fun goalChanged() {
		contentStale = true
		mark { statisticsRepository.markDirtyNow() }
	}

	/** The sync changed writing activity, this device's or another's. */
	suspend fun activityChanged() {
		mark { statisticsRepository.markDirtyNow() }
	}

	/** The caches can be rebuilt, so failing to mark one must not fail the sync. */
	private suspend fun mark(write: suspend () -> Unit) {
		try {
			write()
		} catch (e: CancellationException) {
			throw e
		} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
			Napier.w("A cache could not be marked stale during sync", e)
		}
	}

	/**
	 * Recounts if anything marked the statistics stale: this sync, or an earlier one whose mark is saved
	 * on disk but not known to this project scope. If the recount fails they stay stale for next time.
	 */
	suspend fun refreshIfStale() {
		if (!contentStale && !statisticsRepository.isDirty.value && !savedAsStale()) return
		try {
			if (contentStale) projectStatisticsUseCase.recalculate() else projectStatisticsUseCase.load()
			contentStale = false
		} catch (e: CancellationException) {
			throw e
		} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
			Napier.w("Statistics could not be recounted after sync; they stay marked stale", e)
		}
	}

	/** Whether the saved statistics are marked stale. One that can't be read is recounted to be safe. */
	private suspend fun savedAsStale(): Boolean =
		try {
			statisticsRepository.loadStatistics()?.isDirty == true
		} catch (e: CancellationException) {
			throw e
		} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
			Napier.w("Saved statistics could not be read after sync; recounting", e)
			true
		}
}
