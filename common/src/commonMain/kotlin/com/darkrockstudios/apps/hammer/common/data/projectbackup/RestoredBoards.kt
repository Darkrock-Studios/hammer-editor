package com.darkrockstudios.apps.hammer.common.data.projectbackup

import com.darkrockstudios.apps.hammer.base.board.BoardProps
import com.darkrockstudios.apps.hammer.base.props.PropertyBag
import com.darkrockstudios.apps.hammer.base.props.mergeBags
import com.darkrockstudios.apps.hammer.base.props.with
import kotlinx.serialization.Serializable

/**
 * Set by a restore until the next full sync completes: when it ran, in epoch milliseconds, and the boards
 * the backup had, without the deleted ones. See [mergeAfterRestore].
 */
@Serializable
data class RestoredBoards(val at: Long, val boardIds: Set<String>)

/** What last changed before [at] counts as changed then. */
fun PropertyBag.stampedAt(at: Long): PropertyBag =
	mapValues { (_, entries) -> entries.mapValues { (_, entry) -> entry.copy(at = maxOf(at, entry.at)) } }

/**
 * Merges the bags of a note the backup had. A color, or a placement on one of the backup's boards, that [local]
 * doesn't have was added since the backup, so it is removed unless it was set after the restore.
 *
 * A note the restore couldn't stamp, or one added since the backup, gets the plain merge: without the backup's own
 * placement winning, a removal could leave it on no board. It has a color or such a placement from before the
 * restore. A stamped note doesn't, even after a failed sync, as those arrive as removals, unless it was changed here
 * since with the clock set back. Removals, other boards and other owners don't count, since a stamped note takes
 * older ones from the server.
 */
fun mergeAfterRestore(local: PropertyBag, server: PropertyBag, restored: RestoredBoards): PropertyBag {
	val merged = mergeBags(local, server)
	// Without boards the backup may be from an app that didn't know about colors either.
	if (restored.boardIds.isEmpty()) return merged

	val localEntries = local[BoardProps.OWNER].orEmpty()
	val restoredKeys = restored.boardIds.mapTo(mutableSetOf(BoardProps.COLOR), BoardProps::place)
	val stamped = localEntries.none { (key, entry) ->
		key in restoredKeys && entry.value != null && entry.at < restored.at
	}
	if (!stamped) return merged

	return merged[BoardProps.OWNER].orEmpty()
		.filter { (key, entry) ->
			key in restoredKeys && entry.value != null && entry.at <= restored.at && localEntries[key]?.value == null
		}
		.keys.fold(merged) { bag, key -> bag.with(BoardProps.OWNER, key, value = null, now = restored.at) }
}
