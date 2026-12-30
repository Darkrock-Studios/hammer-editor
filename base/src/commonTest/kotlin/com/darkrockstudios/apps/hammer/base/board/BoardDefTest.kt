package com.darkrockstudios.apps.hammer.base.board

import kotlin.test.Test
import kotlin.test.assertEquals

class BoardDefTest {

	@Test
	fun `boards merge by id and later wins and missing is kept and deletion sticks`() {
		val a = listOf(BoardDef("a", "Plot", 1), BoardDef("b", "Ideas", 1))
		val b = listOf(BoardDef("a", "Story", 2), BoardDef("c", null, 3))
		val merged = listOf(BoardDef("a", "Story", 2), BoardDef("b", "Ideas", 1), BoardDef("c", null, 3))
		assertEquals(merged, mergeBoards(a, b))
		assertEquals(merged, mergeBoards(b, a))
	}

	@Test
	fun `equal times go to the greater name and deleted is lowest`() {
		val plot = listOf(BoardDef("a", "Plot", 5))
		val story = listOf(BoardDef("a", "Story", 5))
		val gone = listOf(BoardDef("a", null, 5))
		assertEquals(story, mergeBoards(plot, story))
		assertEquals(story, mergeBoards(story, plot))
		assertEquals(plot, mergeBoards(gone, plot))
		assertEquals(plot, mergeBoards(plot, gone))
	}

	@Test
	fun `merged boards are sorted by id`() {
		val b = BoardDef("b", "Ideas", 1)
		val a = BoardDef("a", "Plot", 1)
		assertEquals(listOf(a, b), mergeBoards(listOf(b, a), emptyList()))
	}
}
