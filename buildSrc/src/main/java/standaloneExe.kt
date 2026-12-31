package com.darkrockstudios.build

import org.gradle.api.Project
import org.gradle.internal.os.OperatingSystem

/**
 * Registers the packageReleaseStandaloneExe task: the app image in one hammer.exe that runs without
 * being installed. Requires NSIS on Windows, with `makensis` on the PATH or in its default folder.
 */
fun Project.registerStandaloneExeTask(appVersion: String) {
	tasks.register("packageReleaseStandaloneExe") {
		group = "distribution"
		description = "Builds the standalone Windows hammer.exe. Requires NSIS to be installed."

		dependsOn("createReleaseDistributable")
		dependsOn(aotCacheTask())

		val appImage = layout.buildDirectory.dir("installers/main-release/app/hammer")
		val output = layout.buildDirectory.file("installers/main-release/exe/hammer.exe")
		val script = layout.projectDirectory.file("windows/standalone.nsi")
		val icon = layout.projectDirectory.file("icons/windows.ico")

		doLast {
			check(OperatingSystem.current().isWindows) { "The standalone exe can only be built on Windows." }
			val exe = output.get().asFile
			exe.parentFile.mkdirs()
			val installed = System.getenv("ProgramFiles(x86)")?.let { file("$it/NSIS/makensis.exe") }
			val nsis = providers.exec {
				isIgnoreExitValue = true
				commandLine(
					installed?.takeIf { it.exists() }?.path ?: "makensis",
					"-V2",
					"-DAPP_IMAGE=${appImage.get().asFile}",
					"-DOUTPUT=$exe",
					"-DICON=$icon",
					"-DVERSION=$appVersion",
					"$script",
				)
			}
			check(nsis.result.get().exitValue == 0) {
				"NSIS failed:\n${nsis.standardOutput.asText.get()}${nsis.standardError.asText.get()}"
			}
		}
	}
}
