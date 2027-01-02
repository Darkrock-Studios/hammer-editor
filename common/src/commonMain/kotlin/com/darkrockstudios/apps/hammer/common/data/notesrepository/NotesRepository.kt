package com.darkrockstudios.apps.hammer.common.data.notesrepository

import com.darkrockstudios.apps.hammer.base.props.MAX_OWNER_BYTES
import com.darkrockstudios.apps.hammer.base.props.PropertyBag
import com.darkrockstudios.apps.hammer.base.props.isSameNote
import com.darkrockstudios.apps.hammer.base.props.isTomlSafeName
import com.darkrockstudios.apps.hammer.base.props.mergeBags
import com.darkrockstudios.apps.hammer.base.props.ownerSize
import com.darkrockstudios.apps.hammer.base.props.with
import com.darkrockstudios.apps.hammer.common.data.CResult
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.ProjectScoped
import com.darkrockstudios.apps.hammer.common.data.id.IdAllocator
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContainer
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContent
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.data.tagindex.cleanTags
import com.darkrockstudios.apps.hammer.common.dependencyinjection.DISPATCHER_DEFAULT
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.core.component.inject
import org.koin.core.qualifier.named
import org.koin.core.scope.Scope
import org.koin.core.scope.ScopeCallback
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock
import kotlin.time.Instant

