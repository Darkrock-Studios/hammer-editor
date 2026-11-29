package com.darkrockstudios.apps.hammer.common.components.notes

import com.arkivanov.decompose.value.Value
import com.darkrockstudios.apps.hammer.common.components.images.PendingImageInsert
import com.darkrockstudios.apps.hammer.common.components.images.TextCaret
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NoteError
import com.darkrockstudios.apps.hammer.common.data.tagindex.TagSuggesting
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

interface CreateNote : TagSuggesting {
	val state: Value<State>
	val noteText: Value<String>

	@Serializable
	data class State(
		val confirmDiscard: Boolean = false,
		val spellCheckAllowed: Boolean = true,
		/** The picked image, until the editor inserts it. */
		@Transient
		val pendingImageInsert: PendingImageInsert? = null,
	)

	suspend fun createNote(noteText: String, tags: Set<String>): NoteError
	fun closeCreate()
	fun confirmDiscard()
	fun cancelDiscard()
	fun onTextChanged(newText: String)
	fun clearText()

	/** Opens the gallery to pick an image to embed in the text; the pick lands at [caret] in [State.pendingImageInsert]. */
	fun pickImageForInsert(caret: TextCaret)

	/** Call once the editor has inserted [State.pendingImageInsert]. */
	fun consumePendingImageInsert()
}