package com.darkrockstudios.apps.hammer.base.board

/** What Hammer's board keeps in a note's property bag. */
object BoardProps {
	const val OWNER = "board"
	const val COLOR = "color"

	fun place(boardId: String): String = "place:$boardId"
}
