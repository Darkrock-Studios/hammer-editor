package com.darkrockstudios.apps.hammer.base.props

import com.darkrockstudios.apps.hammer.base.http.synchronizer.PropertyBagHasher
import kotlin.test.Test
import kotlin.test.assertEquals

class PropertyBagTest {

	private fun bag(vararg e: Pair<String, PropertyEntry>) = mapOf("board" to mapOf(*e))

	@Test
	fun `later entry wins in either order`() {
		val old = bag("color" to PropertyEntry("red", 1))
		val new = bag("color" to PropertyEntry("blue", 2))
		assertEquals(new, mergeBags(old, new))
		assertEquals(new, mergeBags(new, old))
	}

	@Test
	fun `equal times go to the greater value and removed is lowest`() {
		val a = bag("color" to PropertyEntry("blue", 5))
		val b = bag("color" to PropertyEntry("red", 5))
		val gone = bag("color" to PropertyEntry(null, 5))
		assertEquals(b, mergeBags(a, b))
		assertEquals(b, mergeBags(b, a))
		assertEquals(a, mergeBags(gone, a))
		assertEquals(a, mergeBags(a, gone))
	}

	@Test
	fun `removed is lower than an empty value`() {
		val empty = bag("color" to PropertyEntry("", 5))
		val gone = bag("color" to PropertyEntry(null, 5))
		assertEquals(empty, mergeBags(gone, empty))
		assertEquals(empty, mergeBags(empty, gone))
	}

	@Test
	fun `later removal wins`() {
		val gone = bag("color" to PropertyEntry(null, 6))
		assertEquals(gone, mergeBags(bag("color" to PropertyEntry("blue", 5)), gone))
	}

	@Test
	fun `unknown owners and keys are kept`() {
		val a = mapOf("board" to mapOf("x" to PropertyEntry("1", 1)))
		val b = mapOf("plugin.z" to mapOf("k" to PropertyEntry("v", 1)))
		assertEquals(a + b, mergeBags(a, b))
	}

	@Test
	fun `keys only one side has are kept within a shared owner`() {
		val x = "x" to PropertyEntry("1", 1)
		val y = "y" to PropertyEntry("2", 2)
		assertEquals(bag(x, y), mergeBags(bag(x), bag(y)))
	}

	@Test
	fun `writing uses now and keeps other owners and keys`() {
		val start = mapOf(
			"board" to mapOf("x" to PropertyEntry("1", 1), "color" to PropertyEntry("red", 1)),
			"plugin.z" to mapOf("k" to PropertyEntry("v", 1)),
		)
		val expected = mapOf(
			"board" to mapOf("x" to PropertyEntry("1", 1), "color" to PropertyEntry(null, 9)),
			"plugin.z" to mapOf("k" to PropertyEntry("v", 1)),
		)
		assertEquals(expected, start.with("board", "color", null, now = 9))
	}

	@Test
	fun `writing to an empty bag creates the owner`() {
		val empty: PropertyBag = emptyMap()
		assertEquals(bag("color" to PropertyEntry("red", 9)), empty.with("board", "color", "red", now = 9))
	}

	@Test
	fun `writing after a fast clock still wins`() {
		val fast = bag("color" to PropertyEntry("red", 1_000_000))
		assertEquals(
			PropertyEntry("blue", 1_000_001),
			fast.with("board", "color", "blue", now = 5).getValue("board")["color"],
		)
	}

	@Test
	fun `writing over the last time the server takes stays within it`() {
		val last = 253_402_300_799_999
		for (at in listOf(last, Long.MAX_VALUE)) {
			val entry = bag("color" to PropertyEntry("red", at)).with("board", "color", "teal", now = 5).getValue("board")["color"]
			assertEquals(PropertyEntry("teal", last), entry)
		}
	}

	@Test
	fun `owner size counts UTF-8 bytes of its own keys and values`() {
		val bag = mapOf(
			"board" to mapOf("ké" to PropertyEntry("日", 1), "gone" to PropertyEntry(null, 1)),
			"plugin.z" to mapOf("k" to PropertyEntry("v", 1)),
		)
		assertEquals(3 + 3 + 4, bag.ownerSize("board"))
		assertEquals(0, bag.ownerSize("missing"))
	}

	@Test
	fun `hash ignores map order and empty owners and null equals empty`() {
		val x = "x" to PropertyEntry("1", 1)
		val y = "y" to PropertyEntry("2", 2)
		assertEquals(PropertyBagHasher.hash(bag(x, y)), PropertyBagHasher.hash(bag(y, x)))
		assertEquals(PropertyBagHasher.hash(bag(x)), PropertyBagHasher.hash(bag(x) + ("other" to emptyMap())))
		assertEquals(PropertyBagHasher.EMPTY, PropertyBagHasher.hash(null))
		assertEquals(PropertyBagHasher.EMPTY, PropertyBagHasher.hash(emptyMap()))
		assertEquals(PropertyBagHasher.EMPTY, PropertyBagHasher.hash(mapOf("board" to emptyMap())))
	}

	@Test
	fun `hash changes with owner and key and value and removal and time`() {
		val hashes = listOf(
			mapOf("board" to mapOf("k" to PropertyEntry("v", 1))),
			mapOf("other" to mapOf("k" to PropertyEntry("v", 1))),
			mapOf("board" to mapOf("j" to PropertyEntry("v", 1))),
			mapOf("board" to mapOf("k" to PropertyEntry("w", 1))),
			mapOf("board" to mapOf("k" to PropertyEntry(null, 1))),
			mapOf("board" to mapOf("k" to PropertyEntry("", 1))),
			mapOf("board" to mapOf("k" to PropertyEntry("v", 2))),
			mapOf("board" to mapOf("k" to PropertyEntry("v", 1 + (1L shl 32)))),
		).map(PropertyBagHasher::hash)
		assertEquals(hashes.size, hashes.toSet().size)
	}

	@Test
	fun `stamping raises only the times before it`() {
		val bag = mapOf(
			"board" to mapOf("color" to PropertyEntry("red", 50), "place:a" to PropertyEntry(null, 100)),
			"plugin" to mapOf("key" to PropertyEntry("value", 150), "gone" to PropertyEntry(null, 1)),
		)

		assertEquals(
			mapOf(
				"board" to mapOf("color" to PropertyEntry("red", 100), "place:a" to PropertyEntry(null, 100)),
				"plugin" to mapOf("key" to PropertyEntry("value", 150), "gone" to PropertyEntry(null, 100)),
			),
			bag.stampedAt(100),
		)
	}

	@Test
	fun `hash is pinned`() {
		val bag = mapOf(
			"plugin.z" to mapOf("k" to PropertyEntry("日", 3)),
			"board" to mapOf(
				"place:0a1b2c3d" to PropertyEntry("-3,4,0", 1_798_502_400_000),
				"color" to PropertyEntry(null, 1_798_502_400_001),
			),
		)
		assertEquals(PINNED, PropertyBagHasher.hash(bag))
		assertEquals(EMPTY_PINNED, PropertyBagHasher.EMPTY)
	}

	private companion object {
		const val PINNED = "hQqtwm8-rWBYnVDJvRjDmQ"
		const val EMPTY_PINNED = "z6D33dhMdrxYliMWHPUm8Q"
	}
}
