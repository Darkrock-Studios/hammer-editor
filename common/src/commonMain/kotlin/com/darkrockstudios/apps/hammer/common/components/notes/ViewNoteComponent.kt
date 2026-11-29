package com.darkrockstudios.apps.hammer.common.components.notes

import com.arkivanov.decompose.ComponentContext
import com.arkivanov.decompose.value.MutableValue
import com.arkivanov.decompose.value.Value
import com.arkivanov.decompose.value.getAndUpdate
import com.arkivanov.decompose.value.subscribe
import com.arkivanov.decompose.value.update
import com.arkivanov.essenty.backhandler.BackCallback
import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.common.components.ProjectComponentBase
import com.darkrockstudios.apps.hammer.common.components.actions.ActionHandler
import com.darkrockstudios.apps.hammer.common.components.actions.ActionLayer
import com.darkrockstudios.apps.hammer.common.components.actions.ActionRegistrar
import com.darkrockstudios.apps.hammer.common.components.actions.HammerActions
import com.darkrockstudios.apps.hammer.common.components.actions.registerWhileStarted
import com.darkrockstudios.apps.hammer.common.components.images.ImageInsertSession
import com.darkrockstudios.apps.hammer.common.components.images.ImagePickTarget
import com.darkrockstudios.apps.hammer.common.components.images.TextCaret
import com.darkrockstudios.apps.hammer.common.components.menu.MenuItemDescriptor
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContent
import com.darkrockstudios.apps.hammer.common.data.projectInject
import com.darkrockstudios.apps.hammer.notes_menu_delete
import io.github.aakira.napier.Napier
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

