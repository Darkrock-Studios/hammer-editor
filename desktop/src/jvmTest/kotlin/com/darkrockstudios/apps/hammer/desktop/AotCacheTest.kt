package com.darkrockstudios.apps.hammer.desktop

import org.junit.jupiter.api.Assumptions.assumeFalse
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AotCacheTest {
	private val root = Files.createTempDirectory("aot").toFile()
	private val aot = File(root, "cache/aot")
	private val dir = File(aot, "4.0.0")
	private val cache = File(dir, "hammer.aot")
	private val trained = File(dir, "training.aot")
	private val dropPending = File(dir, "drop.pending")
	private var windowOpen = false

	/** Whether the JVM of the next launch could not load the cache. */
	private var rejected = false

	/** Whether the next launch runs with the off switch. */
	private var disabled = false

	/** Whether the launch that left an unconfirmed marker is still running; most have ended by the next. */
	private var markerOwnerRunning = false

	/** Whether the next launch was handed back by a training run sent to drop the cache. */
	private var dropHanded = false

	/** Where the last launch sent a training run to drop the cache, if it did. */
	private var dropOutput: File? = null

	/** Where the training run the last launch switched to writes its cache. */
	private var output: File? = null

	/** An install: its launcher, which names it, and its one jar. */
	private inner class Install(name: String) {
		val launcher = File(root, "$name/bin/hammer").apply { parentFile.mkdirs(); writeText("launcher") }
		val jar = File(root, "$name/lib/app.jar").apply { parentFile.mkdirs(); writeText("classes") }
	}

	private val opt = Install("opt")

	@AfterTest
	fun cleanUp() {
		releaseAotTrainingLock()
		aot.setWritable(true)
		root.deleteRecursively()
	}

	/**
	 * A launch through the main launcher, which draws its first frame unless it crashes before [drawn];
	 * true when it switched to the training launcher.
	 */
	private fun launch(install: Install = opt, dir: File = this.dir, drawn: Boolean = true): Boolean {
		output = null
		dropOutput = null
		startAotTrainingIfDue(
			emptyArray(), { windowOpen }, dir, install.launcher.path, install.jar.path,
			trainingVisits = null, cacheRejected = { rejected }, running = { markerOwnerRunning },
			disabledByUser = disabled, dropHanded = dropHanded,
			switchToTraining = { switchedTo, dropping ->
				if (dropping) dropOutput = switchedTo else output = switchedTo
				"switched"
			},
			switchToMain = { error("A main launch never switches to the main launcher") },
		)
		if (drawn && output == null && dropOutput == null) confirmAotCacheLaunch(dir)
		return output != null
	}

	/** The training run the last launch switched to: it shows [screens], then its JVM writes the cache at exit unless [killed]. */
	private fun train(vararg screens: TrainingScreen, killed: Boolean = false) {
		startTraining(*screens)
		if (!killed) checkNotNull(output).writeText(screens.joinToString())
		releaseAotTrainingLock()
	}

	private class Exited(val status: Int) : RuntimeException()
	private class Replaced : RuntimeException()

	/** A training run that has shown [screens] and is still running; [switchToMain] stands in for leaving it. */
	private fun startTraining(vararg screens: TrainingScreen, switchToMain: () -> String = { error("Left a training run") }) {
		val output = checkNotNull(output)
		val visits = File(output.path + ".visits")
		startAotTrainingIfDue(
			emptyArray(), { windowOpen }, dir, opt.launcher.path, opt.jar.path, trainingVisits = visits,
			dropHanded = dropHanded,
			switchToTraining = { _, _ -> error("A training run never switches to training") }, switchToMain = switchToMain,
			exit = { throw Exited(it) },
		)
		// Its window draws, as every window does.
		confirmAotCacheLaunch(dir)
		screens.forEach { recordTrainingVisit(it, visits) }
	}

	private val every = TrainingScreen.entries.toTypedArray()

	@Test
	fun `the first launch trains`() {
		assertTrue(launch())
		assertTrue(dir.isDirectory)
	}

	@Test
	fun `a launch handing off to a running window touches nothing`() {
		windowOpen = true
		assertFalse(launch())
		assertFalse(dir.exists())
	}

	@Test
	fun `a cache that visited every screen ends training`() {
		launch()
		train(*every)
		assertFalse(launch())
		assertEquals(every.joinToString(), cache.readText())
	}

	@Test
	fun `training stops after three runs that miss a screen`() {
		val switches = listOf(TrainingScreen.SceneEditor, TrainingScreen.Notes, TrainingScreen.Timeline, null).map { screen ->
			launch().also { if (screen != null) train(screen) }
		}
		assertEquals(listOf(true, true, true, false), switches)
	}

	@Test
	fun `the cache that visited the most screens is kept`() {
		launch()
		train(TrainingScreen.SceneEditor, TrainingScreen.Notes)
		launch()
		train(TrainingScreen.Timeline)
		launch()
		assertEquals("SceneEditor, Notes", cache.readText())
	}

	@Test
	fun `a later run that visits more replaces the cache`() {
		launch()
		train(TrainingScreen.Notes)
		launch()
		train(TrainingScreen.Notes, TrainingScreen.Timeline)
		launch()
		assertEquals("Notes, Timeline", cache.readText())
	}

	@Test
	fun `a training run that wrote no cache leaves the cache it had`() {
		launch()
		train(TrainingScreen.Notes)
		launch()
		train(*every, killed = true)
		launch()
		assertEquals("Notes", cache.readText())
	}

	/** A cache that visited every screen, read by one launch that drew its first frame. */
	private fun trainedCache() {
		launch()
		train(*every)
		launch()
	}

	/** Stands in for Windows refusing to delete or replace a cache a running JVM has mapped. */
	private fun mapCache() {
		cache.delete()
		File(cache, "mapped").apply { parentFile.mkdirs(); writeText("") }
	}

	@Test
	fun `a launch that drew its first frame keeps the cache`() {
		trainedCache()
		launch()
		assertTrue(cache.exists())
	}

	@Test
	fun `a cache whose last launch never drew a frame is dropped for good`() {
		trainedCache()
		launch(drawn = false)
		assertFalse(launch())
		assertFalse(cache.exists())
		assertFalse(launch())
	}

	@Test
	fun `a launch still starting is no sign of a broken cache`() {
		trainedCache()
		launch(drawn = false)
		markerOwnerRunning = true
		launch()
		assertTrue(cache.exists())
	}

	@Test
	fun `a launch keeps the marker of another launch still starting`() {
		trainedCache()
		val other = ProcessHandle.current().pid() + 1
		File(dir, "launch.unconfirmed").writeText(other.toString())
		markerOwnerRunning = true
		launch(drawn = false)
		assertEquals(other.toString(), File(dir, "launch.unconfirmed").readText())
	}

	@Test
	fun `only the launch that loaded the cache confirms it`() {
		trainedCache()
		launch(drawn = false)
		confirmAotCacheLaunch(dir, pid = ProcessHandle.current().pid() + 1)
		assertFalse(launch())
		assertFalse(cache.exists())
	}

	@Test
	fun `the off switch drops the cache for good`() {
		trainedCache()
		disabled = true
		assertFalse(launch())
		assertFalse(cache.exists())
		disabled = false
		assertFalse(launch())
	}

	@Test
	fun `a cache that cannot be deleted is handed to the training launcher to drop`() {
		trainedCache()
		launch(drawn = false)
		mapCache()
		launch()
		assertEquals(trained, dropOutput)
		assertTrue(dropPending.exists())
	}

	@Test
	fun `a launch handed back by a training run that could not drop the cache does not hand it off again`() {
		trainedCache()
		dropPending.writeText("")
		mapCache()
		dropHanded = true
		assertFalse(launch())
		assertEquals(null, dropOutput)
		assertTrue(dropPending.exists())
	}

	@Test
	fun `the training launcher drops a cache it was handed and goes on as an ordinary launch`() {
		trainedCache()
		dropPending.writeText("")
		output = trained
		assertFailsWith<Replaced> { startTraining(switchToMain = { throw Replaced() }) }
		assertFalse(cache.exists())
		assertFalse(dropPending.exists())
	}

	@Test
	fun `the first training run writes the cache the next launch reads`() {
		launch()
		assertEquals(cache, output)
	}

	@Test
	fun `a training run while a cache exists writes beside it`() {
		launch()
		train(TrainingScreen.Notes)
		launch()
		assertEquals(trained, output)
	}

	@Test
	fun `a launch clears what a killed training run left`() {
		launch()
		train(TrainingScreen.Notes, killed = true)
		File(dir, "hammer.aot.config").writeText("recorded")
		launch()
		assertFalse(File(dir, "hammer.aot.config").exists())
	}

	@Test
	fun `a training run records each screen once`() {
		launch()
		train(TrainingScreen.Notes, TrainingScreen.Notes, TrainingScreen.Timeline)
		assertEquals(listOf("Notes", "Timeline"), File(dir, "hammer.aot.visits").readLines())
	}

	@Test
	fun `a cache the JVM could not load is dropped and trained again`() {
		launch()
		train(*every)
		launch()
		rejected = true
		assertTrue(launch())
		assertEquals(cache, output)
		assertFalse(cache.exists())
	}

	@Test
	fun `a better cache that could not replace the old one gets a training run after the tries run out`() {
		repeat(2) {
			launch()
			train(TrainingScreen.Notes)
		}
		launch()
		train(*every)
		mapCache()
		assertTrue(launch())
		assertEquals(trained, output)
		// Its training run draws, as every run does.
		confirmAotCacheLaunch(dir)
		assertFalse(launch())
	}

	@Test
	fun `a launch leaves the cache alone while a training run may still be writing it`() {
		launch()
		train(TrainingScreen.Notes)
		launch()
		startTraining(*every)
		trained.writeText("half written")
		assertFalse(launch())
		assertEquals("Notes", cache.readText())
		assertTrue(trained.exists())
	}

	@Test
	fun `a training run that cannot own the cache goes on as an ordinary launch`() {
		launch()
		startTraining(TrainingScreen.Notes)
		// A launcher switch that works never returns: this process becomes the main launcher's.
		assertFailsWith<Replaced> { startTraining(switchToMain = { throw Replaced() }) }
		assertEquals(listOf("Notes"), File(dir, "hammer.aot.visits").readLines())
	}

	@Test
	fun `a training run that finds a window open goes on as an ordinary launch`() {
		launch()
		windowOpen = true
		assertFailsWith<Replaced> { startTraining(switchToMain = { throw Replaced() }) }
	}

	@Test
	fun `a training run that can neither own the cache nor leave it exits without writing one`() {
		launch()
		startTraining(TrainingScreen.Notes)
		val exited = assertFailsWith<Exited> { startTraining(switchToMain = { "exec failed" }) }
		assertEquals(1, exited.status)
		assertEquals(listOf("Notes"), File(dir, "hammer.aot.visits").readLines())
	}

	@Test
	fun `a training run sent to drop the cache leaves even when another launch dropped it first`() {
		trainedCache()
		dropHanded = true
		output = trained
		assertFailsWith<Replaced> { startTraining(switchToMain = { throw Replaced() }) }
		assertFalse(cache.exists())
	}

	@Test
	fun `a launch keeps another version's folder while its training run writes`() {
		val old = File(aot, "3.12.0").apply { mkdirs() }
		FileChannel.open(File(old, "training.lock").toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
			channel.lock()
			launch()
			assertTrue(old.exists())
		}
		launch()
		assertFalse(old.exists())
	}

	@Test
	fun `a launch that cannot count a training run does not start one`() {
		// A directory with something in it, which no launch can write over or delete.
		File(dir, "hammer.aot.info/x").apply { parentFile.mkdirs(); writeText("") }
		assertFalse(launch())
	}

	@Test
	fun `changed jars start training over`() {
		repeat(3) {
			launch()
			train(TrainingScreen.Notes)
		}
		opt.jar.writeText("other classes")
		// As the JVM does with a cache of other jars.
		rejected = true
		assertTrue(launch())
		assertFalse(cache.exists())
	}

	@Test
	fun `a launch that cannot write the cache directory does not train`() {
		aot.mkdirs()
		aot.setWritable(false)
		// Root, and Windows for directories, write regardless.
		assumeFalse(Files.isWritable(aot.toPath()))
		assertFalse(launch())
	}

	@Test
	fun `a moved install keeps its cache`() {
		launch()
		train(*every)
		launch()
		val moved = Install("moved")
		moved.jar.setLastModified(opt.jar.lastModified())
		opt.launcher.parentFile.parentFile.deleteRecursively()
		assertFalse(launch(moved))
		assertTrue(cache.exists())
	}

	@Test
	fun `another install of the version leaves the cache alone`() {
		launch()
		train(*every)
		launch()
		val other = Install("other")
		other.jar.writeText("other classes")
		assertFalse(launch(other))
		assertTrue(cache.exists())
	}

	@Test
	fun `a launch drops its own install's other versions`() {
		launch(dir = File(aot, "3.12.0"))
		File(aot, "3.12.0/hammer.aot").writeText("old")
		File(aot, "3.11.0").mkdirs()
		launch()
		assertEquals(listOf("4.0.0"), aot.list()?.toList())
	}

	@Test
	fun `a launch keeps another install's version`() {
		launch(Install("beta"), dir = File(aot, "4.1.0"))
		launch()
		assertEquals(setOf("4.0.0", "4.1.0"), aot.list()?.toSet())
	}

	@Test
	fun `a launch drops the version of an install that is gone`() {
		val beta = Install("beta")
		launch(beta, dir = File(aot, "4.1.0"))
		beta.launcher.delete()
		launch()
		assertEquals(listOf("4.0.0"), aot.list()?.toList())
	}

	@Test
	fun `the training launcher names its main launcher's install`() {
		val bin = File(root, "opt/bin")
		assertEquals(File(bin, "hammer").path, installOf(File(bin, "hammer-train").path, appImage = null))
		assertEquals(File(bin, "hammer.exe").path, installOf(File(bin, "hammer-train.exe").path, appImage = null))
		assertEquals("/apps/Hammer.AppImage", installOf(File(bin, "hammer-train").path, appImage = "/apps/Hammer.AppImage"))
	}
}
