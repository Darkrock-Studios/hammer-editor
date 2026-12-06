package com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository

import com.darkrockstudios.apps.hammer.common.data.*
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.dependencyinjection.injectDefaultDispatcher
import com.darkrockstudios.apps.hammer.common.dependencyinjection.injectMainDispatcher
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import com.darkrockstudios.apps.hammer.common.util.debounceUntilQuiescentBy
import io.github.aakira.napier.Napier
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import okio.IOException
import org.koin.core.component.KoinComponent
import org.koin.core.scope.Scope
import org.koin.core.scope.ScopeCallback
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * The buffer / editing engine for scenes.
 *
 * Owns the in-memory scene buffers, the content debounce pipeline, temp-buffer autosave jobs,
 * dirty tracking, the buffer-update flow, and its own [editorScope] + [ScopeCallback] for temp
 * cleanup on project close.
 *
 * It is path-agnostic for full load/store: callers (SceneEditorService) resolve the on-disk path
 * via SceneRepository and pass it in. Temp autosave uses the flat buffer directory and needs no
 * tree path, so the debounce engine runs autonomously here.
 *
 * Deps: [SceneDatasource] only.
 */
class SceneContentRepository(
	private val projectDef: ProjectDef,
	private val sceneDatasource: SceneDatasource,
) : ScopeCallback, ProjectScoped, KoinComponent {

	override val projectScope = ProjectDefScope(projectDef)

	init {
		projectScope.scope.registerCallback(this)
	}

	private val dispatcherMain by injectMainDispatcher()
	private val dispatcherDefault by injectDefaultDispatcher()
	private val editorScope = CoroutineScope(dispatcherDefault)

	private val _contentFlow = MutableSharedFlow<SceneContentUpdate>(
		extraBufferCapacity = 1,
		replay = 1,
		onBufferOverflow = BufferOverflow.DROP_OLDEST
	)
	private val contentFlow: SharedFlow<SceneContentUpdate> = _contentFlow
	private var contentUpdateJob: Job? = null

	private val _bufferUpdateFlow = MutableSharedFlow<SceneBuffer>(
		extraBufferCapacity = 1,
		onBufferOverflow = BufferOverflow.DROP_OLDEST
	)
	private val bufferUpdateFlow: SharedFlow<SceneBuffer> = _bufferUpdateFlow

	private val _bufferPersistedFlow = MutableSharedFlow<BufferPersistedEvent>(
		extraBufferCapacity = 8,
		onBufferOverflow = BufferOverflow.DROP_OLDEST
	)
	val bufferPersistedFlow: SharedFlow<BufferPersistedEvent> = _bufferPersistedFlow

	private val _dirtyBufferIds = MutableStateFlow<PersistentSet<Int>>(persistentSetOf())

	/** The set of scene ids with unsaved buffers; re-emits on every dirty/clean transition. */
	val dirtyBufferIds: StateFlow<PersistentSet<Int>> = _dirtyBufferIds

	/**
	 * Held while a temp buffer write lands its file and while a temp file is cleared or moved, so a write
	 * that started before a clear can't put the file back after it. Never held across a whole write.
	 * Taken before [sceneBuffersLock].
	 */
	private val tempFileLock = reentrantLock()

	private val sceneBuffersLock = reentrantLock()
	private val sceneBuffers = mutableMapOf<Int, SceneBuffer>()

	/** Per scene, the revision of its buffer's content. Guarded by [sceneBuffersLock]. */
	private val revisions = mutableMapOf<Int, Long>()
	private val lastRevision = atomic(0L)

	private val updateSequence = atomic(0L)

	/**
	 * Per scene, the [SceneContentUpdate.sequence] of its last applied update, [replaceBuffer] or
	 * [forgetBuffer]; updates at or before it are stale. Guarded by [sceneBuffersLock].
	 */
	private val staleThrough = mutableMapOf<Int, Long>()

	/** Per scene, its newest update the debounce has not applied yet. Guarded by [sceneBuffersLock]. */
	private val pendingUpdates = mutableMapOf<Int, SceneContentUpdate>()

	/** Guarded by [sceneBuffersLock]: [forgetBuffer] runs on its caller's thread. */
	private val storeTempJobs = mutableMapOf<Int, Job>()

	private val tempBuffersRestored = atomic(false)

	/**
	 * Called with text from outside the editor (sync, a draft restore, [replaceBuffer], restored
	 * unsaved edits) under the
	 * buffer lock, just before it replaces the scene's buffer, so no reader sees the new buffer
	 * first. Must be quick.
	 */
	var onExternalContentApplied: ((content: SceneContent, revision: Long) -> Unit)? = null

	/**
	 * Starts the content debounce pipeline, restoring temp (unsaved) buffers from disk only when
	 * [restoreTempBuffers] is set. A scope that never restored them leaves them on disk at close.
	 */
	suspend fun initialize(restoreTempBuffers: Boolean = true) {
		if (restoreTempBuffers) restoreTempBuffers()

		contentUpdateJob = editorScope.launch {
			contentFlow.debounceUntilQuiescentBy({ it.content.scene.id }, BUFFER_COOL_DOWN)
				.collect { contentUpdate ->
					val check = if (contentUpdate.source == UpdateSource.Editor) checkRepeat(contentUpdate) else null
					if (updateSceneBufferContent(contentUpdate, check)) {
						launchSaveJob(contentUpdate.content.scene)
					}
				}
		}
	}

	fun subscribeToBufferUpdates(
		sceneDef: SceneItem?,
		scope: CoroutineScope,
		onBufferUpdate: suspend (SceneBuffer) -> Unit
	): Job {
		return scope.launch {
			bufferUpdateFlow.collect { newBuffer ->
				if (sceneDef == null || newBuffer.content.scene.id == sceneDef.id) {
					withContext(dispatcherMain) {
						onBufferUpdate(newBuffer)
					}
				}
			}
		}
	}

	fun onContentChanged(content: SceneContent, source: UpdateSource) {
		val update = sceneBuffersLock.withLock {
			SceneContentUpdate(content, source, updateSequence.incrementAndGet())
				.also { pendingUpdates[content.scene.id] = it }
		}
		editorScope.launch {
			_contentFlow.emit(update)
		}
	}

	/**
	 * Sets a scene's buffer at once, skipping the debounce, for a write from outside the editor. Dirty
	 * until saved. Edits still waiting in the debounce are dropped: they predate the new text.
	 */
	fun replaceBuffer(content: SceneContent) {
		sceneBuffersLock.withLock {
			staleThrough[content.scene.id] = updateSequence.incrementAndGet()
			pendingUpdates.remove(content.scene.id)
			val revision = lastRevision.incrementAndGet()
			onExternalContentApplied?.invoke(content, revision)
			updateSceneBuffer(SceneBuffer(content, dirty = true, source = UpdateSource.Repository), revision)
		}
	}

	/**
	 * Applies the scene's edits still waiting in the debounce to its buffer now, as if the cool-down
	 * had elapsed, so a save that follows includes everything typed.
	 */
	fun flushPendingContent(sceneId: Int) {
		val applied = sceneBuffersLock.withLock {
			pendingUpdates[sceneId]?.takeIf { updateSceneBufferContent(it) }
		} ?: return
		launchSaveJob(applied.content.scene)
	}

	/** True when the scene has unsaved edits from an earlier session that this scope has not restored. */
	fun hasUnrestoredEdits(sceneItem: SceneItem): Boolean =
		!tempBuffersRestored.value && sceneDatasource.hasTempScene(sceneItem)

	/**
	 * Rewrites the unsaved edits an earlier session left for the scene, while this scope has not
	 * restored them, so they come back rewritten. Returns true when they changed.
	 */
	fun updateUnrestoredEdits(sceneItem: SceneItem, transform: (String) -> String): Boolean =
		hasUnrestoredEdits(sceneItem) && sceneDatasource.updateTempSceneBuffer(
			sceneItem,
			commit = { replace -> tempFileLock.withLock { if (hasUnrestoredEdits(sceneItem)) replace() } },
			transform = transform,
		)

	/** The unsaved edits an earlier session left for the scene that this scope has not restored, or null. */
	fun loadUnrestoredEdits(sceneItem: SceneItem): String? =
		if (hasUnrestoredEdits(sceneItem)) sceneDatasource.loadTempSceneBuffer(sceneItem) else null

	/** The buffer an editor update was checked against, and whether it merely repeats that clean loaded text. */
	private class RepeatCheck(val buffer: SceneBuffer?, val repeats: Boolean)

	/** On the debounce path this runs outside the buffer lock; the comparison can export the whole scene. */
	private fun checkRepeat(update: SceneContentUpdate): RepeatCheck {
		val buffer = getSceneBuffer(update.content.scene.id)
		return RepeatCheck(buffer, buffer.isRepeatedBy(update.content))
	}

	private fun SceneBuffer?.isRepeatedBy(content: SceneContent): Boolean =
		this != null && !dirty && this.content.markdown != null && this.content == content

	/**
	 * Returns whether the buffer now holds unsaved edits that need a temp file. Held under the lock
	 * throughout, so a [replaceBuffer] cannot land between the staleness check and the update.
	 */
	private fun updateSceneBufferContent(
		update: SceneContentUpdate,
		check: RepeatCheck? = null,
	): Boolean = sceneBuffersLock.withLock {
		val (content, source) = update
		val sceneId = content.scene.id
		if (pendingUpdates[sceneId]?.let { it.sequence <= update.sequence } == true) pendingUpdates.remove(sceneId)
		if (update.sequence <= (staleThrough[sceneId] ?: 0)) return@withLock false
		staleThrough[sceneId] = update.sequence
		when {
			source == UpdateSource.Editor -> {
				// The editor also reports the text it was just loaded with; that is not an edit.
				val current = sceneBuffers[sceneId]
				val repeats = if (check != null && check.buffer === current) check.repeats else current.isRepeatedBy(content)
				if (repeats) {
					false
				} else {
					updateSceneBuffer(SceneBuffer(content, dirty = true, source = source))
					true
				}
			}

			else -> {
				val oldBuffer = sceneBuffers[content.scene.id]
				if (content != oldBuffer?.content || content.platformRepresentation?.stateCompare(oldBuffer.content.platformRepresentation) == true) {
					val dirty = source != UpdateSource.Sync
					val revision = lastRevision.incrementAndGet()
					onExternalContentApplied?.invoke(content, revision)
					updateSceneBuffer(SceneBuffer(content, dirty, source), revision)
					dirty
				} else {
					false
				}
			}
		}
	}

	/** A buffer replaced with new content takes a new revision, allocated under the lock to keep them in order. */
	private fun updateSceneBuffer(newBuffer: SceneBuffer, revision: Long? = null) {
		sceneBuffersLock.withLock {
			sceneBuffers[newBuffer.content.scene.id] = newBuffer
			revisions[newBuffer.content.scene.id] = revision ?: lastRevision.incrementAndGet()
			// Snapshot + publish under the lock so the dirty set can't lose a concurrent update.
			_dirtyBufferIds.value = getDirtyBufferIds()
		}
		_bufferUpdateFlow.tryEmit(newBuffer)
	}

	fun getSceneBuffer(sceneDef: SceneItem): SceneBuffer? = getSceneBuffer(sceneDef.id)
	fun getSceneBuffer(sceneId: Int): SceneBuffer? = sceneBuffersLock.withLock { sceneBuffers[sceneId] }

	fun snapshotBuffer(sceneId: Int): BufferSnapshot? = sceneBuffersLock.withLock {
		sceneBuffers[sceneId]?.let { BufferSnapshot(it, revisions.getValue(sceneId)) }
	}

	/** Runs [use] on the scene's buffer under the buffer lock, so no replacement lands meanwhile. */
	fun <T> withBufferSnapshot(sceneId: Int, use: (BufferSnapshot?) -> T): T =
		sceneBuffersLock.withLock { use(snapshotBuffer(sceneId)) }

	fun hasDirtyBuffer(sceneId: Int): Boolean =
		getSceneBuffer(sceneId)?.dirty == true

	fun hasDirtyBuffers(): Boolean = sceneBuffersLock.withLock {
		sceneBuffers.any { it.value.dirty }
	}

	fun getDirtyBufferIds(): PersistentSet<Int> = sceneBuffersLock.withLock {
		sceneBuffers
			.filter { it.value.dirty }
			.map { it.key }
			.toPersistentSet()
	}

	fun getDirtyBufferScenes(): List<SceneItem> = sceneBuffersLock.withLock {
		sceneBuffers.filter { it.value.dirty }.map { it.value.content.scene }
	}

	/** Loads a buffer from disk at the given path and caches it. Does not set a writing baseline. */
	fun loadBuffer(sceneItem: SceneItem, scenePath: HPath): BufferSnapshot {
		val cached = snapshotBuffer(sceneItem.id)
		return if (cached != null) {
			cached
		} else {
			val content = sceneDatasource.loadSceneBuffer(scenePath)
			val newBuffer = SceneBuffer(
				SceneContent(sceneItem, content),
				source = UpdateSource.Repository
			)
			// A buffer created while the file was read is newer than the file.
			sceneBuffersLock.withLock {
				snapshotBuffer(sceneItem.id) ?: run {
					val revision = lastRevision.incrementAndGet()
					updateSceneBuffer(newBuffer, revision)
					BufferSnapshot(newBuffer, revision)
				}
			}
		}
	}

	/**
	 * The scene's current content: the in-memory buffer if present, otherwise the on-disk
	 * content resolved from the filesystem. Does not cache or set a baseline — for fire-and-forget
	 * readers (e.g. draft creation) that just need the text.
	 */
	fun getCurrentSceneContent(sceneItem: SceneItem): String {
		val buffered = getSceneBuffer(sceneItem.id)
		return if (buffered != null) {
			buffered.content.coerceMarkdown()
		} else {
			val scenePath = sceneDatasource.resolveScenePathFromFilesystem(sceneItem.id)
				?: error("Scene file not found for ID ${sceneItem.id}")
			sceneDatasource.loadSceneBuffer(scenePath)
		}
	}

	/** Persists a buffer to its on-disk path, marks it clean, and clears its temp file. */
	suspend fun persistBuffer(snapshot: BufferSnapshot, scenePath: HPath): Boolean {
		val buffer = snapshot.buffer
		val success = sceneDatasource.storeSceneBuffer(buffer, scenePath)
		// A buffer that changed during the write keeps its newer text; its temp file goes only if it is
		// clean, and under the lock, so a temp save for newer text cannot be deleted after it is written.
		if (success) {
			tempFileLock.withLock {
				sceneBuffersLock.withLock {
					val sceneId = buffer.content.scene.id
					val unchanged = revisions[sceneId] == snapshot.revision
					if (unchanged) updateSceneBuffer(buffer.copy(dirty = false), snapshot.revision)
					if (unchanged || sceneBuffers[sceneId]?.dirty == false) {
						// The buffer is clean here, so its text is what is on disk. A save that finished after this
						// one may have committed newer text, which this snapshot must not put back in the file.
						val saved = sceneBuffers[sceneId]?.content ?: buffer.content
						retireTempScene(buffer.content.scene, saved.coerceMarkdown())
					}
				}
			}
		}
		return success
	}

	/**
	 * Removes a saved scene's recovery file. If it cannot be deleted, it is overwritten with the saved
	 * text instead, so a later restore reproduces what is on disk rather than older unsaved text that
	 * would overwrite this save. Throws if neither works, since the stale file would then survive.
	 */
	private fun retireTempScene(sceneItem: SceneItem, savedMarkdown: String) {
		try {
			clearTempScene(sceneItem)
		} catch (e: CancellationException) {
			throw e
		} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
			Napier.w("Scene ${sceneItem.id}: could not delete its temp recovery file, overwriting it with the saved text", e)
			tempFileLock.withLock { sceneDatasource.updateTempSceneBuffer(sceneItem) { savedMarkdown } }
		}
	}

	/**
	 * Drops the in-memory buffer + temp file and reloads from disk. Returns the reloaded buffer
	 * (so the caller can re-establish a writing baseline), or null if nothing was buffered.
	 */
	fun discardBuffer(sceneItem: SceneItem, scenePath: HPath): BufferSnapshot? =
		if (dropBuffer(sceneItem)) loadBuffer(sceneItem, scenePath) else null

	/**
	 * Drops the in-memory buffer + temp file without reloading. Returns whether one was buffered.
	 * Throws if the temp file cannot be deleted: it still holds the discarded text, which a later
	 * load would restore, so the caller must not treat the discard as done.
	 */
	fun dropBuffer(sceneItem: SceneItem): Boolean {
		val wasPresent = sceneBuffersLock.withLock {
			val removed = sceneBuffers.remove(sceneItem.id) != null
			revisions.remove(sceneItem.id)
			if (removed) _dirtyBufferIds.value = getDirtyBufferIds()
			removed
		}
		if (wasPresent) clearTempScene(sceneItem)
		return wasPresent
	}

	/**
	 * Drops a scene's buffer and temp file without saving, for a scene that is gone from the tree.
	 * Left behind, a dirty buffer would be saved back by the next save-all, recreating the scene, and
	 * a temp file would attach itself to a later scene that reuses the id.
	 */
	suspend fun forgetBuffer(sceneItem: SceneItem) {
		val pendingSave = sceneBuffersLock.withLock {
			staleThrough[sceneItem.id] = updateSequence.incrementAndGet()
			pendingUpdates.remove(sceneItem.id)
			if (sceneBuffers.remove(sceneItem.id) != null) _dirtyBufferIds.value = getDirtyBufferIds()
			revisions.remove(sceneItem.id)
			storeTempJobs.remove(sceneItem.id)
		}
		// Joined, so a temp save already writing cannot recreate the file after it is cleared.
		pendingSave?.cancelAndJoin()
		clearTempSceneBestEffort(sceneItem)
	}

	/**
	 * Deletes the scene's recovery file without failing the caller, whose own work has already
	 * committed. For an archived scene the file holds text that is on disk too, and is overwritten
	 * or removed by the scene's next cleanup.
	 */
	private fun clearTempSceneBestEffort(sceneItem: SceneItem) {
		try {
			clearTempScene(sceneItem)
		} catch (e: CancellationException) {
			throw e
		} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
			Napier.w("Scene ${sceneItem.id}: its temp recovery file could not be deleted", e)
		}
	}

	/** Moves a scene's buffer, in memory and its temp file, to [newId]. */
	suspend fun reIdBuffer(oldId: Int, newId: Int) {
		val (buffer, pendingSave) = sceneBuffersLock.withLock {
			// Debounced edits land first; then the old id goes stale so a late one cannot recreate it.
			pendingUpdates[oldId]?.let(::updateSceneBufferContent)
			staleThrough[oldId] = updateSequence.incrementAndGet()
			val moved = sceneBuffers.remove(oldId)?.let { old ->
				old.copy(content = old.content.copy(scene = old.content.scene.copy(id = newId)))
			}
			if (moved != null) {
				sceneBuffers[newId] = moved
				revisions[newId] = revisions.getValue(oldId)
			}
			revisions.remove(oldId)
			_dirtyBufferIds.value = getDirtyBufferIds()
			moved to storeTempJobs.remove(oldId)
		}
		// Joined, so a temp save already writing cannot recreate the old file after the move.
		pendingSave?.cancelAndJoin()
		tempFileLock.withLock { sceneDatasource.reIdTempSceneBuffer(oldId, newId) }
		if (buffer?.dirty == true) launchSaveJob(buffer.content.scene)
	}

	/** Stores all currently-dirty buffers to disk via [persist], one per dirty scene. */
	suspend fun forEachDirtyBuffer(persist: suspend (SceneItem) -> Unit) {
		getDirtyBufferScenes().forEach { persist(it) }
	}

	private fun launchSaveJob(sceneDef: SceneItem) {
		sceneBuffersLock.withLock {
			storeTempJobs[sceneDef.id]?.cancel("Starting a new one")
			val job = editorScope.launch(start = CoroutineStart.LAZY) {
				storeTempSceneBuffer(sceneDef)
				val self = coroutineContext.job
				sceneBuffersLock.withLock { if (storeTempJobs[sceneDef.id] == self) storeTempJobs.remove(sceneDef.id) }
			}
			storeTempJobs[sceneDef.id] = job
			job.start()
		}
	}

	private fun storeTempSceneBuffer(sceneItem: SceneItem): Boolean {
		val snapshot = snapshotBuffer(sceneItem.id)
		if (snapshot == null) {
			Napier.e { "Failed to store scene: ${sceneItem.id} - ${sceneItem.name}, no buffer present" }
			return false
		}
		val buffer = snapshot.buffer
		// Saved or replaced by synced content since this job was launched.
		if (!buffer.dirty) return false
		val success = sceneDatasource.storeTempSceneBuffer(buffer) { replace ->
			tempFileLock.withLock {
				// Saved, dropped, re-IDed or edited again while this was writing.
				val current = snapshotBuffer(sceneItem.id)
				if (current?.revision == snapshot.revision && current.buffer.dirty) replace()
			}
		}
		if (success) {
			_bufferPersistedFlow.tryEmit(BufferPersistedEvent(sceneItem.id, buffer.source, buffer.content, snapshot.revision))
		}
		return success
	}

	/** Loads temp (unsaved) buffers from disk as dirty buffers. Only the first call does anything. */
	fun restoreTempBuffers() = tempFileLock.withLock {
		// Under the lock, so a rewrite of unrestored edits lands either before this reads them or not at all.
		if (!tempBuffersRestored.compareAndSet(expect = false, update = true)) return@withLock
		for (content in sceneDatasource.getSceneTempBufferContents()) {
			sceneBuffersLock.withLock {
				val revision = lastRevision.incrementAndGet()
				onExternalContentApplied?.invoke(content, revision)
				updateSceneBuffer(SceneBuffer(content, true, UpdateSource.Repository), revision)
			}
		}
	}

	private fun clearTempScene(sceneItem: SceneItem) = tempFileLock.withLock { sceneDatasource.clearTempScene(sceneItem) }

	override fun onScopeClose(scope: Scope) {
		contentUpdateJob?.cancel("Editor Closed")
		val deadline = TimeSource.Monotonic.markNow() + SHUTDOWN_SAVE_TIMEOUT
		// Time-bounded so a stuck save can't block process shutdown. The lock is taken outside the
		// timeout block, which can time out after the block's last line has run.
		val tempFilesLocked = runBlocking {
			withTimeoutOrNull(SHUTDOWN_SAVE_TIMEOUT) {
				sceneBuffersLock.withLock { storeTempJobs.values.toList() }.joinAll()
			} ?: Napier.w("Timed out waiting for temp scene saves on close; forcing shutdown.")
			var locked = tempFileLock.tryLock()
			while (!locked && deadline.hasNotPassedNow()) {
				delay(TEMP_FILE_LOCK_POLL)
				locked = tempFileLock.tryLock()
			}
			locked
		}
		editorScope.cancel("Editor Closed")
		// Thar be dragons: a scope can close without the user choosing Save or Discard, and a dirty
		// buffer's temp file is the only durable copy of that work. Only clean buffers are cleared, and
		// only in a scope that restored the temp buffers, which otherwise leaves them for the next one.
		// A save still writing past the timeout re-checks its buffer before landing, so it can't put a
		// cleared file back. The lock is only out of reach if moving a file stalls; then nothing is cleared.
		if (tempFilesLocked) {
			try {
				if (tempBuffersRestored.value) clearSavedTempBuffers()
			} finally {
				tempFileLock.unlock()
			}
		} else {
			Napier.w("Temp scene files are busy on close; leaving saved scenes' temp buffers in place.")
		}
		Napier.i("SceneContentRepository Closed.")
	}

	private fun clearSavedTempBuffers() {
		val dirtyIds = getDirtyBufferIds()
		try {
			sceneDatasource.getSceneTempBufferContents()
				.filterNot { it.scene.id in dirtyIds }
				.forEach { clearTempScene(it.scene) }
		} catch (e: IOException) {
			Napier.w("Could not clear saved scenes' temp buffers on close", e)
		}
	}

	companion object {
		val BUFFER_COOL_DOWN = 500.milliseconds
		val SHUTDOWN_SAVE_TIMEOUT = 5000.milliseconds
		private val TEMP_FILE_LOCK_POLL = 10.milliseconds
	}
}
