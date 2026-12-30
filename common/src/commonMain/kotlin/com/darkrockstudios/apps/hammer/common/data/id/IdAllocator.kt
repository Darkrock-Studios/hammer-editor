package com.darkrockstudios.apps.hammer.common.data.id

import com.darkrockstudios.apps.hammer.base.http.EntityType
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.ProjectScoped
import com.darkrockstudios.apps.hammer.common.data.id.datasources.*
import com.darkrockstudios.apps.hammer.common.data.projectInject
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import org.koin.core.component.get
import kotlin.math.max

/** [complete] is false when some entity storage couldn't be read, so an absent ID proves nothing. */
data class EntityIds(val ids: Set<Int>, val complete: Boolean)

class IdAllocator(private val projectDef: ProjectDef) : ProjectScoped {
	override val projectScope = ProjectDefScope(projectDef)
	private val syncJournal: SyncJournal by projectInject()

	private val idDatasources: Set<IdDatasource> by lazy { getIdSources(projectScope) }

	private val mutex = reentrantLock()

	private var nextId: Int = -1

	fun peekNextId(): Int = nextId
	fun peekLastId(): Int = nextId - 1

	suspend fun findNextId() {
		mutex.withLock {
			var lastId = idDatasources.maxOfOrNull { it.findHighestId(projectDef) } ?: -1

			if (syncJournal.recordsChanges()) {
				syncJournal.deletedIds().maxOrNull()?.let { maxDeletedId ->
					lastId = max(lastId, maxDeletedId)
				}
				syncJournal.pendingReIds().forEach { lastId = max(lastId, it.newId) }
			}

			nextId = if (lastId < 0) {
				1
			} else {
				lastId + 1
			}
		}
	}

	private suspend fun recordNewId(claimedId: Int) {
		if (syncJournal.recordsChanges()) {
			syncJournal.recordNewId(claimedId)
		}
	}

	suspend fun claimNextId(): Int {
		return mutex.withLock {
			val newSceneId = nextId
			recordNewId(newSceneId)
			nextId += 1
			newSceneId
		}
	}

	companion object {
		/** Every entity ID the project has on disk. */
		fun findEntityIds(projectDef: ProjectDef, idDatasources: Set<IdDatasource>): EntityIds {
			val idsBySource = idDatasources.map { it.findIds(projectDef) }
			return EntityIds(
				ids = idsBySource.filterNotNull().flatten().toSet(),
				complete = idsBySource.none { it == null },
			)
		}

		/**
		 * Resolving these creates the project's Koin scope when it is missing, so only call
		 * this while that scope is open and hold on to the result.
		 */
		fun getIdSources(projectScope: ProjectDefScope): Set<IdDatasource> {
			return EntityType.entries
				.map { entityType ->
					when (entityType) {
						EntityType.Scene -> projectScope.get<SceneIdDatasource>()
						EntityType.Note -> projectScope.get<NotesIdDatasource>()
						EntityType.TimelineEvent -> projectScope.get<TimeLineEventIdDatasource>()
						EntityType.EncyclopediaEntry -> projectScope.get<EncyclopediaIdDatasource>()
						EntityType.SceneDraft -> projectScope.get<SceneDraftIdDatasource>()
						EntityType.Image -> projectScope.get<ImageIdDatasource>()
					}
				}.toSet()
		}
	}
}