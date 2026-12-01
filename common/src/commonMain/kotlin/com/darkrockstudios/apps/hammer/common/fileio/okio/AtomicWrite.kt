package com.darkrockstudios.apps.hammer.common.fileio.okio

import io.github.aakira.napier.Napier
import okio.BufferedSink
import okio.FileSystem
import okio.IOException
import okio.Path

/**
 * Writes [path] through a hidden temp file in the same directory, which then atomically replaces it. A
 * reader sees the old content or the new, never a missing or half-written file, and a failed write
 * leaves the old content in place. The temp name starts with "." so listings of the directory skip it.
 */
fun FileSystem.writeAtomically(path: Path, writer: BufferedSink.() -> Unit) {
	val directory = requireNotNull(path.parent) { "No directory to write $path in" }
	val temp = directory / ".${path.name}.tmp"
	try {
		write(temp) { writer() }
		atomicMove(temp, path)
	} finally {
		try {
			delete(temp, mustExist = false)
		} catch (e: IOException) {
			Napier.w("Failed to delete temp file $temp", e)
		}
	}
}
