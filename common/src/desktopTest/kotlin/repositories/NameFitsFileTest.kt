package repositories

import com.darkrockstudios.apps.hammer.base.validate.FilenameEncoding
import com.darkrockstudios.apps.hammer.base.validate.ProjectNameValidator
import com.darkrockstudios.apps.hammer.common.data.ClientResult
import com.darkrockstudios.apps.hammer.common.data.drafts.DraftDef
import com.darkrockstudios.apps.hammer.common.data.drafts.SceneDraftsDatasource
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaDatasource
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaRepository
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EntryError
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneDatasource
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import org.junit.jupiter.api.Test
import repositories.projectsrepository.ProjectsRepositoryBaseTest
import kotlin.test.assertEquals
import kotlin.time.Instant

/** Every name the editor accepts as typed must fit the file it is stored in, at its widest. */
class NameFitsFileTest : ProjectsRepositoryBaseTest() {

	@Test
	fun `every project name the editor accepts fits a directory`() {
		val repo = projectsRepository()

		val unfit = WORST_CASE_NAMES.filter { name ->
			val created = repo.createProject(name, seedDefaultLanguage = false)
			created is ClientResult.Success && utf8Bytes(created.data.path.toOkioPath().name) > MAX_FILENAME_BYTES
		}

		assertEquals(emptyList(), unfit.map(::describe))
	}

	@Test
	fun `every project group name the editor accepts fits a directory`() {
		val repo = projectsRepository()

		val unfit = WORST_CASE_NAMES.filter { name ->
			val created = repo.createGroup(name, parent = null)
			created is ClientResult.Success && utf8Bytes(created.data.path.toOkioPath().name) > MAX_FILENAME_BYTES
		}

		assertEquals(emptyList(), unfit.map(::describe))
	}

	@Test
	fun `every scene or scene group name the editor accepts fits a file at the widest order and id`() {
		val unfit = WORST_CASE_NAMES.filter { name ->
			ProjectsRepository.validateFileName(name, usedAsRawFilename = false).isSuccess &&
				!SceneDatasource.canWriteSceneName(name, id = Int.MAX_VALUE, order = Int.MAX_VALUE, orderDigits = 10)
		}

		assertEquals(emptyList(), unfit.map(::describe))
	}

	@Test
	fun `every draft name the editor accepts fits a file at the widest ids and timestamp`() {
		val unfit = WORST_CASE_NAMES.filter { name ->
			val widest = DraftDef(
				id = Int.MAX_VALUE,
				sceneId = Int.MAX_VALUE,
				draftTimestamp = Instant.DISTANT_FUTURE,
				draftName = name.trim(),
			)
			SceneDraftsDatasource.validDraftName(name) && !SceneDraftsDatasource.canWriteDraftName(widest)
		}

		assertEquals(emptyList(), unfit.map(::describe))
	}

	@Test
	fun `every entry name the editor accepts fits a file at the widest id and every type`() {
		val unfit = (WORST_CASE_NAMES + WORST_CASE_ENTRY_NAMES).filter { name ->
			EncyclopediaRepository.validateEntryName(name) == EntryError.NONE &&
				EntryType.entries.any { type ->
					EncyclopediaDatasource.entryNameWriteProblem(Int.MAX_VALUE, type, name) != EntryError.NONE
				}
		}

		assertEquals(emptyList(), unfit.map(::describe))
	}

	@Test
	fun `a sanitized name fits a scene file and passes the scene name rules`() {
		val raw = listOf("名".repeat(300), "?".repeat(300), "名#".repeat(150), "a" + "名".repeat(66) + ". b")

		val unfit = raw.map { ProjectsRepository.sanitizeFileName(it) }.filter { name ->
			ProjectsRepository.validateFileName(name, usedAsRawFilename = false).isFailure ||
				!SceneDatasource.canWriteSceneName(name, id = Int.MAX_VALUE, order = Int.MAX_VALUE, orderDigits = 10)
		}

		assertEquals(emptyList(), unfit.map(::describe))
	}

	private fun utf8Bytes(text: String): Int = text.encodeToByteArray().size

	private fun describe(name: String): String =
		"${name.length} chars, ${utf8Bytes(FilenameEncoding.encode(name))} encoded bytes"

	private companion object {
		const val MAX_FILENAME_BYTES = 255
		const val MAX_LENGTH = ProjectNameValidator.MAX_LENGTH

		// Three UTF-8 bytes a char: fullwidth-encoded punctuation and CJK letters. A supplementary
		// letter is four bytes for two chars.
		val WORST_CASE_NAMES = listOf(
			"?".repeat(MAX_LENGTH),
			"\"".repeat(MAX_LENGTH),
			"名".repeat(MAX_LENGTH),
			"𝒜".repeat(MAX_LENGTH / 2),
			"a" + "?|*".repeat(42) + "b",
			"名".repeat(66) + "ab",
			"名".repeat(66) + "abc",
			"?".repeat(66) + "ab",
			"?".repeat(66) + "abc",
			"𝒜".repeat(50),
			"𝒜".repeat(51),
			"名".repeat(77),
			"名".repeat(85),
			"名".repeat(86),
		)

		val WORST_CASE_ENTRY_NAMES = listOf(
			"?".repeat(EncyclopediaRepository.MAX_NAME_SIZE),
			"名".repeat(EncyclopediaRepository.MAX_NAME_SIZE),
			"𝒜".repeat(EncyclopediaRepository.MAX_NAME_SIZE / 2),
		)
	}
}
