package com.darkrockstudios.build

import java.io.File

/**
 * Updates the snapcraft.yaml file with the new version.
 *
 * @param newVersion The new app version (e.g., "1.12.1")
 * @param snapcraftFile The snapcraft.yaml file to update
 */
fun updateSnapcraftYaml(newVersion: SemVar, snapcraftFile: File) {
	if (!snapcraftFile.exists()) {
		println("Warning: snapcraft.yaml not found at ${snapcraftFile.absolutePath}, skipping update")
		return
	}

	var content = snapcraftFile.readText()

	// Update version line (e.g., version: '1.12.1')
	content = content.replace(
		Regex("""version:\s*['"]?\d+\.\d+\.\d+['"]?"""),
		"version: '$newVersion'"
	)

	snapcraftFile.writeText(content)
	println("snapcraft.yaml updated to version $newVersion")
}
