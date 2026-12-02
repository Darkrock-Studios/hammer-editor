package com.darkrockstudios.apps.hammer.common.data.tagindex

import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.ProjectScoped
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaRepository
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EntryLoadError
import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneMetadataRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneRepository
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineRepository
import com.darkrockstudios.apps.hammer.common.dependencyinjection.DISPATCHER_DEFAULT
import com.darkrockstudios.apps.hammer.common.dependencyinjection.DISPATCHER_IO
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import io.github.aakira.napier.Napier
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.qualifier.named
import org.koin.core.scope.Scope
import org.koin.core.scope.ScopeCallback
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds

@OptIn(FlowPreview::class)
class TagIndexService(
	projectDef: ProjectDef,
	private val encyclopediaRepository: EncyclopediaRepository,
	private val notesRepository: NotesRepository,
	private val timeLineRepository: TimeLineRepository,
	private val sceneRepository: SceneRepository,
	private val sceneMetadataRepository: SceneMetadataRepository,
) : ScopeCallback, ProjectScoped, KoinComponent {

	override val projectScope = ProjectDefScope(projectDef)

	private val dispatcherDefault: CoroutineContext by inject(named(DISPATCHER_DEFAULT))
	private val dispatcherIo: CoroutineContext by inject(named(DISPATCHER_IO))
	private val serviceScope = CoroutineScope(dispatcherDefault)

	private val _tagIndex = MutableStateFlow(TagIndex.EMPTY)
	val tagIndex: StateFlow<TagIndex> = _tagIndex.asStateFlow()

	private val _isCalculating = MutableStateFlow(false)
	val isCalculating: StateFlow<Boolean> = _isCalculating.asStateFlow()

	private val firstBuild = CompletableDeferred<Unit>()

	// Scene metadata writes also fire for outline/notes/draft-name edits, so filter to
	// emissions where the tag set actually changed - otherwise typing in the outline
	// thrashes the index rebuild.
	private val sceneTagChangedFlow = flow {
		val seenTags = mutableMapOf<Int, Set<String>>()
		sceneMetadataRepository.metadataUpdateFlow.collect { (sceneId, metadata) ->
			if (seenTags[sceneId].orEmpty() != metadata.tags) {
				seenTags[sceneId] = metadata.tags
				emit(Unit)
			}
		}
	}

	init {
		projectScope.scope.registerCallback(this)
		serviceScope.launch {
			merge(
				encyclopediaRepository.entryContentChangedFlow,
				notesRepository.noteContentChangedFlow,
				timeLineRepository.eventContentChangedFlow,
				sceneTagChangedFlow,
			)
				.onStart { emit(Unit) }
				.debounce(REBUILD_DEBOUNCE)
				.collect { rebuild() }
		}
	}

	/**
	 * [tagIndex] once it has been built, or has failed to be, at least once. Until then it is empty, as
	 * it is for a while after the project opens or this service is first asked for.
	 */
	suspend fun builtIndex(): TagIndex {
		firstBuild.await()
		return _tagIndex.value
	}

	fun getRankedTags(limit: Int = Int.MAX_VALUE): List<TagCount> = _tagIndex.value.rankedTags(limit)

	fun getRankedTags(type: TaggedEntityType, limit: Int = Int.MAX_VALUE): List<TagCount> =
		_tagIndex.value.rankedTags(type, limit)

	fun getEntitiesWithTag(tag: String): Set<TaggedEntityRef> =
		_tagIndex.value.tagToEntities[tag].orEmpty()

	fun suggest(prefix: String, limit: Int = 10): List<TagCount> {
		val needle = normalizeTagNeedle(prefix)
		if (needle.isEmpty()) return getRankedTags(limit)
		return _tagIndex.value.tagToEntities
			.filterKeys { it.startsWith(needle, ignoreCase = true) }
			.toRankedTagCounts(limit) { it.size }
	}

	@Suppress("TooGenericExceptionCaught") // Background rebuild must not crash on any failure
	private suspend fun rebuild() {
		_isCalculating.value = true
		try {
			_tagIndex.value = buildTagIndex()
		} catch (t: Throwable) {
			Napier.e("TagIndexService rebuild failed", t)
		} finally {
			_isCalculating.value = false
			firstBuild.complete(Unit)
		}
	}

	/**
	 * Loads tags from notes, timeline events, encyclopedia entries and scene metadata. Called directly
	 * by callers that need the index as of now, not as of the last debounced rebuild.
	 */
	suspend fun buildTagIndex(): TagIndex {
		val tagToEntities = mutableMapOf<String, MutableSet<TaggedEntityRef>>()
		val countsByType = mutableMapOf<TaggedEntityType, MutableMap<String, Int>>()

		val noteContainers = notesRepository.notesListFlow.first()
		for (container in noteContainers) {
			val ref = TaggedEntityRef(TaggedEntityType.Note, container.note.id)
			for (tag in container.note.tags) {
				accumulate(tagToEntities, countsByType, TaggedEntityType.Note, tag, ref)
			}
		}

		val timeline = timeLineRepository.timelineFlow.first()
		for (event in timeline.events) {
			val ref = TaggedEntityRef(TaggedEntityType.TimelineEvent, event.id)
			for (tag in event.tags) {
				accumulate(tagToEntities, countsByType, TaggedEntityType.TimelineEvent, tag, ref)
			}
		}

		// Read from disk: the repository's entry list can be behind after a create, rename or delete.
		val entryDefs = encyclopediaRepository.readEntryDefs()
		val entries = coroutineScope {
			entryDefs.map { def ->
				async {
					try {
						def.id to encyclopediaRepository.loadEntry(def).entry.tags
					} catch (e: EntryLoadError) {
						Napier.w("Skipping unreadable encyclopedia entry ${def.id} in the tag index", e)
						null
					}
				}
			}.awaitAll().filterNotNull()
		}
		for ((entryId, tags) in entries) {
			val ref = TaggedEntityRef(TaggedEntityType.Encyclopedia, entryId)
			for (tag in tags) {
				accumulate(tagToEntities, countsByType, TaggedEntityType.Encyclopedia, tag, ref)
			}
		}

		val sceneTags = withContext(dispatcherIo) {
			val sceneItems = sceneRepository.getScenes()
				.filter { it.type == SceneItem.Type.Scene } + sceneRepository.getArchivedScenes()
			coroutineScope {
				sceneItems.map { scene ->
					async { scene.id to sceneMetadataRepository.loadSceneMetadata(scene.id).tags }
				}.awaitAll()
			}
		}
		for ((sceneId, tags) in sceneTags) {
			val ref = TaggedEntityRef(TaggedEntityType.Scene, sceneId)
			for (tag in tags) {
				accumulate(tagToEntities, countsByType, TaggedEntityType.Scene, tag, ref)
			}
		}

		return TagIndex(
			tagToEntities = tagToEntities.mapValues { it.value.toSet() },
			countsByType = countsByType.mapValues { it.value.toMap() },
		)
	}

	// Normalized on the way in rather than trusting every writer to have called cleanTags: a tag
	// that reached disk decomposed would otherwise be a key no typed needle can ever match.
	private fun accumulate(
		tagToEntities: MutableMap<String, MutableSet<TaggedEntityRef>>,
		countsByType: MutableMap<TaggedEntityType, MutableMap<String, Int>>,
		type: TaggedEntityType,
		tag: String,
		ref: TaggedEntityRef,
	) {
		val key = normalizeTagNeedle(tag)
		if (key.isEmpty()) return
		tagToEntities.getOrPut(key) { mutableSetOf() }.add(ref)
		val perType = countsByType.getOrPut(type) { mutableMapOf() }
		perType[key] = (perType[key] ?: 0) + 1
	}

	override fun onScopeClose(scope: Scope) {
		serviceScope.cancel("TagIndexService Closed")
	}

	private companion object {
		val REBUILD_DEBOUNCE = 150.milliseconds
	}
}
