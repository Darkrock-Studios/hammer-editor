package com.darkrockstudios.apps.hammer.base.http.synchronizer

import com.darkrockstudios.apps.hammer.base.board.BoardDef
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectTheme
import com.darkrockstudios.apps.hammer.base.http.projectdata.WordCountGoal
import com.darkrockstudios.apps.hammer.base.timeline.CalendarDef
import com.darkrockstudios.apps.hammer.base.timeline.CalendarPreset
import com.darkrockstudios.apps.hammer.base.timeline.TimelineDef
import com.darkrockstudios.apps.hammer.base.timeline.TimelineMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class ProjectDataHasherTest {

	private val fullyPopulated = ProjectData(
		authorName = "Pat",
		theme = ProjectTheme(primary = "#FF112233", secondary = "#FFAABBCC"),
		wordCountGoal = WordCountGoal(WordCountGoal.Cadence.WEEK, 3000),
		tags = setOf("fantasy", "draft"),
		language = "en-US",
		encyclopediaDictionary = false,
		dictionaryWords = setOf("Kvothe", "Denna"),
	)

	private val timeline = TimelineDef(
		id = TimelineDef.MAIN_ID,
		name = "Main",
		mode = TimelineMode.DATED,
		calendar = CalendarDef(preset = CalendarPreset.STORY, epochName = "Landing", coarsestUnit = "hour"),
		laneOrder = listOf("Keep", "Alice"),
	)

	// Golden values captured before the tags field existed. Tag-less data must hash to these
	// exact literals forever: stored lastSyncedHash baselines and server-side row hashes were
	// computed by the old algorithm, and a drift here makes every synced project look edited.
	@Test
	fun `golden pin - default data hash never changes`() {
		assertEquals("pNjs6dfA3-OAO7-OtvCFPw", ProjectDataHasher.hash(ProjectData()))
	}

	@Test
	fun `golden pin - populated tag-less data hash never changes`() {
		val data = ProjectData(
			authorName = "Pat",
			theme = ProjectTheme(primary = "#FF112233", secondary = "#FFAABBCC"),
			wordCountGoal = WordCountGoal(WordCountGoal.Cadence.DAY, 500),
		)
		assertEquals("WEYYxe1FU1Tf_4kU69k4uw", ProjectDataHasher.hash(data))
	}

	// Captured before coverImageId existed: cover-less data must keep this hash.
	@Test
	fun `golden pin - fully populated cover-less data hash never changes`() {
		assertEquals("nbYnmMgYj3EBpu07uPuYzw", ProjectDataHasher.hash(fullyPopulated))
	}

	@Test
	fun `golden pin - data with a cover`() {
		assertEquals("oH3kRhN7S92hSeTfQbJ82Q", ProjectDataHasher.hash(fullyPopulated.copy(coverImageId = 7)))
	}

	@Test
	fun `cover affects hash`() {
		val without = ProjectData(authorName = "Pat")
		val with = without.copy(coverImageId = 3)
		assertNotEquals(ProjectDataHasher.hash(without), ProjectDataHasher.hash(with))
		assertNotEquals(ProjectDataHasher.hash(with), ProjectDataHasher.hash(without.copy(coverImageId = 4)))
	}

	@Test
	fun `cover block does not collide with other optional blocks`() {
		val cover = ProjectDataHasher.hash(ProjectData(coverImageId = 0))
		assertNotEquals(ProjectDataHasher.hash(ProjectData()), cover)
		assertNotEquals(ProjectDataHasher.hash(ProjectData(encyclopediaDictionary = false)), cover)
		assertNotEquals(ProjectDataHasher.hash(ProjectData(language = "")), cover)
	}

	@Test
	fun `golden pin - data with timelines`() {
		assertEquals(TIMELINES_PIN, ProjectDataHasher.hash(fullyPopulated.copy(coverImageId = 7, timelines = listOf(timeline))))
	}

	@Test
	fun `empty timelines keep the previous hash`() {
		assertEquals("oH3kRhN7S92hSeTfQbJ82Q", ProjectDataHasher.hash(fullyPopulated.copy(coverImageId = 7, timelines = emptyList())))
	}

	@Test
	fun `golden pin - data with timeline tombstones`() {
		val data = fullyPopulated.copy(
			coverImageId = 7,
			timelines = listOf(timeline),
			deletedTimelines = setOf("5be210d4", "a3f09c1e"),
		)
		assertEquals(TOMBSTONES_PIN, ProjectDataHasher.hash(data))
	}

	@Test
	fun `empty tombstones keep the previous hash`() {
		val data = fullyPopulated.copy(coverImageId = 7, timelines = listOf(timeline), deletedTimelines = emptySet())
		assertEquals(TIMELINES_PIN, ProjectDataHasher.hash(data))
	}

	@Test
	fun `tombstones affect hash and are order independent`() {
		val without = ProjectData(timelines = listOf(timeline))
		val with = without.copy(deletedTimelines = linkedSetOf("b", "a"))
		assertNotEquals(ProjectDataHasher.hash(without), ProjectDataHasher.hash(with))
		assertEquals(ProjectDataHasher.hash(with), ProjectDataHasher.hash(without.copy(deletedTimelines = linkedSetOf("a", "b"))))
	}

	@Test
	fun `tombstone boundaries do not bleed`() {
		assertNotEquals(
			ProjectDataHasher.hash(ProjectData(deletedTimelines = setOf("ab", "c"))),
			ProjectDataHasher.hash(ProjectData(deletedTimelines = setOf("a", "bc"))),
		)
		assertNotEquals(
			ProjectDataHasher.hash(ProjectData(dictionaryWords = setOf("a"))),
			ProjectDataHasher.hash(ProjectData(deletedTimelines = setOf("a"))),
		)
	}

	private val everythingButBoards = fullyPopulated.copy(
		coverImageId = 7,
		timelines = listOf(timeline),
		deletedTimelines = setOf("5be210d4", "a3f09c1e"),
	)
	private val board = BoardDef(id = "0a1b2c3d", name = "Plot", at = 1_700_000_000_000)

	@Test
	fun `empty boards keep the previous hash`() {
		assertEquals(TOMBSTONES_PIN, ProjectDataHasher.hash(everythingButBoards.copy(boards = emptyList())))
	}

	@Test
	fun `golden pin - data with boards`() {
		val boards = listOf(board, BoardDef(id = "1b2c3d4e", name = null, at = 5))
		assertEquals(BOARDS_PIN, ProjectDataHasher.hash(everythingButBoards.copy(boards = boards)))
	}

	@Test
	fun `each board field affects hash`() {
		fun hashOf(vararg boards: BoardDef) = ProjectDataHasher.hash(ProjectData(boards = boards.toList()))
		val hashes = listOf(
			hashOf(),
			hashOf(board),
			hashOf(board.copy(id = "other")),
			hashOf(board.copy(name = "Other")),
			hashOf(board.copy(name = null)),
			hashOf(board.copy(name = "")),
			hashOf(board.copy(at = board.at + 1)),
			hashOf(board.copy(at = board.at + (1L shl 32))),
			hashOf(BoardDef(id = "ab", name = "c", at = 1)),
			hashOf(BoardDef(id = "a", name = "bc", at = 1)),
			hashOf(board, board.copy(id = "other")),
		)

		assertEquals(hashes.size, hashes.toSet().size)
	}

	@Test
	fun `board order does not affect hash`() {
		val other = BoardDef(id = "1b2c3d4e", name = "Cast", at = 5)
		assertEquals(
			ProjectDataHasher.hash(ProjectData(boards = listOf(board, other))),
			ProjectDataHasher.hash(ProjectData(boards = listOf(other, board))),
		)
	}

	@Test
	fun `timelines affect hash`() {
		val without = ProjectData(authorName = "Pat")
		val with = without.copy(timelines = listOf(TimelineDef.DEFAULT))
		assertNotEquals(ProjectDataHasher.hash(without), ProjectDataHasher.hash(with))
	}

	@Test
	fun `each timeline field affects hash`() {
		val base = ProjectData(timelines = listOf(timeline))
		val variants = listOf(
			timeline.copy(id = "other"),
			timeline.copy(name = "Other"),
			timeline.copy(mode = TimelineMode.MANUAL),
			timeline.copy(calendar = null),
			timeline.copy(calendar = timeline.calendar!!.copy(preset = CalendarPreset.GREGORIAN)),
			timeline.copy(calendar = timeline.calendar!!.copy(epochName = null)),
			timeline.copy(calendar = timeline.calendar!!.copy(epochName = "")),
			timeline.copy(calendar = timeline.calendar!!.copy(coarsestUnit = null)),
			timeline.copy(calendar = timeline.calendar!!.copy(coarsestUnit = "")),
			timeline.copy(laneOrder = emptyList()),
			timeline.copy(laneOrder = listOf("Alice", "Keep")),
		).map { ProjectDataHasher.hash(ProjectData(timelines = listOf(it))) }

		variants.forEach { assertNotEquals(ProjectDataHasher.hash(base), it) }
		assertEquals(variants.size, variants.toSet().size)
	}

	@Test
	fun `timeline list order affects hash`() {
		val second = TimelineDef(id = "b1c2d3e4", name = "Second")
		assertNotEquals(
			ProjectDataHasher.hash(ProjectData(timelines = listOf(timeline, second))),
			ProjectDataHasher.hash(ProjectData(timelines = listOf(second, timeline))),
		)
	}

	@Test
	fun `timeline string boundaries do not bleed`() {
		fun hashOf(def: TimelineDef) = ProjectDataHasher.hash(ProjectData(timelines = listOf(def)))
		assertNotEquals(hashOf(TimelineDef(id = "ab", name = "c")), hashOf(TimelineDef(id = "a", name = "bc")))
		assertNotEquals(
			hashOf(TimelineDef(id = "a", name = "b", laneOrder = listOf("ab", "c"))),
			hashOf(TimelineDef(id = "a", name = "b", laneOrder = listOf("a", "bc"))),
		)
		assertNotEquals(
			hashOf(TimelineDef(id = "a", name = "b", calendar = CalendarDef(epochName = "x"))),
			hashOf(TimelineDef(id = "a", name = "b", calendar = CalendarDef(coarsestUnit = "x"))),
		)
	}

	@Test
	fun `timelines block does not collide with the cover block`() {
		val timelines = ProjectDataHasher.hash(ProjectData(timelines = listOf(TimelineDef(id = "", name = ""))))
		assertNotEquals(ProjectDataHasher.hash(ProjectData(coverImageId = 1)), timelines)
		assertNotEquals(ProjectDataHasher.hash(ProjectData(coverImageId = -5)), timelines)
		assertNotEquals(
			ProjectDataHasher.hash(ProjectData(coverImageId = 7)),
			ProjectDataHasher.hash(ProjectData(coverImageId = 7, timelines = listOf(TimelineDef(id = "", name = "")))),
		)
	}

	@Test
	fun `stable codes for hashed timeline enums`() {
		assertEquals(0, TimelineMode.MANUAL.code)
		assertEquals(1, TimelineMode.DATED.code)
		assertEquals(0, CalendarPreset.STORY.code)
		assertEquals(1, CalendarPreset.GREGORIAN.code)
	}

	@Test
	fun `tags affect hash`() {
		val untagged = ProjectData(authorName = "Pat")
		val tagged = untagged.copy(tags = setOf("fantasy"))
		assertNotEquals(ProjectDataHasher.hash(untagged), ProjectDataHasher.hash(tagged))
	}

	@Test
	fun `tag insertion order does not affect hash`() {
		val ab = ProjectData(tags = setOf("alpha", "beta"))
		val ba = ProjectData(tags = setOf("beta", "alpha"))
		assertEquals(
			ProjectDataHasher.hash(ab),
			ProjectDataHasher.hash(ba),
			"equal tag sets must hash identically regardless of insertion order",
		)
	}

	@Test
	fun `tag boundaries affect hash`() {
		val joined = ProjectData(tags = setOf("ab"))
		val split = ProjectData(tags = setOf("a", "b"))
		assertNotEquals(
			ProjectDataHasher.hash(joined),
			ProjectDataHasher.hash(split),
			"concatenation-equivalent tag sets must not collide",
		)
	}

	@Test
	fun `language affects hash`() {
		val unset = ProjectData(authorName = "Pat")
		val set = unset.copy(language = "en-US")
		assertNotEquals(ProjectDataHasher.hash(unset), ProjectDataHasher.hash(set))
	}

	@Test
	fun `language region affects hash`() {
		val en = ProjectData(language = "en")
		val enUs = ProjectData(language = "en-US")
		assertNotEquals(ProjectDataHasher.hash(en), ProjectDataHasher.hash(enUs))
	}

	@Test
	fun `language block does not collide with a one-element tags block`() {
		val tagged = ProjectData(tags = setOf("en"))
		val languaged = ProjectData(language = "en")
		assertNotEquals(
			ProjectDataHasher.hash(tagged),
			ProjectDataHasher.hash(languaged),
			"tags=[x] and language=x must hash differently",
		)
	}

	@Test
	fun `encyclopedia dictionary affects hash`() {
		val on = ProjectData(authorName = "Pat")
		val off = on.copy(encyclopediaDictionary = false)
		assertNotEquals(ProjectDataHasher.hash(on), ProjectDataHasher.hash(off))
	}

	@Test
	fun `dictionary words affect hash`() {
		val without = ProjectData(authorName = "Pat")
		val with = without.copy(dictionaryWords = setOf("kvothe"))
		assertNotEquals(ProjectDataHasher.hash(without), ProjectDataHasher.hash(with))
	}

	@Test
	fun `dictionary word insertion order does not affect hash`() {
		val ab = ProjectData(dictionaryWords = setOf("alpha", "beta"))
		val ba = ProjectData(dictionaryWords = setOf("beta", "alpha"))
		assertEquals(ProjectDataHasher.hash(ab), ProjectDataHasher.hash(ba))
	}

	@Test
	fun `dictionary word boundaries affect hash`() {
		val joined = ProjectData(dictionaryWords = setOf("ab"))
		val split = ProjectData(dictionaryWords = setOf("a", "b"))
		assertNotEquals(ProjectDataHasher.hash(joined), ProjectDataHasher.hash(split))

		// Same size and same concatenation: only a per-word length keeps these apart.
		val left = ProjectData(dictionaryWords = setOf("a", "bc"))
		val right = ProjectData(dictionaryWords = setOf("ab", "c"))
		assertNotEquals(ProjectDataHasher.hash(left), ProjectDataHasher.hash(right))
	}

	@Test
	fun `dictionary block does not collide with tags or language`() {
		val words = ProjectData(dictionaryWords = setOf("en"))
		assertNotEquals(ProjectDataHasher.hash(ProjectData(tags = setOf("en"))), ProjectDataHasher.hash(words))
		assertNotEquals(ProjectDataHasher.hash(ProjectData(language = "en")), ProjectDataHasher.hash(words))
	}

	@Test
	fun `null vs empty language distinguishable`() {
		val nullLanguage = ProjectData(language = null)
		val emptyLanguage = ProjectData(language = "")
		assertNotEquals(
			ProjectDataHasher.hash(nullLanguage),
			ProjectDataHasher.hash(emptyLanguage),
			"null and empty-string language must hash differently",
		)
	}

	@Test
	fun `same input produces same hash`() {
		val data = ProjectData(
			authorName = "Pat",
			theme = ProjectTheme(primary = "#FF112233", secondary = "#FFAABBCC"),
			wordCountGoal = WordCountGoal(WordCountGoal.Cadence.DAY, 500),
		)
		assertEquals(ProjectDataHasher.hash(data), ProjectDataHasher.hash(data))
	}

	@Test
	fun `empty default has stable hash`() {
		assertEquals(ProjectDataHasher.hash(ProjectData()), ProjectDataHasher.hash(ProjectData()))
	}

	@Test
	fun `null vs empty author distinguishable`() {
		val nullAuthor = ProjectData(authorName = null)
		val emptyAuthor = ProjectData(authorName = "")
		assertNotEquals(
			ProjectDataHasher.hash(nullAuthor),
			ProjectDataHasher.hash(emptyAuthor),
			"null and empty-string author must hash differently — empty string is an explicit user choice",
		)
	}

	@Test
	fun `theme content changes hash`() {
		val a = ProjectData(theme = ProjectTheme("#000000", "#111111"))
		val b = ProjectData(theme = ProjectTheme("#000000", "#222222"))
		assertNotEquals(ProjectDataHasher.hash(a), ProjectDataHasher.hash(b))
	}

	@Test
	fun `null theme distinguishable from theme with empty colors`() {
		val nullTheme = ProjectData(theme = null)
		val emptyTheme = ProjectData(theme = ProjectTheme("", ""))
		assertNotEquals(
			ProjectDataHasher.hash(nullTheme),
			ProjectDataHasher.hash(emptyTheme),
			"presence-byte must distinguish null sub-object from one with empty fields",
		)
	}

	@Test
	fun `cadence change affects hash`() {
		val day = ProjectData(wordCountGoal = WordCountGoal(WordCountGoal.Cadence.DAY, 500))
		val week = ProjectData(wordCountGoal = WordCountGoal(WordCountGoal.Cadence.WEEK, 500))
		assertNotEquals(ProjectDataHasher.hash(day), ProjectDataHasher.hash(week))
	}

	@Test
	fun `count change affects hash`() {
		val a = ProjectData(wordCountGoal = WordCountGoal(WordCountGoal.Cadence.DAY, 500))
		val b = ProjectData(wordCountGoal = WordCountGoal(WordCountGoal.Cadence.DAY, 600))
		assertNotEquals(ProjectDataHasher.hash(a), ProjectDataHasher.hash(b))
	}

	@Test
	fun `clearing one field gives different hash`() {
		val full = ProjectData(
			authorName = "Pat",
			theme = ProjectTheme("#FF000000", "#FFFFFFFF"),
			wordCountGoal = WordCountGoal(WordCountGoal.Cadence.DAY, 500),
		)
		val noTheme = full.copy(theme = null)
		assertNotEquals(ProjectDataHasher.hash(full), ProjectDataHasher.hash(noTheme))
	}

	private companion object {
		const val TIMELINES_PIN = "DB65MDfONovGwrcg_i7OFQ"
		const val TOMBSTONES_PIN = "tFEPHpBnue8Bjd4gcwNlJw"
		const val BOARDS_PIN = "hGw1b3WDWV9W_WOBvUhI-Q"
	}
}
