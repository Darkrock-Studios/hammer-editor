package com.darkrockstudios.apps.hammer.desktop.aboutlibraries

import org.junit.jupiter.api.Test
import kotlin.test.assertTrue

class DesktopLibraryInfoProviderTest {

	/** On macOS the UI runs on a native thread, which has no context class loader. */
	@Test
	fun `loads the libraries on a thread without a context class loader`() {
		val thread = Thread.currentThread()
		val original = thread.contextClassLoader
		thread.contextClassLoader = null
		try {
			assertTrue(DesktopLibraryInfoProvider().getLibs().libraries.isNotEmpty())
		} finally {
			thread.contextClassLoader = original
		}
	}
}
