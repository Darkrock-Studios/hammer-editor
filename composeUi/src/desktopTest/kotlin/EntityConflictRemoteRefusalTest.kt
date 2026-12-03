import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import com.arkivanov.decompose.value.MutableValue
import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ApiSceneType
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData
import com.darkrockstudios.apps.hammer.common.components.projectsync.ProjectSynchronization
import com.darkrockstudios.apps.hammer.common.compose.WindowSizeClass
import com.darkrockstudios.apps.hammer.common.data.toMsg
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import com.darkrockstudios.apps.hammer.common.preview.KoinApplicationPreview
import com.darkrockstudios.apps.hammer.common.projectsync.EncyclopediaEntryConflict
import com.darkrockstudios.apps.hammer.common.projectsync.ImageConflict
import com.darkrockstudios.apps.hammer.common.projectsync.NoteConflict
import com.darkrockstudios.apps.hammer.common.projectsync.SceneConflict
import com.darkrockstudios.apps.hammer.common.projectsync.SceneDraftConflict
import com.darkrockstudios.apps.hammer.common.util.StrRes
import com.darkrockstudios.apps.hammer.common.util.StrResImpl
import com.darkrockstudios.apps.hammer.encyclopedia_create_entry_toast_invalid_name
import com.darkrockstudios.apps.hammer.notes_create_toast_too_long
import com.darkrockstudios.apps.hammer.scene_draft_invalid_name
import com.darkrockstudios.apps.hammer.sync_conflict_image_name_invalid
import com.darkrockstudios.apps.hammer.sync_conflict_scene_name_unwritable
import org.junit.Rule
import org.junit.Test
import org.koin.dsl.module
import kotlin.test.assertEquals
import kotlin.time.Instant

class EntityConflictRemoteRefusalTest : BaseTest() {

	@get:Rule
	val compose = createComposeRule()

	private val created = Instant.parse("2026-07-01T12:00:00Z")

	private val scene = ApiProjectEntity.SceneEntity(
		id = 3,
		sceneType = ApiSceneType.Scene,
		order = 0,
		name = "Down the Rabbit-Hole",
		path = listOf(0),
		content = "Alice was beginning to get very tired.",
	)

	private val note = ApiProjectEntity.NoteEntity(id = 7, content = "Remember the watch.", created = created)

	private val entry = ApiProjectEntity.EncyclopediaEntryEntity(
		id = 9,
		name = "White Rabbit",
		entryType = "person",
		text = "Always late.",
		tags = emptySet(),
	)

	private val draft = ApiProjectEntity.SceneDraftEntity(
		id = 11,
		sceneId = 3,
		created = created,
		name = "First pass",
		content = "Alice was tired.",
	)

	private val image = ApiProjectEntity.ImageEntity(
		id = 13,
		name = "Map",
		fileExtension = "png",
		base64 = "not base64!",
	)

	@Test
	fun `A refused remote scene says why on the remote side`() {
		val component = RecordingSync(
			ProjectSynchronization.EntityMergeError.SceneMergeError(
				nameError = Res.string.sync_conflict_scene_name_unwritable.toMsg()
			)
		)
		show {
			SceneConflict(
				ProjectSynchronization.EntityConflict.SceneConflict(scene.copy(name = "Down/the Rabbit-Hole"), scene),
				component,
				compact,
			)
		}

		compose.onNodeWithText("Use this version").performClick()

		assertShown("This scene name cannot be saved as a file")
	}

	@Test
	fun `A refused remote note says why on the remote side`() {
		val component = RecordingSync(
			ProjectSynchronization.EntityMergeError.NoteMergeError(
				noteError = Res.string.notes_create_toast_too_long.toMsg()
			)
		)
		show {
			NoteConflict(
				ProjectSynchronization.EntityConflict.NoteConflict(note.copy(content = "A very long note."), note),
				component,
				compact,
			)
		}

		compose.onNodeWithText("Use this version").performClick()

		assertShown("Note was too long")
	}

