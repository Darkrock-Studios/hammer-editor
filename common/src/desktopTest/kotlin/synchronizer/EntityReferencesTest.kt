package synchronizer

import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ApiSceneType
import com.darkrockstudios.apps.hammer.base.timeline.TimelineKind
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.referencedIds
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class EntityReferencesTest {

	private val created = Instant.fromEpochSeconds(0)

	@Test
	fun `A scene refers to its folders, entries and images`() {
		val scene = ApiProjectEntity.SceneEntity(
			id = 1,
			sceneType = ApiSceneType.Scene,
			order = 0,
			name = "Scene",
			path = listOf(2, 3),
			content = image(6),
			confirmedReferences = setOf(4),
			dismissedReferences = setOf(5),
		)

		assertEquals(setOf(2, 3, 4, 5, 6), scene.referencedIds())
	}

	@Test
	fun `A draft refers to its scene and images`() {
		val draft = ApiProjectEntity.SceneDraftEntity(
			id = 1,
			sceneId = 2,
			created = created,
			name = "Draft",
			content = image(3),
		)

		assertEquals(setOf(2, 3), draft.referencedIds())
	}

	@Test
	fun `A note refers to its images`() {
		val note = ApiProjectEntity.NoteEntity(id = 1, content = image(2) + image(3), created = created)

		assertEquals(setOf(2, 3), note.referencedIds())
	}

	@Test
	fun `A timeline event refers to its subject, references and images`() {
		val event = ApiProjectEntity.TimelineEventEntity(
			id = 1,
			order = 0,
			label = null,
			content = image(5),
			kind = TimelineKind.SCENE,
			subject = 2,
			references = setOf(3, 4),
		)

		assertEquals(setOf(2, 3, 4, 5), event.referencedIds())
	}

	@Test
	fun `An entry refers to its listed images and those in its text`() {
		val entry = ApiProjectEntity.EncyclopediaEntryEntity(
			id = 1,
			name = "Entry",
			entryType = "person",
			text = image(3),
			tags = emptySet(),
			images = listOf(2),
		)

		assertEquals(setOf(2, 3), entry.referencedIds())
	}

	@Test
	fun `An image refers to nothing`() {
		val image = ApiProjectEntity.ImageEntity(id = 1, name = "Map", fileExtension = "png", base64 = "")

		assertEquals(emptySet(), image.referencedIds())
	}

	private fun image(id: Int) = "![image](hammer://image/$id)\n"
}
