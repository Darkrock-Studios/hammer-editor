package utils

import com.darkrockstudios.apps.hammer.common.getCacheDirectory
import com.darkrockstudios.apps.hammer.common.getConfigDirectory
import com.darkrockstudios.apps.hammer.common.getDefaultRootDocumentDirectory
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

class HammerHomeTest {
	@AfterTest
	fun tearDown() {
		System.clearProperty("hammer.home")
	}

	@Test
	fun `hammer home holds every data directory`() {
		val home = File("training-home").absoluteFile
		System.setProperty("hammer.home", home.path)

		listOf(getConfigDirectory(), getCacheDirectory(), getDefaultRootDocumentDirectory()).forEach {
			assertTrue(File(it).startsWith(home), "$it is outside $home")
		}
	}
}
