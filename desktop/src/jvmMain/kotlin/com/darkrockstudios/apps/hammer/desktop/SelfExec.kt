package com.darkrockstudios.apps.hammer.desktop

import com.darkrockstudios.apps.hammer.common.HostOs
import com.darkrockstudios.apps.hammer.common.hostOs
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import java.nio.file.Files
import java.nio.file.Paths

/**
 * Replaces this process (keeping its PID, streams and exit code) with a fresh start of [launcher], by
 * default the same one, with the same arguments and [env] set first. Linux and macOS only; returns only
 * on failure, with why. On Linux the arguments are the raw bytes of `/proc/self/cmdline`, which Java may
 * have decoded lossily.
 */
internal fun execSelf(env: Map<String, String>, launcher: String? = null): String {
	val (path, argv) = when (hostOs) {
		HostOs.Linux -> {
			val args = splitCmdline(Files.readAllBytes(Paths.get("/proc/self/cmdline")))
			if (launcher == null) "/proc/self/exe" to args else launcher to listOf(launcher.toByteArray()) + args.drop(1)
		}
		HostOs.MacOs -> {
			val path = launcher ?: System.getProperty("jpackage.app-path") ?: return "not a packaged launch"
			val args = ProcessHandle.current().info().arguments().orElse(null) ?: return "arguments unavailable"
			path to (listOf(path) + args).map { it.toByteArray() }
		}
		else -> return "unsupported on $hostOs"
	}
	env.forEach { (name, value) -> libc.setenv(name, value, 1) }
	// The jpackage launcher marks its process with this; a process that inherits it is taken for the
	// launcher's own JVM restart, and its arguments for java's, so `mcp` becomes a main class.
	libc.unsetenv(JPACKAGE_LAUNCHER_ENV)
	libc.execv(path, nativeArgv(argv))
	return "errno ${Native.getLastError()}"
}

/** The arguments in a `/proc/<pid>/cmdline`, each ended by a NUL; an empty argument is two NULs in a row. */
internal fun splitCmdline(cmdline: ByteArray): List<ByteArray> {
	val args = mutableListOf<ByteArray>()
	var start = 0
	for (i in cmdline.indices) {
		if (cmdline[i] == 0.toByte()) {
			args += cmdline.copyOfRange(start, i)
			start = i + 1
		}
	}
	if (start < cmdline.size) args += cmdline.copyOfRange(start, cmdline.size)
	return args
}

/** NUL-terminated copies of [args], in a NULL-terminated array, as `execv` takes them. */
private fun nativeArgv(args: List<ByteArray>): Array<Pointer?> {
	val pointers: List<Pointer?> = args.map { arg ->
		Memory(arg.size + 1L).apply {
			write(0, arg, 0, arg.size)
			setByte(arg.size.toLong(), 0)
		}
	}
	return (pointers + null).toTypedArray()
}

internal val libc: LibC by lazy { Native.load(Platform.C_LIBRARY_NAME, LibC::class.java) }

internal interface LibC : Library {
	fun setenv(name: String, value: String, overwrite: Int): Int
	fun unsetenv(name: String): Int
	fun setlocale(category: Int, locale: String?): String?
	fun execv(path: String, argv: Array<Pointer?>): Int

	@Suppress("FunctionName")
	fun _exit(status: Int)
}

internal const val JPACKAGE_LAUNCHER_ENV = "_JPACKAGE_LAUNCHER"
