package com.darkrockstudios.apps.hammer.common.data.projectbackup

import com.darkrockstudios.apps.hammer.base.board.BoardProps
import com.darkrockstudios.apps.hammer.base.props.PropertyBag
import com.darkrockstudios.apps.hammer.base.props.PropertyEntry
import com.darkrockstudios.apps.hammer.base.props.mergeBags
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class RestoredBoardsTest {

	private val restored = RestoredBoards(at = 100, boardIds = setOf("a"))
	private val placeA = BoardProps.place("a")

	private fun bag(vararg entries: Pair<String, PropertyEntry>, owner: String = BoardProps.OWNER): PropertyBag =
		mapOf(owner to mapOf(*entries))

	private fun placed(at: Long) = PropertyEntry("1,2,0", at)
	private fun removed(at: Long) = PropertyEntry(null, at)

	@Test
	fun `a placement added since the backup is removed`() {
		assertEquals(bag(placeA to removed(100)), mergeAfterRestore(emptyMap(), bag(placeA to placed(50)), restored))
		assertEquals(bag(placeA to removed(101)), mergeAfterRestore(emptyMap(), bag(placeA to placed(100)), restored))
	}

	@Test
	fun `a placement made after the restore is kept`() {
		val server = bag(placeA to placed(150))

		assertEquals(server, mergeAfterRestore(emptyMap(), server, restored))
	}

	@Test
	fun `a placement on a board the backup doesn't have is kept`() {
		val server = bag(BoardProps.place("new") to placed(50))

		assertEquals(server, mergeAfterRestore(emptyMap(), server, restored))
	}

	@Test
	fun `a color added since the backup is removed`() {
		val server = bag(BoardProps.COLOR to PropertyEntry("red", 50))

		assertEquals(bag(BoardProps.COLOR to removed(100)), mergeAfterRestore(emptyMap(), server, restored))
	}

	@Test
	fun `a color is kept when the backup has no boards`() {
		val server = bag(BoardProps.COLOR to PropertyEntry("red", 50))

		assertEquals(server, mergeAfterRestore(emptyMap(), server, restored.copy(boardIds = emptySet())))
	}

	@Test
	fun `another owner's entries are kept`() {
		val server = bag(placeA to placed(50), BoardProps.COLOR to PropertyEntry("red", 50), owner = "plugin")

		assertEquals(server, mergeAfterRestore(emptyMap(), server, restored))
	}

	@Test
	fun `an entry both sides have goes to the later one`() {
		val local = bag(placeA to placed(100), BoardProps.COLOR to PropertyEntry("teal", 100))
		val server = bag(placeA to PropertyEntry("9,9,0", 150), BoardProps.COLOR to PropertyEntry("red", 50))

		assertEquals(
			bag(placeA to PropertyEntry("9,9,0", 150), BoardProps.COLOR to PropertyEntry("teal", 100)),
			mergeAfterRestore(local, server, restored),
		)
	}

	@Test
	fun `a removal the server already has is left as it is`() {
		val server = bag(placeA to removed(100))

		assertEquals(server, mergeAfterRestore(emptyMap(), server, restored))
	}

	@Test
	fun `applying it again changes nothing`() {
		val local = bag("place:b" to placed(100))
		for (at in listOf(50L, 100L, 150L)) {
			val server = bag(
				placeA to placed(at),
				BoardProps.place("new") to placed(at),
				BoardProps.COLOR to PropertyEntry("red", at),
			)
			val result = mergeAfterRestore(local, server, restored)

			assertEquals(result, mergeAfterRestore(result, server, restored))
			assertEquals(result, mergeAfterRestore(local, result, restored))
			assertEquals(result, mergeAfterRestore(result, result, restored))
		}
	}

	@Test
	fun `a note the restore couldn't stamp gets the plain merge`() {
		val placeB = BoardProps.place("b")
		val both = restored.copy(boardIds = setOf("a", "b"))
		val local = bag(placeA to placed(10))
		// Moved from one board to the other since the backup: removing the new placement would leave it on none.
		val server = bag(placeA to removed(50), placeB to placed(50))

		val result = mergeAfterRestore(local, server, both)

		assertEquals(server, result)
		assertEquals(result, mergeAfterRestore(result, server, both))
	}

	@Test
	fun `a note added since the backup keeps its placement when a sync is retried`() {
		val downloaded = bag(placeA to placed(50))
		val server = bag(placeA to placed(50), BoardProps.COLOR to PropertyEntry("red", 60))

		assertEquals(server, mergeAfterRestore(downloaded, server, restored))
	}

	@Test
	fun `older entries merged in by a failed sync don't stop later removals`() {
		val stamped = bag(BoardProps.place("b") to placed(100))
		val older = mapOf(
			"another owner" to bag(placeA to placed(50), owner = "plugin"),
			"a board the backup doesn't have" to bag(BoardProps.place("new") to placed(50)),
			"a removal" to bag(placeA to removed(50)),
		)
		for ((case, server) in older) {
			val afterFailedSync = mergeAfterRestore(stamped, server, restored)
			assertEquals(mergeBags(stamped, server), afterFailedSync, case)
			val color = bag(BoardProps.COLOR to PropertyEntry("red", 60))

			assertEquals(
				mergeBags(afterFailedSync, bag(BoardProps.COLOR to removed(100))),
				mergeAfterRestore(afterFailedSync, mergeBags(server, color), restored),
				case,
			)
		}
	}

	@Test
	fun `a placement uploaded between a failed sync and its retry is removed`() {
		val both = restored.copy(boardIds = setOf("a", "b"))
		val placeB = BoardProps.place("b")
		// The failed sync merged in the older removal.
		val local = bag(placeB to placed(100), placeA to removed(50))
		val server = bag(placeA to placed(60))

		val result = mergeAfterRestore(local, server, both)

		assertEquals(bag(placeB to placed(100), placeA to removed(100)), result)
		assertEquals(result, mergeAfterRestore(result, server, both))
		assertEquals(result, mergeAfterRestore(local, result, both))
	}

	@Test
	fun `stamping raises only the times before it`() {
		val bag = mapOf(
			"board" to mapOf("color" to PropertyEntry("red", 50), "place:a" to removed(100)),
			"plugin" to mapOf("key" to PropertyEntry("value", 150), "gone" to removed(1)),
		)

		assertEquals(
			mapOf(
				"board" to mapOf("color" to PropertyEntry("red", 100), "place:a" to removed(100)),
				"plugin" to mapOf("key" to PropertyEntry("value", 150), "gone" to removed(100)),
			),
			bag.stampedAt(100),
		)
	}
}
