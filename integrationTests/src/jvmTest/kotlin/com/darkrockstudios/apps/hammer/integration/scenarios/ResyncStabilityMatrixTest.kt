package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ApiSceneType
import com.darkrockstudios.apps.hammer.base.props.PropertyEntry
import com.darkrockstudios.apps.hammer.base.timeline.StoryDate
import com.darkrockstudios.apps.hammer.base.timeline.TimelineKind
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import com.darkrockstudios.apps.hammer.integration.TestImages
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * The invariant that the null-timestamp re-download bug violated: once a client has synced a set of
 * server-originated entities, syncing again with nothing changed must be **silent** — no entity body
 * pulled, nothing pushed back. A `200 download` or an `upload` on the second pass means the client's
 * stored copy hashes differently from the server's, so the entity ping-pongs forever.
 *
 * This sweeps every entity type across the field combinations most likely to round-trip lossily —
 * null/empty optional fields, populated optional fields, images, archive state — because those are
 * exactly the corners where a hashed field silently diverges. Watches the wire (via [tapWire]) so
 * the assertion is about real traffic, not what the client claims it did.
 */
class ResyncStabilityMatrixTest : RoundTripTestBase() {

	@ParameterizedTest(name = "{0}")
	@MethodSource("cases")
	@Timeout(value = 120)
	fun `re-syncing unchanged server entities is silent`(case: Case) = runBlocking {
		val project = "resync matrix ${case.label}"
		val client = newClient(project)

		// First sync registers the project on the server.
		assertTrue(client.sync(), "registration sync should succeed")
		val pid = serverNumericProjectIdFor(project)
		assertNotNull(pid, "server should have created the project")

		// Seed the case's entities as if another device had uploaded them.
		case.entities.forEach { seedServerEntity(pid, it) }
		val maxId = case.entities.maxOf { it.id }
		database().execute("UPDATE project SET last_id = $maxId WHERE id = $pid;")

		val wire = tapWire()

		// First real sync pulls everything down (and may heal impoverished server copies).
		assertTrue(client.syncNoConflict(), "download sync should succeed")
		assertEquals(
			case.entities.map { it.id }.toSet(),
			wire.entitiesPulled().toSet(),
			"first sync should have downloaded every seeded entity",
		)

		wire.reset()

		// Second sync must be completely silent: nothing changed, so nothing should move.
		assertTrue(client.syncNoConflict(), "second sync should succeed")
		assertEquals(emptyList(), wire.entitiesPulled(), "resync re-downloaded an unchanged entity")
		assertEquals(emptyList(), wire.entitiesUploaded(), "resync re-uploaded an unchanged entity")
	}

	data class Case(val label: String, val entities: List<ApiProjectEntity>) {
		override fun toString() = label
	}

