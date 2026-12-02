package com.darkrockstudios.apps.hammer.common.fileio.okio

import io.github.aakira.napier.Napier
import okio.BufferedSink
import okio.FileSystem
import okio.IOException
import okio.Path
import kotlin.random.Random

/**
 * Writes [path] through a hidden temp file in the same directory, which then atomically replaces it. A
 * reader sees the old content or the new, never a missing or half-written file, and a failed write
 * leaves the old content in place. The temp name starts with "." so listings of the directory skip it.
 *
 * With [movingFrom], that file is moved to [path] once the new content is written and just before it
 * replaces it, so a rename never leaves the file missing or in two places, and a failed write or replace
 * leaves it at [movingFrom] untouched.
 *
 * [commit] runs once the new content is written and replaces [path] by calling its argument; if it
 * returns without calling it, [path] is left as it was. Callers lock or re-check here, not around the write.
 */
fun FileSystem.writeAtomically(
	path: Path,
	movingFrom: Path? = null,
	commit: (replace: () -> Unit) -> Unit = { it() },
	writer: BufferedSink.() -> Unit,
) {
	val directory = requireNotNull(path.parent) { "No directory to write $path in" }
	val temp = directory / newTempName()
	val source = movingFrom?.takeIf { it != path }
	var restoreTo: Path? = null
	var replaced = false
	try {
		write(temp) { writer() }
		commit {
			if (source != null) {
				atomicMove(source, path)
				restoreTo = source
			}
			atomicMove(temp, path)
			replaced = true
		}
	} finally {
		if (!replaced) undoWrite(path, temp, restoreTo)
	}
}

// Unique, so overlapping writers never move each other's half-written file into place. Short and
// without the target's name, which may already be near the filename length limit.
private fun newTempName(): String = ".${Random.nextLong().toULong().toString(16)}.tmp"

private val TEMP_NAME = Regex("""\.[0-9a-f]{1,16}\.tmp""")

/** Whether [path] is a temp file an interrupted [writeAtomically] left behind. */
fun isLeftoverAtomicWrite(path: Path): Boolean = TEMP_NAME.matches(path.name)

private fun FileSystem.undoWrite(path: Path, temp: Path, restoreTo: Path?) {
	if (restoreTo != null) {
		try {
			atomicMove(path, restoreTo)
		} catch (e: IOException) {
			Napier.e("Failed to move $path back to $restoreTo", e)
		}
	}
	try {
		delete(temp, mustExist = false)
	} catch (e: IOException) {
		Napier.w("Failed to delete temp file $temp", e)
	}
}
