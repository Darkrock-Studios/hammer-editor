package com.darkrockstudios.apps.hammer.common.components.notes

import com.arkivanov.decompose.ComponentContext
import com.arkivanov.decompose.value.MutableValue
import com.arkivanov.decompose.value.Value
import com.arkivanov.decompose.value.getAndUpdate
import com.arkivanov.decompose.value.subscribe
import com.arkivanov.decompose.value.update
import com.arkivanov.essenty.backhandler.BackCallback
import com.darkrockstudios.apps.hammer.common.components.ProjectComponentBase
import com.darkrockstudios.apps.hammer.common.components.actions.ActionHandler
import com.darkrockstudios.apps.hammer.common.components.actions.ActionLayer
import com.darkrockstudios.apps.hammer.common.components.actions.ActionRegistrar
import com.darkrockstudios.apps.hammer.common.components.actions.HammerActions
import com.darkrockstudios.apps.hammer.common.components.actions.registerWhileStarted
import com.darkrockstudios.apps.hammer.common.components.images.ImageInsertSession
import com.darkrockstudios.apps.hammer.common.components.images.ImagePickTarget
import com.darkrockstudios.apps.hammer.common.components.images.TextCaret
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.isSuccess
import com.darkrockstudios.apps.hammer.common.data.notesrepository.InvalidNote
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NoteError
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.projectInject
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

class CreateNoteComponent(
	componentContext: ComponentContext,
	projectDef: ProjectDef,
	private val dismissCreate: () -> Unit,
	private val updateShouldClose: () -> Unit,
	private val actions: ActionRegistrar,
) : ProjectComponentBase(projectDef, componentContext), CreateNote {

	private val _state = MutableValue(CreateNote.State())
	override val state: Value<CreateNote.State> = _state

	private val _noteText = MutableValue(
		stateKeeper.consume(DRAFT_KEY, SavedDraft.serializer())?.noteText ?: ""
	)
	override val noteText: Value<String> = _noteText

	private val notesRepository: NotesRepository by projectInject()
	private val imageInsert = ImageInsertSession(
		target = ImagePickTarget.NewNoteImage,
		requests = projectInject(),
		imagesService = projectInject(),
		stateKeeper = stateKeeper,
		scope = scope,
		mainDispatcher = dispatcherMain,
		onPendingChange = { pending -> _state.getAndUpdate { it.copy(pendingImageInsert = pending) } },
	)

	private val backButtonHandler = BackCallback(isEnabled = false) {
		confirmDiscard()
	}

	init {
		stateKeeper.register(DRAFT_KEY, SavedDraft.serializer()) {
			SavedDraft(noteText = _noteText.value)
		}
		actions.registerWhileStarted(
			lifecycle,
			ActionLayer.Item,
			mapOf(HammerActions.ItemClose.id to ActionHandler { closeCreate() }),
		)
	}

	override fun onCreate() {
		super.onCreate()
		backHandler.register(backButtonHandler)
		imageInsert.restore()

		// Enable back handler only when there's content that would be lost
		noteText.subscribe(lifecycle) {
			backButtonHandler.isEnabled = it.isNotBlank()
		}

		watchSpellCheckAllowed { allowed ->
			_state.getAndUpdate { it.copy(spellCheckAllowed = allowed) }
		}
	}

	override fun pickImageForInsert(caret: TextCaret) = imageInsert.start(caret)

	override fun consumePendingImageInsert() = imageInsert.clear()

	override fun onTextChanged(newText: String) {
		_noteText.update { newText }
		updateShouldClose()
	}

	override fun clearText() {
		_noteText.update { "" }
		updateShouldClose()
	}

	override suspend fun createNote(noteText: String, tags: Set<String>): NoteError =
		withContext(dispatcherDefault) {
			val result = notesRepository.createNote(noteText, tags)
			if (isSuccess(result)) {
				withContext(dispatcherMain) { dismissCreate() }
				notesRepository.loadNotes()
				NoteError.NONE
			} else {
				(result.exception as InvalidNote).error
			}
		}

	override fun confirmDiscard() {
		_state.getAndUpdate {
			it.copy(
				confirmDiscard = true
			)
		}
	}

	override fun cancelDiscard() {
		_state.getAndUpdate {
			it.copy(
				confirmDiscard = false
			)
		}
	}

	override fun closeCreate() {
		if (noteText.value.isNotBlank()) {
			confirmDiscard()
		} else {
			dismissCreate()
		}
	}

	@Serializable
	private data class SavedDraft(val noteText: String)

	private companion object {
		const val DRAFT_KEY = "create-note-draft"
	}
}