	@Test
	fun `A refused remote encyclopedia entry says why on the remote side`() {
		val component = RecordingSync(
			ProjectSynchronization.EntityMergeError.EncyclopediaEntryMergeError(
				nameError = Res.string.encyclopedia_create_entry_toast_invalid_name.toMsg()
			)
		)
		show {
			EncyclopediaEntryConflict(
				ProjectSynchronization.EntityConflict.EncyclopediaEntryConflict(entry.copy(name = "White/Rabbit"), entry),
				component,
				compact,
			)
		}

		compose.onNodeWithText("Use this version").performClick()

		assertShown("The entry name contains invalid characters")
	}

	@Test
	fun `A refused remote scene draft says why on the remote side`() {
		val component = RecordingSync(
			ProjectSynchronization.EntityMergeError.SceneDraftMergeError(
				nameError = Res.string.scene_draft_invalid_name.toMsg()
			)
		)
		show {
			SceneDraftConflict(
				ProjectSynchronization.EntityConflict.SceneDraftConflict(draft.copy(name = "First/pass"), draft),
				component,
				compact,
			)
		}

		compose.onNodeWithText("Use this version").performClick()

		assertShown("Invalid name")
	}

	@Test
	fun `A refused remote image says why on the remote side`() {
		val component = RecordingSync(
			ProjectSynchronization.EntityMergeError.ImageMergeError(
				nameError = Res.string.sync_conflict_image_name_invalid.toMsg()
			)
		)
		show {
			ImageConflict(
				ProjectSynchronization.EntityConflict.ImageConflict(
					serverImage = image.copy(name = "Map~"),
					clientImage = image,
					clientImagePath = HPath(path = "/project/images/13.png", name = "13.png", isAbsolute = true),
				),
				component,
				compact,
			)
		}

		compose.onNodeWithText("Use this version").performClick()

		assertShown("Image names cannot be blank")
	}

	@Test
	fun `An accepted remote copy is resolved with the server entity`() {
		val component = RecordingSync()
		val server = note.copy(content = "The server's words.")
		show {
			NoteConflict(ProjectSynchronization.EntityConflict.NoteConflict(server, note), component, compact)
		}

		compose.onNodeWithText("Use this version").performClick()

		assertEquals(listOf<ApiProjectEntity>(server), component.resolved)
	}

	private val compact = WindowSizeClass.calculateFromSize(widthPx = 420, heightPx = 900, density = Density(1f))

	// The compact layout opens on the Remote tab, whose pane holds the only Use this version action.
	private fun show(content: @Composable () -> Unit) {
		compose.setContent {
			// The preview StrRes resolves every message to an empty string.
			KoinApplicationPreview(application = { modules(module { single<StrRes> { StrResImpl() } }) }) {
				content()
			}
		}
	}

	// Messages resolve through suspending string lookups that the compose idling check does not wait for.
	private fun assertShown(text: String) {
		compose.waitUntil(timeoutMillis = 5_000) {
			compose.onAllNodesWithText(text, substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty()
		}
	}

	private class RecordingSync(
		private val error: ProjectSynchronization.EntityMergeError? = null,
	) : ProjectSynchronization {
		val resolved = mutableListOf<ApiProjectEntity>()

		override val state = MutableValue(ProjectSynchronization.State())
		override fun syncProject(onComplete: (Boolean) -> Unit) {}
		override fun resolveConflict(resolvedEntity: ApiProjectEntity): ProjectSynchronization.EntityMergeError? {
			if (error == null) resolved += resolvedEntity
			return error
		}

		override fun resolveProjectDataConflict(resolved: ProjectData) {}
		override fun endSync() {}
		override fun cancelSync() {}
		override fun showLog(show: Boolean) {}
		override fun onUnauthorized() {}
		override fun resolveEntryRef(id: Int) = null
	}
}
