package com.darkrockstudios.apps.hammer.base.board

import kotlinx.serialization.Serializable

/** A null [name] is a deleted board. [at] is when it last changed, in epoch milliseconds. */
@Serializable
data class BoardDef(val id: String, val name: String? = null, val at: Long)

/** Nulls compare lowest, so a deletion loses a tie. */
private val byRecency = compareBy<BoardDef>({ it.at }, { it.name })

/** Merges by id with the same rule as property bag entries. The result is sorted by id. */
fun mergeBoards(a: List<BoardDef>, b: List<BoardDef>): List<BoardDef> =
	(a + b)
		.groupBy { it.id }
		.map { (_, versions) -> versions.maxWith(byRecency) }
		.sortedBy { it.id }
