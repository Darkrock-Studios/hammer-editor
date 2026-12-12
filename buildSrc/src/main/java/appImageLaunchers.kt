package com.darkrockstudios.build

import java.io.File

/** Where a jpackage app image keeps its launchers, and the `.cfg` each finds by its own name. */
enum class AppImageLayout(private val launcherDir: String, private val cfgDir: String, private val suffix: String) {
	Linux("bin", "lib/app", ""),
	Windows("", "app", ".exe"),
	MacOs("Contents/MacOS", "Contents/app", "");

	fun launcher(appImage: File, name: String): File = appImage.resolve(launcherDir).resolve(name + suffix)
	fun cfg(appImage: File, name: String): File = appImage.resolve(cfgDir).resolve("$name.cfg")
}

/** The `.app` bundle jpackage made in [dir], a macOS app image's directory. */
fun macAppBundle(dir: File): File =
	dir.listFiles { f -> f.isDirectory && f.name.endsWith(".app") }?.firstOrNull() ?: error("No .app bundle found in $dir")

/**
 * Adds launcher [name] beside [launcher] in the jpackage app image at [appImage]: a copy of its binary,
 * as [binary] changes it, with its own copy of the launcher's `.cfg`, each JVM option replaced by the
 * options [javaOption] gives for it.
 */
fun addLauncher(
	appImage: File,
	layout: AppImageLayout,
	launcher: String,
	name: String,
	binary: (ByteArray) -> ByteArray = { it },
	javaOption: (String) -> List<String> = { listOf(it) },
) {
	val added = layout.launcher(appImage, name)
	added.writeBytes(binary(layout.launcher(appImage, launcher).readBytes()))
	added.setExecutable(true, false)
	val cfg = layout.cfg(appImage, launcher).readLines().flatMap { line ->
		if (line.startsWith(JAVA_OPTION)) javaOption(line.removePrefix(JAVA_OPTION)).map { JAVA_OPTION + it } else listOf(line)
	}
	layout.cfg(appImage, name).writeText(cfg.joinToString(System.lineSeparator(), postfix = System.lineSeparator()))
}

private const val JAVA_OPTION = "java-options="
