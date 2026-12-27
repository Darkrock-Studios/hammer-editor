package utils

import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import java.nio.file.InvalidPathException

/** Characters Windows forbids in a file name, path separators aside. */
const val WINDOWS_FORBIDDEN_CHARACTERS = ":?*\"<>|"

/** Rejects paths the way the JVM does on Windows: by throwing, even from `exists`. */
class WindowsPathFileSystem(delegate: FileSystem) : ForwardingFileSystem(delegate) {
	override fun onPathParameter(path: Path, functionName: String, parameterName: String): Path {
		val illegal = path.segments.firstOrNull { segment -> segment.any { it in WINDOWS_FORBIDDEN_CHARACTERS } }
		if (illegal != null) throw InvalidPathException(path.toString(), "Illegal char in <$illegal>")
		return path
	}
}
