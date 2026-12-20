package com.darkrockstudios.build

import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val PE_HEADER_POINTER = 0x3C
private const val PE_SIGNATURE = 0x00004550 // "PE\0\0"

// The optional header follows the 4-byte signature and the 20-byte file header; Subsystem sits at
// the same offset in PE32 and PE32+.
private const val SUBSYSTEM_OFFSET = 4 + 20 + 68
private const val SUBSYSTEM_GUI = 2
private const val SUBSYSTEM_CONSOLE = 3

/** [exe] with its PE subsystem set to console. */
fun withConsoleSubsystem(exe: ByteArray): ByteArray {
	val bytes = exe.copyOf()
	val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
	require(bytes.size > PE_HEADER_POINTER + 4 && bytes[0] == 'M'.code.toByte() && bytes[1] == 'Z'.code.toByte()) {
		"Not a Windows executable"
	}
	val pe = buffer.getInt(PE_HEADER_POINTER)
	require(pe > 0 && pe + SUBSYSTEM_OFFSET + 2 <= bytes.size && buffer.getInt(pe) == PE_SIGNATURE) { "No PE header" }
	val subsystem = buffer.getShort(pe + SUBSYSTEM_OFFSET).toInt()
	require(subsystem == SUBSYSTEM_GUI || subsystem == SUBSYSTEM_CONSOLE) { "Unexpected PE subsystem $subsystem" }
	buffer.putShort(pe + SUBSYSTEM_OFFSET, SUBSYSTEM_CONSOLE.toShort())
	return bytes
}
