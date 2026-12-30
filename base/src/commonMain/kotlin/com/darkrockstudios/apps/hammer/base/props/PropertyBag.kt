package com.darkrockstudios.apps.hammer.base.props

import kotlinx.serialization.Serializable

/** A null [value] is a removed entry, kept so the removal can win a merge. [at] is epoch milliseconds. */
@Serializable
data class PropertyEntry(val value: String? = null, val at: Long)

/** owner -> key -> entry */
typealias PropertyBag = Map<String, Map<String, PropertyEntry>>

/** Checked only when the app writes. Merging and saving never refuse or trim a bag for it. */
const val MAX_OWNER_BYTES = 16 * 1024

/** Nulls compare lowest, so a removal loses a tie. */
private val byRecency = compareBy<PropertyEntry>({ it.at }, { it.value })

/** Gives the same result whichever way round the bags are passed. */
fun mergeBags(a: PropertyBag, b: PropertyBag): PropertyBag =
	mergeMaps(a, b) { ownerA, ownerB ->
		mergeMaps(ownerA, ownerB) { entryA, entryB -> maxOf(entryA, entryB, byRecency) }
	}

private fun <V> mergeMaps(a: Map<String, V>, b: Map<String, V>, resolve: (V, V) -> V): Map<String, V> =
	a + b.mapValues { (key, fromB) -> a[key]?.let { fromA -> resolve(fromA, fromB) } ?: fromB }

/** The new entry is always later than the one it replaces, even if that came from a device with a fast clock. */
fun PropertyBag.with(owner: String, key: String, value: String?, now: Long): PropertyBag {
	val entries = this[owner].orEmpty()
	val at = entries[key]?.let { maxOf(now, it.at + 1) } ?: now
	return this + (owner to entries + (key to PropertyEntry(value, at)))
}

/** UTF-8 bytes of keys and values under [owner]. */
fun PropertyBag.ownerSize(owner: String): Int =
	this[owner].orEmpty().entries.sumOf { (key, entry) ->
		key.encodeToByteArray().size + (entry.value?.encodeToByteArray()?.size ?: 0)
	}
