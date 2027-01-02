package com.darkrockstudios.apps.hammer.base.http.synchronizer

import com.appmattus.crypto.Algorithm
import com.darkrockstudios.apps.hammer.base.props.PropertyBag
import korlibs.crypto.encoding.base64Url

/**
 * Fingerprint of a note's property bag, compared between app and server beside the note's own
 * hash. Owners without entries are skipped, so a missing bag, an empty one and one holding only
 * empty owners all give [EMPTY].
 */
object PropertyBagHasher {
	val EMPTY: String = hash(null)

	fun hash(bag: PropertyBag?): String {
		val buf = ByteArray(4)
		val d = Algorithm.MurmurHash3_X64_128().createDigest()
		val owners = bag.orEmpty().filterValues { it.isNotEmpty() }
		d.update(owners.size, buf)
		owners.keys.sorted().forEach { owner ->
			val entries = owners.getValue(owner)
			d.updateSized(owner, buf)
			d.update(entries.size, buf)
			entries.keys.sorted().forEach { key ->
				val entry = entries.getValue(key)
				d.updateSized(key, buf)
				d.updateOptionalSized(entry.value, buf)
				d.update(entry.at, buf)
			}
		}
		return d.digest().base64Url
	}
}
