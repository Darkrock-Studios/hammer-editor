package com.darkrockstudios.build

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AppImageLaunchersTest {
	private val image = Files.createTempDirectory("hammer").toFile()

	@AfterTest
	fun cleanUp() {
		image.deleteRecursively()
	}

	private fun write(path: String, text: String): File =
		image.resolve(path).apply { parentFile.mkdirs(); writeText(text) }

	@Test
	fun `an added launcher copies the binary and the config`() {
		write("bin/hammer", "launcher")
		write("lib/app/hammer.cfg", "[Application]\napp.mainclass=Main\n")

		addLauncher(image, AppImageLayout.Linux, launcher = "hammer", name = "hammer-train")

		assertEquals("launcher", image.resolve("bin/hammer-train").readText())
		assertTrue(image.resolve("bin/hammer-train").canExecute())
		assertEquals(listOf("[Application]", "app.mainclass=Main"), image.resolve("lib/app/hammer-train.cfg").readLines())
	}

	@Test
	fun `an added launcher's config can replace JVM options`() {
		write("Contents/MacOS/hammer", "launcher")
		write("Contents/app/hammer.cfg", "[JavaOptions]\njava-options=-Xss2m\njava-options=-XX:AOTCache=a.aot\n")

		addLauncher(image, AppImageLayout.MacOs, launcher = "hammer", name = "hammer-train") { option ->
			if (option == "-XX:AOTCache=a.aot") listOf("-XX:AOTCacheOutput=b.aot", "-Dtraining=true") else listOf(option)
		}

		val expected = listOf("[JavaOptions]", "java-options=-Xss2m", "java-options=-XX:AOTCacheOutput=b.aot", "java-options=-Dtraining=true")
		assertEquals(expected, image.resolve("Contents/app/hammer-train.cfg").readLines())
	}

	@Test
	fun `an added launcher's binary can be changed`() {
		write("hammer.exe", "gui")
		write("app/hammer.cfg", "")

		addLauncher(image, AppImageLayout.Windows, launcher = "hammer", name = "hammer-cli", binary = { "console".toByteArray() })

		assertContentEquals("console".toByteArray(), image.resolve("hammer-cli.exe").readBytes())
		assertTrue(image.resolve("app/hammer-cli.cfg").exists())
	}
}
