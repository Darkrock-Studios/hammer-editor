package com.darkrockstudios.build

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WindowsConsoleLauncherTest {

	// The headers only: "MZ", the PE header's offset at 0x3C, then "PE\0\0" and the subsystem 92 bytes on.
	private fun exe(subsystem: Int): ByteArray {
		val bytes = ByteArray(0x200)
		val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
		bytes[0] = 'M'.code.toByte()
		bytes[1] = 'Z'.code.toByte()
		buffer.putInt(0x3C, 0x80)
		buffer.putInt(0x80, 0x00004550)
		buffer.putShort(0x80 + 92, subsystem.toShort())
		return bytes
	}

	private fun ByteArray.subsystem() = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).getShort(0x80 + 92).toInt()

	@Test
	fun `a GUI launcher becomes a console one and nothing else changes`() {
		val gui = exe(subsystem = 2)
		val console = withConsoleSubsystem(gui)

		assertEquals(3, console.subsystem())
		assertEquals(2, gui.subsystem())
		assertContentEquals(gui.copyOfRange(0, 0x80 + 92), console.copyOfRange(0, 0x80 + 92))
		assertContentEquals(gui.copyOfRange(0x80 + 94, gui.size), console.copyOfRange(0x80 + 94, console.size))
	}

	@Test
	fun `anything but a GUI or console executable is refused`() {
		assertFailsWith<IllegalArgumentException> { withConsoleSubsystem(ByteArray(0x200)) }
		assertFailsWith<IllegalArgumentException> { withConsoleSubsystem(exe(subsystem = 1)) }
	}
}
