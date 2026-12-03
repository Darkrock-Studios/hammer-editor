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
internal const val MAX_TRAINING_RUNS = 3

/** A training run retries a promotion while the launch that started it, which may map the cache, exits. */
private const val PROMOTION_ATTEMPTS = 10
private const val PROMOTION_RETRY_MS = 200L
private const val EXIT_STARTED_BY_HAND = 2
private const val EXIT_LEAVING_TRAINING_FAILED = 1

/** The screens a training run should show, so the cache covers them. */
internal enum class TrainingScreen { SceneEditor, Notes, Encyclopedia, Timeline }

internal fun isAotTrainingRun(): Boolean = System.getProperty(TRAINING_PROPERTY) == "true"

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
 * Call before this launch claims the config directory. A launch that will hand its arguments to a
 * running window, as [windowOpen] tells, touches nothing. Returns only when this run goes on as it is.
 * A training run that hands off must leave through [exitWithoutAotCache].
 */
internal fun startAotTrainingIfDue(
	args: Array<String>,
	windowOpen: () -> Boolean,
	dir: File? = System.getProperty(CACHE_DIR_PROPERTY)?.let(::File),
	install: String = installOf(System.getProperty("jpackage.app-path"), System.getenv("APPIMAGE")),
	classPath: String = System.getProperty("java.class.path").orEmpty(),
	trainingVisits: File? = trainingVisits(),
	cacheRejected: () -> Boolean = ::cacheRejectedByJvm,
	switchToTraining: (output: File) -> String = { switchToLauncher(args, TRAINING_LAUNCHER, mapOf(OUTPUT_ENV to it.path)) },
	switchToMain: () -> String = { switchToLauncher(args, MAIN_LAUNCHER, emptyMap()) },
	exit: (status: Int) -> Nothing = ::exitWithoutAotCache,
) {
	if (dir == null || windowOpen()) return
	dir.mkdirs()
	if (!Files.isWritable(dir.toPath())) return
	val held: FileLock? = if (trainingVisits != null) {
		val lock = runCatching { lockTraining(dir) }.getOrNull()
		if (lock == null) {
			// Another training run owns the cache, so this launch goes on as an ordinary one, which writes none.
			System.err.println("Hammer could not leave its AOT cache training run: ${switchToMain()}")
			exit(EXIT_LEAVING_TRAINING_FAILED)
		}
		trainingLock = lock
		null
	} else {
		// Held while this launch works on the folder. A training run whose window has closed can still be
		// writing its cache; a lock that cannot be taken at all stops nothing.
		runCatching { lockTraining(dir) ?: return }.getOrNull()
	}
	try {
		maintainCache(dir, install, classPath, trainingVisits, cacheRejected) { output ->
			held?.channel()?.close()
			switchToTraining(output)
		}
	} finally {
		held?.channel()?.close()
	}
}

/** The rest of [startAotTrainingIfDue], once this launch may work on [dir]. */
private fun maintainCache(
	dir: File,
	install: String,
	classPath: String,
	trainingVisits: File?,
	cacheRejected: () -> Boolean,
	switchToTraining: (output: File) -> String,
) {
	dir.parentFile?.listFiles()
		?.filter { it != dir && readInfo(it)?.isFrom(install) != false && !trainingRunLive(it) }
		?.forEach { it.deleteRecursively() }

	val info = readInfo(dir)
	if (info != null && !info.isFrom(install)) return
	val cache = File(dir, CACHE)
	// The JVM checks the jars' sizes and times itself before it loads a cache.
	val loaded = trainingVisits == null && cache.exists() && !cacheRejected()
	val fingerprint = info?.fingerprint?.takeIf { loaded } ?: fingerprint(classPath)
	val tries = if (info?.fingerprint == fingerprint) info.tries else {
		// A cache of other jars is one the JVM ignores. Windows cannot delete one this run has mapped.
		dir.listFiles()?.filter { it.name != TRAINING_LOCK }?.forEach { it.delete() }
		0
	}
	writeInfo(dir, info, CacheInfo(install, fingerprint, tries))

	if (trainingVisits != null) {
		// A training run's JVM maps no cache, so it can replace one that a main launch on Windows could not.
		keepBetterCache(dir, PROMOTION_ATTEMPTS)
		trainingVisits.delete()
		return
	}
	if (cache.exists() && !loaded) {
		cache.delete()
		visitsOf(cache).delete()
	}
	// What a training run's JVM leaves when it is killed before writing its cache.
	File(dir, "$CACHE.config").delete()
	File(dir, "$TRAINED.config").delete()
	if (keepBetterCache(dir, attempts = 1)) {
		if (cache.exists() && visitedScreens(cache).size == TrainingScreen.entries.size) return
		if (tries >= MAX_TRAINING_RUNS) return
	} else if (tries > MAX_TRAINING_RUNS) {
		return
	}
	// A run that cannot count itself could repeat forever.
	if (!writeInfo(dir, null, CacheInfo(install, fingerprint, tries + 1))) return
	val output = if (cache.exists()) File(dir, TRAINED) else cache
	System.err.println("Hammer could not start its AOT cache training run: ${switchToTraining(output)}")
}

private var trainingLock: FileLock? = null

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
		val moved = (1..attempts).any { attempt ->
			if (attempt > 1) Thread.sleep(PROMOTION_RETRY_MS)
			runCatching { Files.move(trained.toPath(), cache.toPath(), StandardCopyOption.REPLACE_EXISTING) }.isSuccess
		}
		if (!moved) return false
		runCatching { Files.move(visitsOf(trained).toPath(), visitsOf(cache).toPath(), StandardCopyOption.REPLACE_EXISTING) }
	}
	trained.delete()
	visitsOf(trained).delete()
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