	companion object {
		private val instant = Instant.fromEpochSeconds(1_700_000_000)

		private fun scene(
			id: Int,
			path: List<Int> = listOf(0),
			content: String = "body $id",
			sceneType: ApiSceneType = ApiSceneType.Scene,
			archived: Boolean = false,
			outline: String = "",
			notes: String = "",
			tags: Set<String> = emptySet(),
			confirmed: Set<Int> = emptySet(),
			dismissed: Set<Int> = emptySet(),
			created: Instant? = null,
			lastEdited: Instant? = null,
		) = ApiProjectEntity.SceneEntity(
			id = id,
			sceneType = sceneType,
			order = id - 1,
			name = "scene $id",
			path = path,
			content = content,
			outline = outline,
			notes = notes,
			archived = archived,
			confirmedReferences = confirmed,
			dismissedReferences = dismissed,
			tags = tags,
			created = created,
			lastEdited = lastEdited,
		)

		private fun one(label: String, entity: ApiProjectEntity) = Case(label, listOf(entity))

		@JvmStatic
		fun cases(): List<Arguments> = listOf(
			one("scene, null timestamps", scene(id = 1)),
			one("scene, populated timestamps", scene(id = 1, created = instant, lastEdited = instant)),
			one(
				"scene, optional text fields populated",
				scene(id = 1, outline = "an outline", notes = "some notes", tags = setOf("a", "b")),
			),
			one("scene, empty content", scene(id = 1, content = "")),
			one("scene group", scene(id = 1, sceneType = ApiSceneType.Group, content = "")),
			one("archived scene", scene(id = 1, path = emptyList(), archived = true)),
			one("note, no tags", ApiProjectEntity.NoteEntity(id = 1, content = "note body", created = instant)),
			one(
				"note, with tags",
				ApiProjectEntity.NoteEntity(id = 1, content = "note body", created = instant, tags = setOf("x", "y")),
			),
			one(
				"note, with a property bag",
				ApiProjectEntity.NoteEntity(
					id = 1, content = "note body", created = instant,
					props = mapOf(
						"board" to mapOf(
							"color" to PropertyEntry("teal", at = 1),
							"place:0a1b2c3d" to PropertyEntry(null, at = 2),
						),
						"some-plugin" to mapOf("a key" to PropertyEntry("line one\nline \"two\"", at = 3)),
					),
				),
			),
			one(
				"timeline event, null date",
				ApiProjectEntity.TimelineEventEntity(id = 1, order = 0, label = null, content = "event"),
			),
			one(
				"timeline event, with date and tags",
				ApiProjectEntity.TimelineEventEntity(
					id = 1, order = 0, label = "1920", content = "event", tags = setOf("war"),
				),
			),
			one(
				"timeline event, dated milestone with references",
				ApiProjectEntity.TimelineEventEntity(
					id = 1, order = 0, label = "  Late autumn  ", content = "event", tags = setOf("war"),
					title = " The storm ", references = setOf(12, 31), lane = "The  Keep", milestone = true,
					start = StoryDate(mapOf("year" to -97L, "day" to 210L)),
					end = StoryDate(mapOf("year" to -97L, "day" to 212L, "hour" to 6L)),
				),
			),
			Case(
				"timeline scene placement with cachedTitle",
				listOf(
					scene(id = 1),
					ApiProjectEntity.TimelineEventEntity(
						id = 2, order = 0, label = null, content = "", kind = TimelineKind.SCENE, subject = 1,
						lane = "Alice", cachedTitle = "Landfall",
						start = StoryDate(mapOf("year" to 97L, "day" to 214L, "hour" to 6L, "minute" to 30L)),
					),
				),
			),
			one(
				"encyclopedia entry, minimal",
				ApiProjectEntity.EncyclopediaEntryEntity(
					id = 1, name = "Hero", entryType = "person", text = "brave", tags = emptySet(),
					aliases = emptyList(),
				),
			),
			one(
				"encyclopedia entry, tags and aliases",
				ApiProjectEntity.EncyclopediaEntryEntity(
					id = 1, name = "Hero", entryType = "person", text = "brave",
					tags = setOf("legend"), aliases = listOf("The Brave", "Champion"),
				),
			),
			Case(
				"encyclopedia entry with images, not in id order",
				listOf(
					TestImages.entity(id = 1, name = "Portrait", fileExtension = "png", bytes = TestImages.png(1)),
					TestImages.entity(id = 2, name = "Sketch", fileExtension = "jpg", bytes = TestImages.jpeg(2)),
					ApiProjectEntity.EncyclopediaEntryEntity(
						id = 3, name = "Hero", entryType = "person", text = "brave", tags = emptySet(),
						images = listOf(2, 1),
					),
				),
			),
			one(
				"encyclopedia entry listing an image the server does not have",
				ApiProjectEntity.EncyclopediaEntryEntity(
					id = 1, name = "Hero", entryType = "person", text = "brave", tags = emptySet(),
					images = listOf(40),
				),
			),
			one("image, png", TestImages.entity(id = 1, name = "Map", fileExtension = "png", bytes = TestImages.png())),
			one(
				"image, name with dots and encoded characters",
				TestImages.entity(id = 1, name = "map.v2: what?", fileExtension = "jpeg", bytes = TestImages.jpeg()),
			),
			one("image, svg", TestImages.entity(id = 1, name = "Vector", fileExtension = "svg", bytes = TestImages.svg())),
			Case(
				"scene draft references its scene",
				listOf(
					scene(id = 1, content = "draft target"),
					ApiProjectEntity.SceneDraftEntity(
						id = 2, sceneId = 1, created = instant, name = "Draft One", content = "draft body",
					),
				),
			),
		).map { Arguments.of(it) }
	}
}
