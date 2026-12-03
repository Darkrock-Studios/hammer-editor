package com.darkrockstudios.apps.hammer.desktop

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class SelfExecTest {
	@Test
	fun `cmdline splits on NULs and keeps empty arguments`() {
		val args = splitCmdline("java\u0000\u0000mcp\u0000".toByteArray())

		assertEquals(listOf("java", "", "mcp"), args.map { it.decodeToString() })
	}

	@Test
	fun `cmdline without a final NUL keeps its last argument`() {
		assertContentEquals(listOf("a", "b"), splitCmdline("a\u0000b".toByteArray()).map { it.decodeToString() })
	}
}
