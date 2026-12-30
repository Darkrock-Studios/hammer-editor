package com.darkrockstudios.apps.hammer.base.http

import com.darkrockstudios.apps.hammer.base.http.synchronizer.EntityHasher
import com.darkrockstudios.apps.hammer.base.props.PropertyBag
import com.darkrockstudios.apps.hammer.base.timeline.StoryDate
import com.darkrockstudios.apps.hammer.base.timeline.TimelineKind
import korlibs.crypto.encoding.Base64
import kotlinx.serialization.Polymorphic
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.Instant

@Serializable
@Polymorphic
sealed interface ApiProjectEntity {
	val type: Type
	val id: Int

	/**
	 * Canonical hash for this entity. Implementations live in the same file as the
	 * field declarations so that adding a field forces the author to update the
	 * hash impl right below it. Defended structurally by [EntityHashSensitivityTest]
	 * which fails if any serialized field is silently absent from the digest.
	 */
	fun hash(): String

	@Serializable
	data class SceneEntity(
		override val type: Type = Type.SCENE,
		override val id: Int,
		val sceneType: ApiSceneType,
		val order: Int,
		val name: String,
		val path: List<Int>,
		val content: String = "",
		val outline: String = "",
		val notes: String = "",
		val archived: Boolean = false,
		val confirmedReferences: Set<Int> = emptySet(),
		val dismissedReferences: Set<Int> = emptySet(),
		val tags: Set<String> = emptySet(),
		val created: Instant? = null,
		val lastEdited: Instant? = null,
	) : ApiProjectEntity {
		override fun hash(): String = EntityHasher.hashScene(
			id = id,
			order = order,
			path = path,
			name = name,
			type = sceneType,
			content = content,
			outline = outline,
			notes = notes,
			archived = archived,
			confirmedReferences = confirmedReferences,
			dismissedReferences = dismissedReferences,
			tags = tags,
			created = created,
			lastEdited = lastEdited,
		)
	}

	@Serializable
	data class NoteEntity(
		override val type: Type = Type.NOTE,
		override val id: Int,
		val content: String,
		val created: Instant,
		val tags: Set<String> = emptySet(),
		/**
		 * Null means the sender doesn't know about bags, so nothing may be deleted because of it.
		 * Left out of [hash]: PropertyBagHasher covers it.
		 */
		val props: PropertyBag? = null,
	) : ApiProjectEntity {
		override fun hash(): String = EntityHasher.hashNote(
			id = id,
			created = created,
			content = content,
			tags = tags,
		)
	}

	@Serializable
	data class TimelineEventEntity(
		override val type: Type = Type.TIMELINE_EVENT,
		override val id: Int,
		val order: Int,
		/** Free-text "when" shown in manual mode. */
		@SerialName("date")
		val label: String?,
		val content: String,
		val tags: Set<String> = emptySet(),
		val kind: TimelineKind = TimelineKind.EVENT,
		/** The placed scene or entry; null for [TimelineKind.EVENT]. */
		val subject: Int? = null,
		val references: Set<Int> = emptySet(),
		val lane: String? = null,
		val milestone: Boolean = false,
		val start: StoryDate? = null,
		val end: StoryDate? = null,
		val title: String? = null,
		/** The subject's title when last seen, kept so a placement outliving its subject has a name. */
		val cachedTitle: String? = null,
		/** Id of the timeline holding this event; null means main, which is never spelled out. */
		val timeline: String? = null,
	) : ApiProjectEntity {
		override fun hash(): String = EntityHasher.hashTimelineEvent(
			id = id,
			order = order,
			content = content,
			label = label,
			tags = tags,
			kind = kind,
			subject = subject,
			references = references,
			lane = lane,
			milestone = milestone,
			start = start,
			end = end,
			title = title,
			cachedTitle = cachedTitle,
			timeline = timeline,
		)
	}

	@Serializable
	data class EncyclopediaEntryEntity(
		override val type: Type = Type.ENCYCLOPEDIA_ENTRY,
		override val id: Int,
		val name: String,
		val entryType: String,
		val text: String,
		val tags: Set<String>,
		val aliases: List<String> = emptyList(),
		val excludeFromDictionary: Boolean = false,
		/** Image entity ids in display order; the first is the primary image. */
		val images: List<Int> = emptyList(),
	) : ApiProjectEntity {
		override fun hash(): String = EntityHasher.hashEncyclopediaEntry(
			id = id,
			name = name,
			entryType = entryType,
			text = text,
			tags = tags,
			aliases = aliases,
			excludeFromDictionary = excludeFromDictionary,
			images = images,
		)
	}

	@Serializable
	data class SceneDraftEntity(
		override val type: Type = Type.SCENE_DRAFT,
		override val id: Int,
		val sceneId: Int,
		val created: Instant,
		val name: String,
		val content: String
	) : ApiProjectEntity {
		override fun hash(): String = EntityHasher.hashSceneDraft(
			id = id,
			sceneId = sceneId,
			created = created,
			name = name,
			content = content,
		)
	}

	@Serializable
	data class ImageEntity(
		override val type: Type = Type.IMAGE,
		override val id: Int,
		val name: String,
		val fileExtension: String,
		/** URL-safe base64 of the raw image bytes. */
		val base64: String,
	) : ApiProjectEntity {
		// Decoding and hashing the whole image is costly and sync asks more than once. A delegated
		// property is not serialized and is not part of data class equality.
		private val cachedHash by lazy {
			EntityHasher.hashImage(
				id = id,
				name = name,
				fileExtension = fileExtension,
				bytes = Base64.decode(base64, url = true),
			)
		}

		override fun hash(): String = cachedHash
	}

	enum class Type(val id: Int) {
		SCENE(0),
		NOTE(1),
		TIMELINE_EVENT(2),
		ENCYCLOPEDIA_ENTRY(3),
		SCENE_DRAFT(4),
		IMAGE(5);

		fun toStringId() = when (this) {
			SCENE -> "scene"
			NOTE -> "note"
			TIMELINE_EVENT -> "timeline_event"
			ENCYCLOPEDIA_ENTRY -> "encyclopedia_entry"
			SCENE_DRAFT -> "scene_draft"
			IMAGE -> "image"
		}

		companion object {
			fun fromString(string: String?): Type? {
				return when (string?.trim()?.lowercase()) {
					"scene" -> SCENE
					"note" -> NOTE
					"timeline_event" -> TIMELINE_EVENT
					"encyclopedia_entry" -> ENCYCLOPEDIA_ENTRY
					"scene_draft" -> SCENE_DRAFT
					"image" -> IMAGE
					else -> null
				}
			}

			fun fromInt(id: Int?): Type? {
				return entries.find { it.id == id }
			}
		}
	}
}