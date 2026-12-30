package com.darkrockstudios.apps.hammer.base.props

import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** A null [value] is a removed entry, kept so the removal can win a merge. [at] is epoch milliseconds. */
@Serializable
data class PropertyEntry(val value: String? = null, val at: Long)

/** owner -> key -> entry */
typealias PropertyBag = Map<String, Map<String, PropertyEntry>>

/** Checked only when the app writes. Merging and saving never refuse or trim a bag for it. */
const val MAX_OWNER_BYTES = 16 * 1024

/** The times the server accepts for a property or a board: up to the end of the year 9999. */
val CHANGE_TIMES: LongRange = 0L..253_402_300_799_999L

/** Nulls compare lowest, so a removal loses a tie. */
private val byRecency = compareBy<PropertyEntry>({ it.at }, { it.value })

/** Gives the same result whichever way round the bags are passed. */
fun mergeBags(a: PropertyBag, b: PropertyBag): PropertyBag =
	mergeMaps(a, b) { ownerA, ownerB ->
		mergeMaps(ownerA, ownerB) { entryA, entryB -> maxOf(entryA, entryB, byRecency) }
	}

/**
 * Whether two notes with the same id are copies of one note, so that their bags may be merged. Compares whole
 * seconds, as the note hash does: copies whose hashes match must merge their bags, or they never settle.
 */
fun isSameNote(createdA: Instant, createdB: Instant): Boolean = createdA.epochSeconds == createdB.epochSeconds

private fun <V> mergeMaps(a: Map<String, V>, b: Map<String, V>, resolve: (V, V) -> V): Map<String, V> =
	a + b.mapValues { (key, fromB) -> a[key]?.let { fromA -> resolve(fromA, fromB) } ?: fromB }

/**
 * The new entry is later than the one it replaces, even if that came from a device with a fast clock, but never
 * outside [CHANGE_TIMES]: the server would refuse the note on every sync.
 */
fun PropertyBag.with(owner: String, key: String, value: String?, now: Long): PropertyBag {
	val entries = this[owner].orEmpty()
	val replacedAt = entries[key]?.at?.coerceIn(CHANGE_TIMES)
	val at = maxOf(now, replacedAt?.plus(1) ?: now).coerceIn(CHANGE_TIMES)
	return this + (owner to entries + (key to PropertyEntry(value, at)))
}

/** What last changed before [at] counts as changed then. */
fun PropertyBag.stampedAt(at: Long): PropertyBag =
	mapValues { (_, entries) -> entries.mapValues { (_, entry) -> entry.copy(at = maxOf(at, entry.at)) } }

/** UTF-8 bytes of keys and values under [owner]. */
fun PropertyBag.ownerSize(owner: String): Int =
	this[owner].orEmpty().entries.sumOf { (key, entry) ->
		key.encodeToByteArray().size + (entry.value?.encodeToByteArray()?.size ?: 0)
	}
