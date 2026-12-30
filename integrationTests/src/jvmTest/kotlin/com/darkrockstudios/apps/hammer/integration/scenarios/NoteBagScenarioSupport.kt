package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.base.board.BoardDef
import com.darkrockstudios.apps.hammer.base.board.BoardProps
import com.darkrockstudios.apps.hammer.base.board.mergeBoards
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.projectdata.ProjectDataRepository
import com.darkrockstudios.apps.hammer.integration.HeadlessClient
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Clock

internal val HeadlessClient.notes: NotesRepository get() = scope.get()

internal suspend fun HeadlessClient.createNote(text: String): Int {
	val created = notes.createNote(text)
	assertTrue(isSuccess(created))
	return created.data.id
}

internal suspend fun HeadlessClient.setProperty(note: Int, key: String, value: String?) =
	assertTrue(isSuccess(notes.setProperty(note, BoardProps.OWNER, key, value)))

internal suspend fun HeadlessClient.editText(note: Int, text: String) =
	notes.updateNote(assertNotNull(notes.findNoteForId(note)).copy(content = text))

internal fun HeadlessClient.text(note: Int): String = assertNotNull(notes.findNoteForId(note)).content

/** What Hammer's board holds in the note's bag, removed entries as nulls. */
internal fun HeadlessClient.bag(note: Int): Map<String, String?> =
	assertNotNull(notes.findNoteForId(note)).props[BoardProps.OWNER].orEmpty().mapValues { it.value.value }

/** Adds or renames a board now, or deletes it when [name] is null. */
internal suspend fun HeadlessClient.setBoard(id: String, name: String?) {
	val board = BoardDef(id, name, at = Clock.System.now().toEpochMilliseconds())
	scope.get<ProjectDataRepository>().updateData { it.copy(boards = mergeBoards(it.boards, listOf(board))) }
}

/** The project's boards by id, deleted ones as nulls. */
internal suspend fun HeadlessClient.boards(): Map<String, String?> = projectData().boards.associate { it.id to it.name }
