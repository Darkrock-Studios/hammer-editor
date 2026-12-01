package com.darkrockstudios.apps.hammer.common.data.sync.projectsync

import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.common.data.references.ImageReferenceSyntax

/** The ids of the entities this one refers to: what a re-ID of any of them rewrites here. */
fun ApiProjectEntity.referencedIds(): Set<Int> = when (this) {
	is ApiProjectEntity.SceneEntity ->
		path.toSet() + confirmedReferences + dismissedReferences + ImageReferenceSyntax.findIds(content)

	is ApiProjectEntity.SceneDraftEntity -> ImageReferenceSyntax.findIds(content) + sceneId
	is ApiProjectEntity.NoteEntity -> ImageReferenceSyntax.findIds(content)
	is ApiProjectEntity.TimelineEventEntity ->
		references + setOfNotNull(subject) + ImageReferenceSyntax.findIds(content)

	is ApiProjectEntity.EncyclopediaEntryEntity -> images.toSet() + ImageReferenceSyntax.findIds(text)
	is ApiProjectEntity.ImageEntity -> emptySet()
}
