package com.darkrockstudios.apps.hammer.common.data.sync.projectsync

import com.darkrockstudios.apps.hammer.base.GroupId
import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.base.http.EntityType
import com.darkrockstudios.apps.hammer.common.data.projectbackup.RestoredBoards
import kotlinx.serialization.Serializable
import kotlin.time.Instant

@Serializable
data class RenamedProject(
	val projectId: ProjectId,
	val newName: String,
)

/** The last name, parent and description this client and the server agreed on for a group. */
@Serializable
data class GroupBaseline(
	val name: String,
	val parentId: GroupId? = null,
	val description: String? = null,
)

/** The last name and placement this client and the server agreed on for a project. */
@Serializable
data class ProjectBaseline(
	val name: String,
	val groupId: GroupId? = null,
)

/** The account sync file, `sync.json` in the projects directory. */
@Serializable
data class ProjectsSynchronizationData(
	val deletedProjects: Set<ProjectId> = emptySet(),
	val projectsToDelete: Set<ProjectId> = emptySet(),
	/** Renames queued by older versions; account sync migrates them into [projectBaselines] once. */
	val projectsToRename: Set<RenamedProject> = emptySet(),
	val groupBaselines: Map<GroupId, GroupBaseline> = emptyMap(),
	val projectBaselines: Map<ProjectId, ProjectBaseline> = emptyMap(),
	/**
	 * Projects whose sync was turned on here since the last completed account sync. One of them the
	 * server deleted meanwhile is re-minted instead of deleted, as the tombstone may predate the switch.
	 */
	val resumedProjects: Set<ProjectId> = emptySet(),
)

@Serializable
data class ProjectSynchronizationData(
	val currentSyncId: String? = null,
	val lastId: Int,
	val newIds: List<Int>,
	val lastSync: Instant,
	val dirty: List<EntityOriginalState>,
	val deletedIds: Set<Int>,
	// The hash the server last confirmed it holds, per entity: the locked conflict baseline. Set
	// only on a successful transfer (to the hash of exactly what was sent), never re-derived from
	// local state — so a field that mutates after a sync (e.g. `lastEdited`) can't taint it.
	val syncedHashes: Map<Int, String> = emptyMap(),
	/**
	 * The project-wide content hash as of the last successful sync, read by the pre-sync change
	 * probe to skip unchanged projects. Written only by FinalizeSyncOperation; cleared by any
	 * content mutation (see SyncJournal). Null/absent means "recompute via a normal sync".
	 */
	val cachedProjectHash: String? = null,
	/**
	 * [ProjectContentHasher.hashBags] over the same entities, from the bags held here after the sync. Set
	 * and cleared together with [cachedProjectHash]. A journal with that hash but not this one was written
	 * by a version that didn't know about bags, so its project isn't probed.
	 */
	val cachedBagHash: String? = null,
	/** [ProjectContentHasher.ALGO_VERSION] under which [cachedProjectHash] was computed. */
	val hashAlgoVersion: Int = 0,
	/**
	 * Set when the project was restored from a backup. The journal came with the backup, so it
	 * describes the server as it was then, and an entity it lists as clean would silently take the
	 * server's newer copy. The next full sync marks every local entity dirty against its best known
	 * baseline instead, so each one is conflict-checked against the server. A re-marked project
	 * folder is flagged for the same reason, as is a finalize until it has checked the marks it cleared.
	 * The flag is cleared when that full sync completes.
	 */
	val verifyAllEntities: Boolean = false,
	/**
	 * The re-ID under way, or those the next open or sync has to finish: one that was interrupted, or the
	 * ones Migration6_7 asks for. See [EntityReIdService].
	 */
	val pendingReIds: List<PendingReId> = emptyList(),
	/**
	 * When a property bag last changed here, while the server may not have the change. Bag changes don't
	 * mark their entity dirty: that would upload its text against an old baseline.
	 */
	val bagChangedAt: Instant? = null,
	/**
	 * Set when a backup was restored, so that its board layout wins over the server's. Unlike
	 * [verifyAllEntities], nothing else sets it, and a sync that doesn't finish keeps it.
	 */
	val restoredBoards: RestoredBoards? = null,
) {
	/** Keeps the pre-sync change probe from skipping the project. */
	fun withoutCachedHashes() = copy(cachedProjectHash = null, cachedBagHash = null)
}

/** The entity of [type] moving from [oldId] to [newId]. */
@Serializable
data class PendingReId(
	val type: EntityType,
	val oldId: Int,
	val newId: Int,
)

@Serializable
data class EntityOriginalState(
	val id: Int,
	// Null when the server has never confirmed a hash for this entity (brand-new, or first edit
	// after upgrading to synced-hash tracking). A null baseline tells the server to skip the
	// conflict check and accept the upload (the entity self-heals its baseline on that sync).
	val originalHash: String? = null,
)