package com.darkrockstudios.apps.hammer.common.data.sync.projectsync

import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import io.github.aakira.napier.Napier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Re-IDs entities for sync. A re-ID touches several files, so it is journaled before anything moves:
 * one the app stopped partway through is finished when the project next opens or syncs.
 */
class EntityReIdService(
	private val projectDef: ProjectDef,
	private val entitySynchronizers: EntitySynchronizers,
	private val syncJournal: SyncJournal,
	private val syncStatisticsRefresher: SyncStatisticsRefresher,
) {
	/**
	 * Keeps the journal in step with the files, even if the sync never finishes. [newId] is recorded
	 * before the entity moves to it: otherwise another device's entity with that id could be downloaded
	 * over it. An id left recorded with no entity is harmless.
	 */
	suspend fun reId(oldId: Int, newId: Int): EntityIdChange? = withContext(NonCancellable) {
		syncJournal.recordNewId(newId)
		entitySynchronizers.findEntityType(oldId)?.let { syncJournal.beginReId(PendingReId(it, oldId, newId)) }
		// Marked before the move, while they can still be found by the old id.
		entitySynchronizers.sceneSynchronizer.idsHoldingIdOf(oldId).forEach { syncJournal.markEntityAsDirty(it) }
		val change = entitySynchronizers.reIdEntry(oldId, newId)
		change?.rewrittenReferrers?.forEach { syncJournal.markEntityAsDirty(it) }
		syncJournal.recordReId(oldId, newId)
		change
	}

	suspend fun hasInterrupted(): Boolean = syncJournal.pendingReId() != null

	/** Finishes a re-ID that was interrupted, if there is one. Needs the project's stores loaded. */
	suspend fun finishInterrupted() {
		val pending = syncJournal.pendingReId() ?: return
		withContext(NonCancellable) {
			val (type, oldId, newId) = pending
			Napier.i("Finishing the interrupted re-ID of $type $oldId to $newId")
			entitySynchronizers.synchronizers.values.forEach { it.reloadFromDisk() }

			val synchronizer = entitySynchronizers[type]
			val atOldId = synchronizer.ownsEntity(oldId)
			if (atOldId && entitySynchronizers.clientHasEntity(newId)) {
				Napier.e("Can't re-ID $type $oldId to $newId, which is in use; the next sync picks another id")
				syncJournal.abandonReId()
				return@withContext
			}

			syncStatisticsRefresher.contentChanged()
			val rewritten = when {
				atOldId -> synchronizer.reIdEntity(oldId, newId)
				synchronizer.ownsEntity(newId) -> synchronizer.finishReId(oldId, newId)
				else -> null
			}
			// What it rewrote before it was interrupted may not have been marked.
			val referrers = rewritten.orEmpty() + entitySynchronizers.findReferrers(newId)
			referrers.forEach { syncJournal.markEntityAsDirty(it) }
			syncJournal.recordReId(oldId, newId)
			if (rewritten != null) {
				entitySynchronizers.notifyEntityIdsChanged(listOf(EntityIdChange(type, oldId, newId, referrers)))
			}
		}
	}

	/**
	 * Moves the rest of the entity's own files, if the entity itself had moved. Otherwise what the user
	 * writes under the new id would be replaced when the old files follow. The re-ID stays pending.
	 */
	private suspend fun finishMovingFiles() {
		val (type, oldId, newId) = syncJournal.pendingReId() ?: return
		val synchronizer = entitySynchronizers[type]
		withContext(NonCancellable) {
			synchronizer.reloadFromDisk()
			if (!synchronizer.ownsEntity(oldId) && synchronizer.ownsEntity(newId)) {
				synchronizer.finishMovingFiles(oldId, newId)
			}
		}
	}

	/**
	 * [finishInterrupted], except that failing must not stop the project opening: the next sync tries again.
	 * With [filesShareIds] only the entity's own files move: a reference is rewritten in whichever file a
	 * store reads for an id, so the rest waits until the user has settled which that is.
	 */
	@Suppress("TooGenericExceptionCaught")
	suspend fun finishInterruptedOnOpen(filesShareIds: Boolean) {
		try {
			if (filesShareIds) finishMovingFiles() else finishInterrupted()
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			Napier.e("Failed to finish an interrupted re-ID in ${projectDef.name}", e)
		}
	}
}
