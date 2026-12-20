package com.darkrockstudios.apps.hammer.desktop

import com.darkrockstudios.apps.hammer.common.HostOs
import com.darkrockstudios.apps.hammer.common.hostOs
import okio.ByteString.Companion.encodeUtf8
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlin.system.exitProcess

/** Set by packaged builds to the directory of this version's AOT cache. */
private const val CACHE_DIR_PROPERTY = "hammer.aot.dir"

/** Set only by the training launcher's .cfg. */
private const val TRAINING_PROPERTY = "hammer.aot.training"
internal const val TRAINING_LAUNCHER = "hammer-train"
private const val MAIN_LAUNCHER = "hammer"

/** The cache the main launcher reads. Each cache has a `.visits` file beside it, naming the screens its run showed. */
private const val CACHE = "hammer.aot"

/** What a training run's JVM writes at exit when a cache exists. */
private const val TRAINED = "training.aot"

/** Where a training run's JVM writes its cache; the training launcher's .cfg reads it. */
private const val OUTPUT_ENV = "HAMMER_AOT_OUTPUT"

/** The install the cache belongs to, a fingerprint of its jars, and the training runs started for them. */
private const val INFO = "hammer.aot.info"

/** Held by a training run until its process ends, which is after its JVM has written the cache. */
private const val TRAINING_LOCK = "training.lock"

/** Holds the process ID of a launch that loaded the cache, and is deleted once that launch draws a frame. */
private const val UNCONFIRMED = "launch.unconfirmed"

/** A cache to drop that a launch could not delete, as its JVM had it mapped. */
private const val DROP = "drop.pending"

/** Set on a launch handed to the training launcher to drop the cache, which hands it back, so it does so once. */
private const val DROP_HANDED_ENV = "HAMMER_AOT_DROP_HANDED"
internal const val MAX_TRAINING_RUNS = 3

/** Stored as the runs started for jars whose cache was dropped, so they train no more. */
private const val NO_MORE_TRAINING = Int.MAX_VALUE

/** A training run retries a promotion while the launch that started it, which may map the cache, exits. */
private const val PROMOTION_ATTEMPTS = 10
private const val PROMOTION_RETRY_MS = 200L
private const val EXIT_STARTED_BY_HAND = 2
private const val EXIT_LEAVING_TRAINING_FAILED = 1

/** The screens a training run should show, so the cache covers them. */
internal enum class TrainingScreen { SceneEditor, Notes, Encyclopedia, Timeline }

internal fun isAotTrainingRun(): Boolean = System.getProperty(TRAINING_PROPERTY) == "true"

private fun cacheDir(): File? = System.getProperty(CACHE_DIR_PROPERTY)?.let(::File)

/**
 * The off switch: `-XX:AOTMode=off` in `_JAVA_OPTIONS` or `JAVA_TOOL_OPTIONS`. Only a JVM option takes
 * effect before the JVM loads the cache, which a cache that crashes it needs.
 */
private fun aotDisabledByUser(): Boolean =
	listOf("_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS").any { System.getenv(it)?.contains("-XX:AOTMode=off") == true }

/** Where this training run notes the screens it shows, beside the cache its JVM writes; null in any other run. */
private fun trainingVisits(): File? = System.getenv(OUTPUT_ENV)?.takeIf { isAotTrainingRun() }?.let { visitsOf(File(it)) }

private fun visitsOf(cache: File): File = cache.resolveSibling("${cache.name}.visits")

/**
 * The install a [launcher] belongs to, named by its main launcher. The AppImage mounts somewhere new
 * each launch, so its own file, [appImage], names the install instead.
 */
internal fun installOf(launcher: String?, appImage: String?): String {
	if (appImage != null) return appImage
	val file = File(launcher ?: return "")
	if (file.nameWithoutExtension != TRAINING_LAUNCHER) return file.path
	return file.resolveSibling(file.name.replaceFirst(TRAINING_LAUNCHER, MAIN_LAUNCHER)).path
}

/**
 * Packaged builds start through a launcher whose JVM reads the AOT cache, or runs without it when it is
 * missing or stale. The JVM cannot read one and write one in the same run, so a launch that should
 * train a cache switches to the training launcher, whose JVM writes one at exit: [CACHE] itself when
 * there is none, so the next launch reads it, or else [TRAINED]. Training repeats until a run visits
 * every [TrainingScreen], up to [MAX_TRAINING_RUNS] runs per set of jars, keeping whichever cache
 * visited the most. A cache the JVM could not load, such as one cut short at exit, is dropped. One run
 * past the limit may still be spent on a better cache that this launch could not swap in.
 *
 * A launch that loaded the cache and never drew a frame, as when the cache crashes the JVM, has the
 * cache dropped, as does [disabledByUser]; either way these jars train no more.
 *
 * Call before this launch claims the config directory. A launch that will hand its arguments to a
 * running window, as [windowOpen] tells, touches nothing. Returns only when this run goes on as it is.
 */
