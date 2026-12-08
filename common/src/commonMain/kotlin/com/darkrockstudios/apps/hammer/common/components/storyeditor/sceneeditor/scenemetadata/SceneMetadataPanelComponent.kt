package com.darkrockstudios.apps.hammer.common.components.storyeditor.sceneeditor.scenemetadata

import com.arkivanov.decompose.ComponentContext
import com.arkivanov.decompose.value.MutableValue
import com.arkivanov.decompose.value.Value
import com.arkivanov.decompose.value.getAndUpdate
import com.darkrockstudios.apps.hammer.base.timeline.TimelineKind
import com.darkrockstudios.apps.hammer.common.components.ProjectComponentBase
import com.darkrockstudios.apps.hammer.common.components.timeline.TimelinePlacementLink
import com.darkrockstudios.apps.hammer.common.components.timeline.placementLinks
import com.darkrockstudios.apps.hammer.common.data.SceneBuffer
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.drafts.SceneDraftsDatasource
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaService
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EntryLoadError
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryDef
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.projectGet
import com.darkrockstudios.apps.hammer.common.data.projectInject
import com.darkrockstudios.apps.hammer.base.markdown.countWords
import com.darkrockstudios.apps.hammer.common.data.references.ScrubInvalidReferencesUseCase
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneEditorService
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.scenemetadata.SceneMetadata
import com.darkrockstudios.apps.hammer.common.data.tagindex.parseTagInput
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimelineService
import com.darkrockstudios.apps.hammer.common.dependencyinjection.APP_SCOPE
import com.darkrockstudios.apps.hammer.common.util.debounceUntilQuiescent
import io.github.aakira.napier.Napier
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.IOException
import org.koin.core.component.inject
import org.koin.core.qualifier.named
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds

