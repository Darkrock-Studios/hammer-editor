package com.darkrockstudios.apps.hammer.base.http.synchronizer

import com.appmattus.crypto.Algorithm
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData
import korlibs.crypto.encoding.base64Url

/**
 * Field-presence is encoded with a leading `0`/`1` presence marker before each optional field so that
 * `theme = null` and `theme = ProjectTheme("", "")` produce distinct hashes: without the
 * presence marker, an empty-string theme would collide with the null case.
 */
object ProjectDataHasher {
	/** [hash] of [data] without its boards. */
	fun hashSettings(data: ProjectData): String = hash(data.copy(boards = emptyList()))

	fun hash(data: ProjectData): String {
		val buf = ByteArray(4)
		val d = Algorithm.MurmurHash3_X64_128().createDigest()

		if (data.authorName != null) {
			d.update(1, buf)
			d.update(data.authorName, buf)
		} else {
			d.update(0, buf)
		}

		if (data.theme != null) {
			d.update(1, buf)
			d.update(data.theme.primary, buf)
			d.update(data.theme.secondary, buf)
		} else {
			d.update(0, buf)
		}

		if (data.wordCountGoal != null) {
			d.update(1, buf)
			d.update(data.wordCountGoal.cadence.ordinal, buf)
			d.update(data.wordCountGoal.count, buf)
		} else {
			d.update(0, buf)
		}

		// No presence marker, unlike the fields above: an empty set must contribute zero bytes so
		// tag-less data keeps its pre-tags hash (stored lastSyncedHash baselines and server rows
		// were computed without this field). Sorted for a canonical order across devices; the
		// size prefix keeps ["ab"] and ["a","b"] distinct.
		if (data.tags.isNotEmpty()) {
			d.update(data.tags.size, buf)
			data.tags.sorted().forEach { tag -> d.update(tag, buf) }
		}

		// Zero bytes when null, same rule as tags: pre-language hashes must stay identical.
		// The -1 marker can never be a tags size and the length prefix bounds the string,
		// so a language block cannot be read as a continuation of the tags block
		// (tags=["x"] and language="x" must not collide).
		if (data.language != null) {
			d.update(-1, buf)
			d.update(data.language.length, buf)
			d.update(data.language, buf)
		}

		// Zero bytes at the default (true): pre-existing hashes must stay identical.
		// -2 marker: -1 is taken by the language block.
		if (!data.encyclopediaDictionary) {
			d.update(-2, buf)
		}

		// Zero bytes when empty, same rule as tags. -3 marker: -1 and -2 are taken. Each word
		// carries its length: update(String) writes bare char codes, so without it
		// {"a","bc"} and {"ab","c"} would collide.
		if (data.dictionaryWords.isNotEmpty()) {
			d.update(-3, buf)
			d.update(data.dictionaryWords.size, buf)
			data.dictionaryWords.sorted().forEach { word ->
				d.update(word.length, buf)
				d.update(word, buf)
			}
		}

		// Zero bytes when null, same rule as tags. -4 marker: -1 through -3 are taken.
		if (data.coverImageId != null) {
			d.update(-4, buf)
			d.update(data.coverImageId, buf)
		}

		// Zero bytes when empty, same rule as tags. -5 marker: -1 through -4 are taken. List order
		// is kept: it is the display order. Every string carries its length.
		if (data.timelines.isNotEmpty()) {
			d.update(-5, buf)
			d.update(data.timelines.size, buf)
			data.timelines.forEach { def ->
				d.updateSized(def.id, buf)
				d.updateSized(def.name, buf)
				d.update(def.mode.code, buf)
				val calendar = def.calendar
				if (calendar != null) {
					d.update(1, buf)
					d.update(calendar.preset.code, buf)
					d.updateOptionalSized(calendar.epochName, buf)
					d.updateOptionalSized(calendar.coarsestUnit, buf)
				} else {
					d.update(0, buf)
				}
				d.update(def.laneOrder.size, buf)
				def.laneOrder.forEach { lane -> d.updateSized(lane, buf) }
			}
		}

		// Zero bytes when empty, same rule as tags. -6 marker: -1 through -5 are taken.
		if (data.deletedTimelines.isNotEmpty()) {
			d.update(-6, buf)
			d.update(data.deletedTimelines.size, buf)
			data.deletedTimelines.sorted().forEach { id -> d.updateSized(id, buf) }
		}

		// Zero bytes when empty, same rule as tags. -7 marker: -1 through -6 are taken.
		if (data.boards.isNotEmpty()) {
			d.update(-7, buf)
			d.update(data.boards.size, buf)
			data.boards.sortedBy { it.id }.forEach { board ->
				d.updateSized(board.id, buf)
				d.updateOptionalSized(board.name, buf)
				d.update(board.at, buf)
			}
		}

		return d.digest().base64Url
	}
}
