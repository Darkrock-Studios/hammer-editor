package com.darkrockstudios.apps.hammer.desktop.aboutlibraries

import com.darkrockstudios.apps.hammer.common.util.LibraryInfoProvider
import com.mikepenz.aboutlibraries.Libs

class DesktopLibraryInfoProvider : LibraryInfoProvider {
	override fun getLibs(): Libs {
		val json = readJson()
		return Libs.Builder().withJson(json).build()
	}

	// Compose's useResource needs a context class loader, which the native macOS UI thread lacks.
	private fun readJson(): String {
		val stream = checkNotNull(javaClass.getResourceAsStream("/aboutlibraries.json")) {
			"aboutlibraries.json is missing from the app's resources"
		}
		return stream.bufferedReader().use { it.readText() }
	}
}