class SceneMetadataPanelComponent(
	componentContext: ComponentContext,
	private val originalSceneItem: SceneItem,
	private val showEntry: (EntryDef) -> Unit,
	private val onShowGlobalSearchForTag: (String) -> Unit,
	private val onShowTimelineEvent: (eventId: Int) -> Unit,
) : ProjectComponentBase(originalSceneItem.projectDef, componentContext),
	SceneMetadataPanel {

	private val appScope: CoroutineScope by inject(named(APP_SCOPE))

	// Resolved eagerly because onDestroy uses them, and on project close the project scope is
	// closed before this component is destroyed: a lazy first-resolve there would crash.
	private val sceneEditor: SceneEditorService = projectGet()
	private val scrubInvalidReferences: ScrubInvalidReferencesUseCase = projectGet()

	private val encyclopediaService: EncyclopediaService by projectInject()
	private val timelineService: TimelineService by projectInject()

	private val searchableEntries = MutableStateFlow<List<SearchableEntry>>(emptyList())

	private val _state = MutableValue(
		SceneMetadataPanel.State(
			originalSceneItem,
			"",
			""
		)
	)
	override val state: Value<SceneMetadataPanel.State> = _state

	private var bufferUpdateSubscription: Job? = null
	private var metadataLoaded = false

	/** The metadata last known to be on disk; a text field that differs from it holds a local edit. */
	private val persistedMetadata = atomic<SceneMetadata?>(null)

	// Counts local changes, bumped after each commits to state. A store records the count it read before
	// confirming the state matched what it wrote, so an edit landing mid-store stays pending.
	private val editCount = atomic(0)
	private val storedEditCount = atomic(0)

	// True while any local change is waiting on the debounced store.
	private val storePending: Boolean get() = editCount.value != storedEditCount.value

	private val _metadataUpdateFlow = MutableSharedFlow<SceneMetadata>(
		extraBufferCapacity = 1,
		replay = 1,
		onBufferOverflow = BufferOverflow.DROP_OLDEST
	)
	private val metadataStoreFlow: SharedFlow<SceneMetadata> = _metadataUpdateFlow
	private var metadataStoreJob: Job? = null

	override fun onCreate() {
		super.onCreate()
		subscribeToBufferUpdates()
		subscribeToMetadataUpdates()
		startMetadataStore()

		scope.launch {
			sceneEditor.getSceneBuffer(originalSceneItem)?.let { sceneBuf ->
				onBufferUpdate(sceneBuf)
			}

			loadSceneData()
			loadMetadataData()
		}

		scope.launch {
			encyclopediaService.entryListFlow.collect { defs ->
				rebuildSearchableEntries(defs)
				refreshReferences()
			}
		}

		scope.launch {
			timelineService.placementLinks(TimelineKind.SCENE, originalSceneItem.id).collect { links ->
				withContext(dispatcherMain) { _state.getAndUpdate { it.copy(timelines = links) } }
			}
		}

		// Force the encyclopedia to publish its entry list so the search cache and
		// chip resolver have data even if no other part of the UI has triggered a
		// load yet.
		scope.launch { encyclopediaService.ensureEntriesLoaded() }
	}

	private fun subscribeToMetadataUpdates() {
		scope.launch {
			sceneEditor.metadataUpdateFlow
				.filter { it.sceneId == originalSceneItem.id }
				.collect { update ->
					val external = update.metadata
					val current = state.value.metadata
					val persisted = persistedMetadata.getAndSet(external)
					// The user-editable text fields keep a local edit and take the external write
					// otherwise; everything else (refs, tags, future-added fields) takes the external
					// write. Listing the local-owned fields is the more stable invariant when
					// SceneMetadata gains new fields.
					fun pick(field: (SceneMetadata) -> String): String =
						if (persisted == null || field(current) != field(persisted)) field(current) else field(external)
					val merged = external.copy(
						outline = pick { it.outline },
						notes = pick { it.notes },
						currentDraftName = pick { it.currentDraftName },
					)
					if (merged == current) return@collect
					// Storage already holds an unchanged merge. The state and the pending count change
					// together on the main dispatcher, so a destroy cannot see one without the other.
					val needsStore = storePending || merged != external
					withContext(dispatcherMain) {
						_state.getAndUpdate { it.copy(metadata = merged) }
						if (needsStore) editCount.incrementAndGet()
					}
					// Re-emit so a pending debounced write picks up the merged state instead of
					// the stale value it had queued.
					if (needsStore) {
						if (_metadataUpdateFlow.tryEmit(merged).not()) {
							Napier.w { "Failed to re-emit merged metadata after external update" }
						}
					}
					refreshReferences()
				}
		}
	}

	private suspend fun rebuildSearchableEntries(defs: List<EntryDef>) {
		searchableEntries.value = defs.mapNotNull { def ->
			val container = try {
				encyclopediaService.loadEntry(def)
			} catch (e: EntryLoadError) {
				Napier.w("Skipping unreadable encyclopedia entry ${def.id} in reference search", e)
				return@mapNotNull null
			}
			val terms = (listOf(def.name) + container.entry.aliases)
				.filter { it.isNotBlank() }
				.map { it.lowercase() }
			SearchableEntry(entryDef = def, lowerCaseSearchTerms = terms)
		}
	}

	override fun onSceneItemChanged(sceneItem: SceneItem) {
		_state.getAndUpdate { it.copy(sceneItem = sceneItem) }
		scope.launch {
			loadSceneData()
		}
	}

	private suspend fun loadMetadataData() {
		val metadata = sceneEditor.loadSceneMetadata(originalSceneItem.id)
		persistedMetadata.value = metadata
		metadataLoaded = true
		_state.getAndUpdate {
			it.copy(
				metadata = metadata,
			)
		}
		refreshReferences()
	}

	private suspend fun refreshReferences() {
		val metadata = state.value.metadata
		val confirmed = metadata.confirmedReferences.mapNotNull { encyclopediaService.findEntryDef(it) }
			.sortedBy { it.name.lowercase() }
		val dismissed = metadata.dismissedReferences.mapNotNull { encyclopediaService.findEntryDef(it) }
			.sortedBy { it.name.lowercase() }

		withContext(dispatcherMain) {
			_state.getAndUpdate {
				if (it.confirmedRefs == confirmed && it.dismissedRefs == dismissed) {
					it
				} else {
					it.copy(
						confirmedRefs = confirmed,
						dismissedRefs = dismissed,
					)
				}
			}
		}
	}

	private suspend fun loadSceneData() {
		// Scene may have been removed from the tree (sync, delete from another component)
		// between subscribing to updates and this refresh; bail rather than crashing.
		val path = sceneEditor.getSceneFilePathOrNull(originalSceneItem.id) ?: return
		val filename = sceneEditor.getSceneFilename(path)
		_state.getAndUpdate {
			it.copy(
				filename = filename,
				path = path.path
			)
		}
	}

	private fun subscribeToBufferUpdates() {
		Napier.d { "SceneMetadataComponent start collecting buffer updates" }

		bufferUpdateSubscription?.cancel()

		bufferUpdateSubscription =
			sceneEditor.subscribeToBufferUpdates(originalSceneItem, scope, ::onBufferUpdate)
	}

	private fun startMetadataStore() {
		metadataStoreJob = scope.launch {
			metadataStoreFlow.debounceUntilQuiescent(STORE_COOL_DOWN).collect { metadata ->
				val editsSeen = editCount.value
				// Self-healing fail-safe: drop reference IDs whose entry no longer exists
				val scrubbed = scrubInvalidReferences(metadata)
				try {
					sceneEditor.storeMetadata(scrubbed, originalSceneItem.id)
				} catch (e: IOException) {
					Napier.e("Failed to store metadata for scene ${originalSceneItem.id}", e)
					return@collect
				}
				persistedMetadata.value = scrubbed
				if (state.value.metadata == metadata) storedEditCount.value = editsSeen
			}
		}
	}

	private suspend fun onBufferUpdate(sceneBuffer: SceneBuffer) = withContext(dispatcherDefault) {
		val wordCount = calculateWordCount(sceneBuffer)

		withContext(dispatcherMain) {
			_state.getAndUpdate {
				it.copy(wordCount = wordCount)
			}
		}
		refreshReferences()
	}

	private fun calculateWordCount(sceneBuffer: SceneBuffer): Int {
		// TODO hopefully in the future we'll be able to access some raw text
		// without having to convert to markdown
		return countWords(sceneBuffer.content.coerceMarkdown())
	}

	override fun updateOutline(text: String) {
		_state.getAndUpdate {
			val updated = it.metadata.copy(outline = text)
			if (_metadataUpdateFlow.tryEmit(updated).not()) {
				Napier.w { "Failed to emit metadataUpdate for Outline" }
			}
			it.copy(
				metadata = updated
			)
		}
		editCount.incrementAndGet()
	}

	override fun updateNotes(text: String) {
		_state.getAndUpdate {
			val updated = it.metadata.copy(notes = text)
			if (_metadataUpdateFlow.tryEmit(updated).not()) {
				Napier.w { "Failed to emit metadataUpdate for Notes" }
			}
			it.copy(
				metadata = it.metadata.copy(notes = text)
			)
		}
		editCount.incrementAndGet()
	}

	override fun updateDraftName(text: String) {
		_state.getAndUpdate {
			val updated = it.metadata.copy(currentDraftName = text)
			if (_metadataUpdateFlow.tryEmit(updated).not()) {
				Napier.w { "Failed to emit metadataUpdate for Draft Name" }
			}
			it.copy(
				metadata = it.metadata.copy(currentDraftName = text)
			)
		}
		editCount.incrementAndGet()
	}

	override fun validateDraftName(text: String): Boolean {
		return SceneDraftsDatasource.validDraftName(text)
	}

	override fun addConfirmedReference(entryId: Int) {
		mutateMetadata { it.withReferences(confirm = setOf(entryId)) }
	}

	override fun searchEntriesForAdd(
		query: String,
		types: Set<EntryType>,
		maxResults: Int,
	): List<SceneMetadataPanel.AddSuggestion> {
		val metadata = state.value.metadata
		return filterEntriesForAdd(
			query = query,
			entries = searchableEntries.value,
			confirmedIds = metadata.confirmedReferences,
			dismissedIds = metadata.dismissedReferences,
			maxResults = maxResults,
			types = types,
		)
	}

	override fun dismissReference(entryId: Int) {
		mutateMetadata { it.withReferences(dismiss = setOf(entryId)) }
	}

	override fun restoreDismissedReference(entryId: Int) {
		mutateMetadata { it.withReferences(clear = setOf(entryId)) }
	}

	override fun addTags(input: String) {
		val cleaned = parseTagInput(input)
		if (cleaned.isEmpty()) return
		mutateMetadata { it.copy(tags = it.tags + cleaned) }
	}

	override fun removeTag(tag: String) {
		if (tag !in state.value.metadata.tags) return
		mutateMetadata { it.copy(tags = it.tags - tag) }
	}

	override fun navigateToEntry(entryDef: EntryDef) {
		showEntry(entryDef)
	}

	override fun showGlobalSearchForTag(tag: String) {
		onShowGlobalSearchForTag(tag)
	}

	override fun showTimelinePlacement(placement: TimelinePlacementLink) {
		onShowTimelineEvent(placement.eventId)
	}

	private fun mutateMetadata(transform: (SceneMetadata) -> SceneMetadata) {
		_state.getAndUpdate {
			val updated = transform(it.metadata)
			if (_metadataUpdateFlow.tryEmit(updated).not()) {
				Napier.w { "Failed to emit metadataUpdate for reference change" }
			}
			it.copy(metadata = updated)
		}
		editCount.incrementAndGet()
		scope.launch { refreshReferences() }
	}

	override fun onDestroy() {
		super.onDestroy()
		bufferUpdateSubscription?.cancel()
		bufferUpdateSubscription = null

		// If the load never completed, state still holds the default empty metadata;
		// flushing it would wipe the scene's stored metadata.
		if (metadataLoaded.not()) return

		// A write marks the scene for sync and restamps it, which re-syncs an untouched scene on the
		// next launch, after the close-time sync has already run.
		if (storePending.not()) return

		// The scrub does filesystem walks, so it runs off the lifecycle thread.
		val metadata = state.value.metadata
		appScope.launch {
			try {
				sceneEditor.storeMetadata(scrubInvalidReferences(metadata), originalSceneItem.id)
			} catch (e: IOException) {
				Napier.e("Failed to flush metadata for scene ${originalSceneItem.id}", e)
			}
		}
	}

	companion object {
		val STORE_COOL_DOWN = 500.milliseconds
	}
}