class ViewNoteComponent(
	componentContext: ComponentContext,
	projectDef: ProjectDef,
	private val noteId: Int,
	private val dismissView: () -> Unit,
	private val updateShouldClose: () -> Unit,
	private val actions: ActionRegistrar,
	private val onShowGlobalSearchForTag: (String) -> Unit,
) : ProjectComponentBase(projectDef, componentContext), ViewNote {

	private val notesRepository: NotesRepository by projectInject()
	private val imageInsert = ImageInsertSession(
		target = ImagePickTarget.NoteImage(noteId),
		requests = projectInject(),
		imagesService = projectInject(),
		stateKeeper = stateKeeper,
		scope = scope,
		mainDispatcher = dispatcherMain,
		onPendingChange = { pending -> _state.getAndUpdate { it.copy(pendingImageInsert = pending) } },
	)

	// A restored in-progress edit, only present after process death while editing.
	private val restoredDraft: SavedDraft? =
		stateKeeper.consume(DRAFT_KEY, SavedDraft.serializer())?.takeIf { it.isEditing }

	private val _state = MutableValue(
		ViewNote.State(
			projectDef = projectDef,
			tags = restoredDraft?.tags ?: emptySet(),
			isEditing = restoredDraft != null,
		)
	)
	override val state: Value<ViewNote.State> = _state

	private val _noteText = MutableValue(restoredDraft?.noteText ?: "")
	override val noteText: Value<String> = _noteText

	private var dismissed = false

	private val backButtonHandler = BackCallback(isEnabled = false) {
		if (isEditingAndDirty()) {
			confirmDiscard()
		} else if (state.value.isEditing) {
			discardEdit()
		}
	}

	init {
		stateKeeper.register(DRAFT_KEY, SavedDraft.serializer()) {
			SavedDraft(
				noteText = _noteText.value,
				tags = _state.value.tags,
				isEditing = _state.value.isEditing,
			)
		}
		actions.registerWhileStarted(
			lifecycle,
			ActionLayer.Item,
			mapOf(HammerActions.ItemClose.id to ActionHandler { confirmClose() }),
		)
	}

	override fun onCreate() {
		super.onCreate()
		backHandler.register(backButtonHandler)

		state.subscribe(lifecycle) {
			backButtonHandler.isEnabled = it.isEditing
		}

		watchSpellCheckAllowed { allowed ->
			_state.getAndUpdate { it.copy(spellCheckAllowed = allowed) }
		}

		imageInsert.restore()
		loadInitialContent()
		watchNotes()
	}

	// Follows writes made elsewhere (sync). A dirty edit keeps its draft, only the baseline moves.
	private fun watchNotes() {
		scope.launch {
			notesRepository.notesListFlow.collect { notes ->
				val updated = notes.find { it.note.id == noteId }?.note
				withContext(dispatcherMain) {
					if (updated == null) {
						// Deleted elsewhere. A dirty edit stays open so its draft isn't lost.
						if (state.value.note != null && !isEditingAndDirty()) dismiss()
						return@withContext
					}
					if (updated == state.value.note) return@withContext
					val keepDraft = isEditingAndDirty()
					_state.getAndUpdate {
						it.copy(note = updated, tags = if (keepDraft) it.tags else updated.tags)
					}
					if (!keepDraft) _noteText.update { updated.content }
				}
			}
		}
	}

	override fun onContentChanged(newContent: String) {
		_noteText.update { newContent }
		updateShouldClose()
	}

	override fun onTagsChanged(newTags: Set<String>) {
		_state.getAndUpdate { it.copy(tags = newTags) }
		updateShouldClose()
	}

	override suspend fun removeTag(tag: String) = withContext(dispatcherDefault) {
		if (state.value.isEditing) return@withContext
		val note = state.value.note ?: return@withContext
		if (tag !in note.tags) return@withContext

		val updatedNote = note.copy(tags = note.tags - tag)
		notesRepository.updateNote(updatedNote)
		notesRepository.loadNotes()

		_state.getAndUpdate { it.copy(note = updatedNote, tags = updatedNote.tags) }
	}

	override fun showGlobalSearchForTag(tag: String) {
		onShowGlobalSearchForTag(tag)
	}

	override suspend fun storeNoteUpdate() = withContext(dispatcherDefault) {
		val note = state.value.note
		if (note != null) {
			val updatedNote = note.copy(
				content = noteText.value,
				tags = state.value.tags,
			)
			notesRepository.updateNote(updatedNote)
			notesRepository.loadNotes()

			_state.getAndUpdate {
				it.copy(
					note = updatedNote,
					tags = updatedNote.tags,
					isEditing = false
				)
			}

			updateShouldClose()
		} else {
			Napier.w("Failed to update note content! Not was null")
		}
	}

	override suspend fun deleteNote(id: Int) = withContext(dispatcherDefault) {
		notesRepository.deleteNote(id)
		notesRepository.loadNotes()
		withContext(dispatcherMain) { dismiss() }
	}

	override fun confirmDelete() {
		_state.getAndUpdate { it.copy(confirmDelete = true) }
	}

	override fun dismissConfirmDelete() {
		_state.getAndUpdate { it.copy(confirmDelete = false) }
	}

	override fun closeNote() {
		if (state.value.isEditing) discardEdit()
		dismiss()
	}

	private fun dismiss() {
		if (dismissed) return
		dismissed = true
		dismissView()
	}

	override fun beginEdit() {
		// A pick can finish after its edit has ended.
		imageInsert.clear()
		_state.getAndUpdate {
			it.copy(
				isEditing = true
			)
		}
	}

	override fun isEditingAndDirty(): Boolean {
		if (!state.value.isEditing) return false
		// Baseline not loaded yet (e.g. restored mid-edit): assume dirty so we don't silently discard.
		val note = state.value.note ?: return true
		return note.content != noteText.value || note.tags != state.value.tags
	}

	override fun discardEdit() {
		val note = _state.value.note
		_state.getAndUpdate {
			it.copy(
				isEditing = false,
				tags = note?.tags ?: emptySet(),
			)
		}
		_noteText.update { note?.content ?: "" }
		updateShouldClose()
	}

	override fun confirmDiscard() {
		if (isEditingAndDirty()) {
			_state.getAndUpdate {
				it.copy(
					confirmDiscard = true
				)
			}
		} else {
			discardEdit()
		}
	}

	override fun cancelDiscard() {
		_state.getAndUpdate {
			it.copy(
				confirmDiscard = false
			)
		}
	}

	override fun confirmClose() {
		if (isEditingAndDirty()) {
			_state.getAndUpdate {
				it.copy(
					confirmClose = true
				)
			}
		} else {
			closeNote()
		}
	}

	override fun pickImageForInsert(caret: TextCaret) = imageInsert.start(caret)

	override fun consumePendingImageInsert() = imageInsert.clear()

	override fun cancelClose() {
		_state.getAndUpdate {
			it.copy(
				confirmClose = false
			)
		}
	}

	private fun loadInitialContent() {
		var note = notesRepository.findNoteForId(noteId)
		if (note == null) {
			notesRepository.loadNotes {
				note = notesRepository.findNoteForId(noteId)
				if (note != null) {
					applyLoadedNote(note)
				} else {
					error("Failed to load note: $noteId")
				}
			}
		} else {
			applyLoadedNote(note)
		}
	}

	// Attach the loaded note. When restoring an in-progress edit across process
	// death, keep the restored text/tags rather than overwriting with stored values.
	private fun applyLoadedNote(note: NoteContent?) {
		_state.getAndUpdate {
			it.copy(note = note, tags = if (restoredDraft != null) it.tags else note?.tags ?: emptySet())
		}
		if (restoredDraft == null) _noteText.update { note?.content ?: "" }
	}

	override fun onStart() {
		addEntryMenu()
	}

	override fun onStop() {
		removeEntryMenu()
	}

	private fun addEntryMenu() {
		val deleteEntry = MenuItemDescriptor(
			"view-note-delete",
			Res.string.notes_menu_delete,
			"",
		) {
			confirmDelete()
		}

		val menuItems = setOf(deleteEntry)
		_state.getAndUpdate {
			it.copy(
				menuItems = menuItems
			)
		}
	}

	private fun removeEntryMenu() {
		_state.getAndUpdate {
			it.copy(
				menuItems = emptySet()
			)
		}
	}

	@Serializable
	private data class SavedDraft(
		val noteText: String,
		val tags: Set<String>,
		val isEditing: Boolean,
	)

	private companion object {
		const val DRAFT_KEY = "view-note-draft"
	}
}