internal fun startAotTrainingIfDue(
	args: Array<String>,
	windowOpen: () -> Boolean,
	dir: File? = cacheDir(),
	install: String = installOf(System.getProperty("jpackage.app-path"), System.getenv("APPIMAGE")),
	classPath: String = System.getProperty("java.class.path").orEmpty(),
	trainingVisits: File? = trainingVisits(),
	cacheRejected: () -> Boolean = ::cacheRejectedByJvm,
	pid: Long = ProcessHandle.current().pid(),
	running: (pid: Long) -> Boolean = { ProcessHandle.of(it).map(ProcessHandle::isAlive).orElse(false) },
	disabledByUser: Boolean = aotDisabledByUser(),
	dropHanded: Boolean = System.getenv(DROP_HANDED_ENV) != null,
	switchToTraining: (output: File, dropping: Boolean) -> String = { output, dropping ->
		val env = mapOf(OUTPUT_ENV to output.path) + if (dropping) mapOf(DROP_HANDED_ENV to "1") else emptyMap()
		switchToLauncher(args, TRAINING_LAUNCHER, env)
	},
	switchToMain: () -> String = { switchToLauncher(args, MAIN_LAUNCHER, emptyMap()) },
	exit: (status: Int) -> Nothing = ::exitWithoutAotCache,
) {
	if (dir == null) return
	// A training run that does not own the cache goes on as an ordinary launch, which writes none.
	fun leaveTraining(): Nothing {
		System.err.println("Hammer could not leave its AOT cache training run: ${switchToMain()}")
		exit(EXIT_LEAVING_TRAINING_FAILED)
	}
	if (windowOpen()) {
		if (trainingVisits != null) leaveTraining()
		return
	}
	dir.mkdirs()
	if (!Files.isWritable(dir.toPath())) return
	val held: FileLock? = if (trainingVisits != null) {
		trainingLock = runCatching { lockTraining(dir) }.getOrNull() ?: leaveTraining()
		val drop = File(dir, DROP)
		if (dropHanded || drop.exists()) {
			// Sent here only to delete a cache, which the launch before had mapped and may still while it exits;
			// another launch may have deleted it since.
			if (retrying(PROMOTION_ATTEMPTS) { dropCaches(dir) }) drop.delete()
			leaveTraining()
		}
		null
	} else {
		// Held while this launch works on the folder. A training run whose window has closed can still be
		// writing its cache; a lock that cannot be taken at all stops nothing.
		runCatching { lockTraining(dir) ?: return }.getOrNull()
	}
	val release = { held?.channel()?.close() }
	try {
		val goesOnWithCache =
			maintainCache(dir, install, classPath, trainingVisits, cacheRejected, running, disabledByUser, dropHanded) { output, dropping ->
				release()
				switchToTraining(output, dropping)
			}
		val unconfirmed = File(dir, UNCONFIRMED)
		// Another launch still starting keeps its own; it, or the one it hands off to, confirms the cache.
		if (goesOnWithCache && unconfirmed.markerPid()?.let(running) != true) {
			runCatching {
				// Whole or not at all, so a launch reading it never takes a half-written one for a crash.
				val written = File(dir, "$UNCONFIRMED.$pid").apply { writeText(pid.toString()) }
				Files.move(written.toPath(), unconfirmed.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
			}.onFailure { System.err.println("Hammer could not note its AOT cache launch: $it") }
		}
	} finally {
		release()
	}
}

/**
 * The rest of [startAotTrainingIfDue], once this launch may work on [dir]. True when this launch goes on
 * with the cache its JVM loaded; a switch to another launcher that works does not return.
 */
private fun maintainCache(
	dir: File,
	install: String,
	classPath: String,
	trainingVisits: File?,
	cacheRejected: () -> Boolean,
	running: (pid: Long) -> Boolean,
	disabledByUser: Boolean,
	dropHanded: Boolean,
	switchToTraining: (output: File, dropping: Boolean) -> String,
): Boolean {
	dir.parentFile?.listFiles()
		?.filter { it != dir && readInfo(it)?.isFrom(install) != false && !trainingRunLive(it) }
		?.forEach { it.deleteRecursively() }

	val info = readInfo(dir)
	if (info != null && !info.isFrom(install)) return false
	val cache = File(dir, CACHE)
	// The JVM checks the jars' sizes and times itself before it loads a cache.
	val loaded = trainingVisits == null && cache.exists() && !cacheRejected()
	val fingerprint = info?.fingerprint?.takeIf { loaded } ?: fingerprint(classPath)
	val tries = if (info?.fingerprint == fingerprint) info.tries else {
		// A cache of other jars is one the JVM ignores. Windows cannot delete one this run has mapped.
		dir.listFiles()?.filter { it.name != TRAINING_LOCK }?.forEach { it.delete() }
		0
	}
	val current = CacheInfo(install, fingerprint, tries)
	writeInfo(dir, info, current)

	if (trainingVisits != null) {
		// A training run's JVM maps no cache, so it can replace one that a main launch on Windows could not.
		keepBetterCache(dir, PROMOTION_ATTEMPTS)
		trainingVisits.delete()
		return false
	}
	val unconfirmed = File(dir, UNCONFIRMED)
	val drop = File(dir, DROP)
	// Read once, as its launch can confirm and delete it at any moment. A launch still starting has not
	// drawn yet, and is no sign of a broken cache.
	val marker = runCatching { unconfirmed.readText() }.getOrNull()
	val crashed = loaded && marker != null && marker.trim().toLongOrNull()?.let(running) != true
	if (disabledByUser || drop.exists() || crashed) {
		unconfirmed.delete()
		writeInfo(dir, current, current.copy(tries = NO_MORE_TRAINING))
		if (dropCaches(dir)) {
			drop.delete()
		} else {
			// Windows cannot delete a cache this run has mapped; the training launcher's JVM maps none. When
			// it could not either, another process has it mapped, and a later launch tries again.
			runCatching { drop.createNewFile() }
			if (!dropHanded) System.err.println("Hammer could not hand its AOT cache to be dropped: ${switchToTraining(File(dir, TRAINED), true)}")
		}
		return false
	}
	if (cache.exists() && !loaded) deleteWithVisits(cache)
	// What a training run's JVM leaves when it is killed before writing its cache.
	File(dir, "$CACHE.config").delete()
	File(dir, "$TRAINED.config").delete()
	if (keepBetterCache(dir, attempts = 1)) {
		if (cache.exists() && visitedScreens(cache).size == TrainingScreen.entries.size) return loaded
		if (tries >= MAX_TRAINING_RUNS) return loaded
	} else if (tries > MAX_TRAINING_RUNS) {
		return loaded
	}
	// A run that cannot count itself could repeat forever.
	if (!writeInfo(dir, null, current.copy(tries = tries + 1))) return loaded
	val output = if (cache.exists()) File(dir, TRAINED) else cache
	System.err.println("Hammer could not start its AOT cache training run: ${switchToTraining(output, false)}")
	return loaded
}

private var trainingLock: FileLock? = null

/** Deletes the cache and any trained one waiting to replace it; false when the cache is still there. */
private fun dropCaches(dir: File): Boolean {
	val cache = File(dir, CACHE)
	deleteWithVisits(cache)
	deleteWithVisits(File(dir, TRAINED))
	return !cache.exists()
}

private fun deleteWithVisits(cache: File) {
	cache.delete()
	visitsOf(cache).delete()
}

/** Runs [action] up to [attempts] times, [PROMOTION_RETRY_MS] apart, until it returns true. */
private fun retrying(attempts: Int, action: () -> Boolean): Boolean =
	(1..attempts).any { attempt ->
		if (attempt > 1) Thread.sleep(PROMOTION_RETRY_MS)
		action()
	}

/**
 * Called once this launch has drawn its first frame, which shows the cache it loaded did not break it, or
 * when it hands its arguments to a running window, as it then draws none.
 */
internal fun confirmAotCacheLaunch(dir: File? = cacheDir(), pid: Long = ProcessHandle.current().pid()) {
	val unconfirmed = File(dir ?: return, UNCONFIRMED)
	if (unconfirmed.markerPid() == pid) unconfirmed.delete()
}

private fun File.markerPid(): Long? = runCatching { readText().trim().toLong() }.getOrNull()

/** Whether a training run holds [dir]'s lock; one whose window has closed can still be writing its cache. */
private fun trainingRunLive(dir: File): Boolean =
	runCatching { lockTraining(dir)?.also { it.channel().close() } == null }.getOrDefault(false)

/** An exclusive lock on [dir]'s training lock file; null while another run holds it. */
private fun lockTraining(dir: File): FileLock? {
	val channel = FileChannel.open(File(dir, TRAINING_LOCK).toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
	val lock = try {
		channel.tryLock()
	} catch (e: OverlappingFileLockException) {
		null
	}
	if (lock == null) channel.close()
	return lock
}

/** Ends this process's hold on the training lock, as its exit would; for tests, which never exit. */
internal fun releaseAotTrainingLock() {
	trainingLock?.channel()?.close()
	trainingLock = null
}

/** With an AOT cache configured, the JVM shares classes only when it could load it. */
private fun cacheRejectedByJvm(): Boolean = "sharing" !in System.getProperty("java.vm.info").orEmpty()

/** Notes that this training run showed [screen], in [file]; null outside a training run. */
@Synchronized
internal fun recordTrainingVisit(screen: TrainingScreen, file: File? = trainingVisits()) {
	if (file == null) return
	if (screen !in screensIn(file)) runCatching { file.appendText("${screen.name}\n") }
}

private fun visitedScreens(cache: File): Set<TrainingScreen> = screensIn(visitsOf(cache))

private fun screensIn(file: File): Set<TrainingScreen> =
	runCatching { file.readLines() }.getOrDefault(emptyList())
		.mapNotNull { line -> TrainingScreen.entries.find { it.name == line } }
		.toSet()

/**
 * Replaces the cache with the last training run's when that run visited more. False when that could not
 * be done: Windows cannot replace a cache a running JVM has mapped, such as this launch's own, or the
 * launch that started this training run, which may still be exiting.
 */
private fun keepBetterCache(dir: File, attempts: Int): Boolean {
	val trained = File(dir, TRAINED)
	val cache = File(dir, CACHE)
	if (trained.exists() && (!cache.exists() || visitedScreens(trained).size > visitedScreens(cache).size)) {
		val moved = retrying(attempts) {
			runCatching { Files.move(trained.toPath(), cache.toPath(), StandardCopyOption.REPLACE_EXISTING) }.isSuccess
		}
		if (!moved) return false
		runCatching { Files.move(visitsOf(trained).toPath(), visitsOf(cache).toPath(), StandardCopyOption.REPLACE_EXISTING) }
	}
	deleteWithVisits(trained)
	return true
}

/**
 * Ends this run without its JVM writing an AOT cache, which it would otherwise do at exit in a training
 * run, taking seconds: `_exit` skips the JVM's own exit.
 */
internal fun exitWithoutAotCache(status: Int): Nothing {
	System.out.flush()
	System.err.flush()
	libc._exit(status)
	error("_exit returned")
}

/**
 * Hammer starts the training launcher and tells its JVM where to write the cache. Started any other way,
 * that JVM would write it to a file named after the unexpanded variable, wherever it was started, and
 * has already made an empty `.config` file of that name.
 */
internal fun exitIfTrainingLauncherStartedByHand() {
	if (!isAotTrainingRun() || System.getenv(OUTPUT_ENV) != null) return
	File(System.getProperty("user.dir"), "\$$OUTPUT_ENV.config").takeIf { it.length() == 0L }?.delete()
	System.err.println("$TRAINING_LAUNCHER is started by Hammer itself. Run $MAIN_LAUNCHER instead.")
	exitWithoutAotCache(EXIT_STARTED_BY_HAND)
}

/**
 * Replaces or, on Windows, follows this process with the launcher [name] beside this one, with [env] set;
 * returns only on failure, with why.
 */
private fun switchToLauncher(args: Array<String>, name: String, env: Map<String, String>): String {
	val launcher = File(System.getProperty("jpackage.app-path") ?: return "not a packaged launch")
	val target = launcher.resolveSibling(name + if (hostOs == HostOs.Windows) ".exe" else "")
	if (!target.canExecute()) return "no $target"
	if (hostOs != HostOs.Windows) return execSelf(env, launcher = target.path)
	return try {
		ProcessBuilder(listOf(target.path) + args).inheritIO()
			.apply {
				environment().remove(JPACKAGE_LAUNCHER_ENV)
				environment().putAll(env)
			}
			.start()
		if (isAotTrainingRun()) exitWithoutAotCache(0) else exitProcess(0)
	} catch (e: IOException) {
		e.toString()
	}
}

private data class CacheInfo(val install: String, val fingerprint: String, val tries: Int) {
	/** True for this install, or for one that is gone, such as a moved or uninstalled copy. */
	fun isFrom(other: String): Boolean = install == other || install.isEmpty() || !File(install).exists()
}

private fun readInfo(dir: File): CacheInfo? =
	runCatching { File(dir, INFO).readLines() }.getOrNull()
		?.takeIf { it.size == 3 }
		?.let { (install, fingerprint, tries) -> tries.toIntOrNull()?.let { CacheInfo(install, fingerprint, it) } }

/** Writes [info] unless it is what the file already holds, [old]; false when it could not be written. */
private fun writeInfo(dir: File, old: CacheInfo?, info: CacheInfo): Boolean =
	info == old || runCatching { File(dir, INFO).writeText("${info.install}\n${info.fingerprint}\n${info.tries}") }.isSuccess

/**
 * The JVM rejects a cache when a jar's size or modification time differs, but accepts the same jars
 * at another path.
 */
private fun fingerprint(classPath: String): String =
	classPath.split(File.pathSeparator).filter { it.isNotEmpty() }
		.joinToString("") { entry -> File(entry).let { "${it.name} ${it.length()} ${it.lastModified()}\n" } }
		.encodeUtf8().sha256().hex()
