package com.darkrockstudios.apps.hammer.common.data.sync.projectsync.synchronizers

import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.EntityHash
import com.darkrockstudios.apps.hammer.base.http.EntityType
import com.darkrockstudios.apps.hammer.base.http.synchronizer.EntityHasher
import com.darkrockstudios.apps.hammer.base.http.synchronizer.PropertyBagHasher
import com.darkrockstudios.apps.hammer.base.props.PropertyBag
import com.darkrockstudios.apps.hammer.base.props.isSameNote
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.ProjectScoped
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.notesrepository.note.NoteContent
import com.darkrockstudios.apps.hammer.common.data.projectbackup.mergeAfterRestore
import com.darkrockstudios.apps.hammer.common.data.projectInject
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.EntitySynchronizer
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.OnSyncLog
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.syncLogI
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.server.ServerProjectApi
import com.darkrockstudios.apps.hammer.common.util.StrRes
import com.darkrockstudios.apps.hammer.sync_note_deleted
import kotlinx.coroutines.flow.first

class ClientNoteSynchronizer(
	projectDef: ProjectDef,
	serverProjectApi: ServerProjectApi,
	private val strRes: StrRes,
) : EntitySynchronizer<ApiProjectEntity.NoteEntity>(
	projectDef,
	serverProjectApi,
), ProjectScoped {

	override val projectScope = ProjectDefScope(projectDef)
	private val notesRepository: NotesRepository by projectInject()
	private val syncJournal: SyncJournal by projectInject()

	override suspend fun prepareForSync() {
		notesRepository.loadNotes()
		notesRepository.notesListFlow.first()
	}

	override suspend fun ownsEntity(id: Int): Boolean {
		val notes = notesRepository.notesListFlow.first()
		return notes.any { it.note.id == id }
	}

	override suspend fun getEntityHash(id: Int): String {
		val notes = notesRepository.getNotes()
		val noteContainer = notes.firstOrNull { it.note.id == id }
			?: throw IllegalStateException("Note $id not found")
		return EntityHasher.hashNote(
			id = noteContainer.note.id,
			created = noteContainer.note.created,
			content = noteContainer.note.content,
			tags = noteContainer.note.tags,
		)
	}

	override suspend fun getBagHash(id: Int): String? =
		notesRepository.findNoteForId(id)?.let { PropertyBagHasher.hash(it.props) }

	/** A note marked dirty before the sync began is uploaded, so one marked here was edited since. */
	override suspend fun hasUnsavedEdits(id: Int): Boolean = syncJournal.isEntityDirty(id)

	override suspend fun createEntityForId(id: Int): ApiProjectEntity.NoteEntity {
		val note = notesRepository.getNoteById(id)?.note
			?: throw IllegalStateException("Note $id not found")
		return ApiProjectEntity.NoteEntity(
			id = id,
			created = note.created,
			content = note.content,
			tags = note.tags,
			props = note.props,
		)
	}

	override suspend fun storeEntity(
		serverEntity: ApiProjectEntity.NoteEntity,
		syncId: String,
		onLog: OnSyncLog
	): Boolean {
		val updatedNote = NoteContent(
			id = serverEntity.id,
			created = serverEntity.created,
			content = serverEntity.content,
			tags = serverEntity.tags,
		)

		notesRepository.storeSynced(updatedNote, incoming = incomingBag(serverEntity))

		return true
	}

	/**
	 * Merges only the server's bag, for a download whose text matches the local note's or is still to be
	 * conflict-checked. The text and tags aren't written: they may have been edited since they were hashed.
	 */
	suspend fun mergeBag(serverEntity: ApiProjectEntity.NoteEntity) {
		incomingBag(serverEntity)?.let { notesRepository.mergeSyncedBag(serverEntity.id, serverEntity.created, it) }
	}

	/** The bag to merge into the local note. After a restore, that undoes what was added since the backup. */
	private suspend fun incomingBag(serverEntity: ApiProjectEntity.NoteEntity): PropertyBag? {
		val serverBag = serverEntity.props
		if (serverBag.isNullOrEmpty()) return serverBag
		val restored = syncJournal.restoredBoards() ?: return serverBag
		// A note not held here was added since the backup, and keeps its place on the boards.
		val local = notesRepository.findNoteForId(serverEntity.id)?.takeIf { isSameNote(it.created, serverEntity.created) }
			?: return serverBag
		return mergeAfterRestore(local.props, serverBag, restored)
	}

	override suspend fun reIdEntity(oldId: Int, newId: Int): Set<Int> {
		notesRepository.reIdNote(oldId, newId)
		return emptySet()
	}

	// Loaded before returning: the sync recounts the statistics next, and they count this list.
	override suspend fun finalizeSync() {
		notesRepository.loadNotesImperative()
	}

	override fun getEntityType() = EntityType.Note

	override suspend fun deleteEntityLocal(id: Int, onLog: OnSyncLog) {
		notesRepository.deleteNote(id)
		onLog(syncLogI(strRes.get(Res.string.sync_note_deleted, id), projectDef))
	}

	override suspend fun hashEntities(newIds: List<Int>): Set<EntityHash> {
		return notesRepository.getNotes()
			.filter { newIds.contains(it.note.id).not() }
			.map { note ->
				val hash = getEntityHash(note.note.id)
				EntityHash(note.note.id, hash, bagHash = PropertyBagHasher.hash(note.note.props))
			}.toSet()
	}
}