class NotesRepository(
	projectDef: ProjectDef,
	private val idAllocator: IdAllocator,
	private val syncJournal: SyncJournal,
	private val notesDatasource: NotesDatasource,
) : ScopeCallback, ProjectScoped {

	override val projectScope = ProjectDefScope(projectDef)

	private val dispatcherDefault: CoroutineContext by inject(named(DISPATCHER_DEFAULT))
	private val notesScope = CoroutineScope(dispatcherDefault)

	/**
	 * Held by everything that rewrites a stored note or reloads the list. It is not reentrant, and the
	 * first load needs it, so nothing holding it may wait on [notesListFlow].
	 */
	private val mutex = Mutex()

	private var _notes = mutableListOf<NoteContainer>()

	private val _notesListFlow = MutableSharedFlow<List<NoteContainer>>(
		extraBufferCapacity = 1,
		onBufferOverflow = BufferOverflow.DROP_OLDEST,
		replay = 1
	)
	val notesListFlow: SharedFlow<List<NoteContainer>> = _notesListFlow

	private val _noteContentChangedFlow = MutableSharedFlow<Unit>(
		extraBufferCapacity = 1,
		onBufferOverflow = BufferOverflow.DROP_OLDEST,
	)

	/** Emits when a note's text or tags may have changed. A change to only its property bag isn't one. */
	val noteContentChangedFlow: SharedFlow<Unit> = _noteContentChangedFlow

	init {
		projectScope.scope.registerCallback(this)
		loadNotes()
	}

	fun loadNotes(onLoaded: (() -> Unit)? = null) {
		notesScope.launch {
			loadNotesImperative()
			onLoaded?.invoke()
		}
	}

	suspend fun loadNotesImperative(): List<NoteContainer> = mutex.withLock {
		notesDatasource.loadNotes().also { updateNotes(it) }
	}

	/**
	 * `notesListFlow` should be used instead of this property.
	 */
	fun getNotes(): List<NoteContainer> = _notes
	fun findNoteForId(id: Int): NoteContent? {
		val foundContainer = _notes.find { it.note.id == id }
		return foundContainer?.note
	}

	private suspend fun updateNotes(notes: List<NoteContainer>) {
		_notes = notes.toMutableList()
		_notesListFlow.emit(notes)
	}

	private suspend fun markForSync(id: Int) {
		if (syncJournal.recordsChanges() && !syncJournal.isEntityDirty(id)) {
			syncJournal.markEntityAsDirty(id)
		}
	}

	suspend fun createNote(
		noteText: String,
		tags: Set<String> = emptySet(),
	): CResult<NoteContent> {
		val result = validateNote(noteText, tags)
		return if (result != NoteError.NONE) {
			CResult.failure(InvalidNote(result))
		} else {
			val newId = idAllocator.claimNextId()
			val newNote = NoteContainer(
				NoteContent(
					id = newId,
					created = Clock.System.now(),
					content = noteText,
					tags = cleanTags(tags),
				)
			)

			notesDatasource.storeNote(newNote)

			markForSync(id = newId)

			_noteContentChangedFlow.emit(Unit)
			CResult.success(newNote.note)
		}
	}

	suspend fun deleteNote(id: Int) = mutex.withLock {
		notesDatasource.deleteNote(id)
		syncJournal.recordIdDeletion(id)
		_noteContentChangedFlow.emit(Unit)
	}

	/** Keeps the property bag the note has now: the one in [noteContent] may be out of date. */
	suspend fun updateNote(noteContent: NoteContent, markForSync: Boolean = true) = mutex.withLock {
		val stored = notesDatasource.findNote(noteContent.id)
		saveNote(
			noteContent.copy(
				tags = cleanTags(noteContent.tags),
				props = stored.note?.props ?: noteContent.props,
			),
			replacing = stored,
		)

		if (markForSync) {
			markForSync(id = noteContent.id)
		}
		_noteContentChangedFlow.emit(Unit)
	}

	/** Sets one entry of [owner]'s section of the note's property bag. A null [value] removes it. */
	suspend fun setProperty(noteId: Int, owner: String, key: String, value: String?): CResult<Unit> = mutex.withLock {
		// The server refuses the whole note for one, even once the entry is removed.
		if (!owner.isTomlSafeName() || !key.isTomlSafeName()) {
			return@withLock CResult.failure(InvalidPropertyName())
		}

		val stored = notesDatasource.findNote(noteId)
		val note = stored.note
			?: return@withLock CResult.failure(IllegalArgumentException("No note for id: $noteId"))

		val props = note.props.with(owner, key, value, now = Clock.System.now().toEpochMilliseconds())
		// Merging can take a bag past the limit, and then it must still be possible to shrink it.
		val size = props.ownerSize(owner)
		if (size > MAX_OWNER_BYTES && size > note.props.ownerSize(owner)) {
			return@withLock CResult.failure(PropertyLimitExceeded())
		}

		// Once written, the change must be recorded even if the caller is cancelled, or no sync would send it.
		withContext(NonCancellable) {
			// Nothing but the bag may change: the note isn't marked dirty.
			saveNote(note.copy(props = props), replacing = stored)
			syncJournal.recordBagChange()
		}
		CResult.success(Unit)
	}

	/**
	 * Sync only. Stores [note] with [incoming] merged into its stored bag, and records nothing as changed.
	 * A stored note created in another second is a different note under the same id, so its bag is dropped.
	 */
	suspend fun storeSynced(note: NoteContent, incoming: PropertyBag?) = mutex.withLock {
		val stored = notesDatasource.findNote(note.id)
		val storedBag = stored.note?.takeIf { isSameNote(it.created, note.created) }?.props.orEmpty()
		saveNote(
			note.copy(
				tags = cleanTags(note.tags),
				props = mergeBags(storedBag, incoming.orEmpty()),
			),
			replacing = stored,
		)
		_noteContentChangedFlow.emit(Unit)
	}

	/**
	 * Sync only. Merges [incoming] into the bag of the note as it is now, and records nothing as changed. Does
	 * nothing when the note is gone, or was created in another second: that is a different note under the same id.
	 */
	suspend fun mergeSyncedBag(noteId: Int, created: Instant, incoming: PropertyBag) = mutex.withLock {
		val stored = notesDatasource.findNote(noteId)
		val note = stored.note?.takeIf { isSameNote(it.created, created) } ?: return@withLock
		val props = mergeBags(note.props, incoming)
		if (props != note.props) saveNote(note.copy(props = props), replacing = stored)
	}

	suspend fun reIdNote(oldId: Int, newId: Int) = mutex.withLock {
		val newNote = notesDatasource.reIdNote(oldId, newId)
		replaceInList(oldId, newNote)
		_noteContentChangedFlow.emit(Unit)
	}

	private suspend fun saveNote(note: NoteContent, replacing: NotesDatasource.StoredNote) {
		notesDatasource.updateNote(note, replacing)
		replaceInList(note.id, note)
	}

	/** Does nothing when note [id] isn't in the list, which may not have loaded yet. */
	private suspend fun replaceInList(id: Int, note: NoteContent) {
		if (_notes.any { it.note.id == id }) {
			updateNotes(_notes.map { if (it.note.id == id) NoteContainer(note) else it })
		}
	}

	fun validateNote(noteText: String, tags: Set<String> = emptySet()): NoteError {
		val trimmed = noteText.trim()
		return if (noteText.trim().length > MAX_NOTE_SIZE) {
			NoteError.TOO_LONG
		} else if (trimmed.isEmpty()) {
			NoteError.EMPTY
		} else if (tags.any { it.length > MAX_TAG_SIZE }) {
			NoteError.TAG_TOO_LONG
		} else {
			NoteError.NONE
		}
	}

	suspend fun getNoteById(id: Int): NoteContainer? {
		return notesListFlow.first().find { it.note.id == id }
	}

	override fun onScopeClose(scope: Scope) {
		notesScope.cancel("Closing NotesRepository")
	}

	companion object {
		const val MAX_NOTE_SIZE = 10000
		const val MAX_TAG_SIZE = 32
	}
}

/** The write would take an owner's section of a property bag past [MAX_OWNER_BYTES]. */
class PropertyLimitExceeded : Exception()

/** A property's owner or key has a character that a note file can't hold. */
class InvalidPropertyName : Exception()
