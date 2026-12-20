package com.darkrockstudios.apps.hammer.plugins.wasmhost

import com.darkrockstudios.apps.hammer.common.data.secrets.SecretDatasource
import com.darkrockstudios.apps.hammer.common.util.DeviceLocaleResolver
import com.darkrockstudios.apps.hammer.common.getCacheDirectory
import com.darkrockstudios.apps.hammer.common.getConfigDirectory
import com.darkrockstudios.apps.hammer.operations.invalidInput
import com.darkrockstudios.apps.hammer.operations.notFound
import com.darkrockstudios.apps.hammer.operations.plugin.PluginInstaller
import com.darkrockstudios.apps.hammer.operations.plugin.PluginRegistry
import com.darkrockstudios.apps.hammer.operations.plugin.PluginSettingsDatasource
import com.darkrockstudios.apps.hammer.operations.plugin.PluginSummary
import io.github.aakira.napier.Napier
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.serialization.Serializable
import net.peanuuutz.tomlkt.Toml
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.module

/**
 * The runtime plugins installed under [directory]: packages in `packages/`, and whether each is
 * enabled and which operations the user granted it in [STATE_FILE]. Each plugin's cache is kept in
 * [cacheDirectory], and cleared when it is installed again or uninstalled. Once [activate]d, installs
 * and other changes apply to the plugin registry at once.
 */
class RuntimePlugins(
	private val fileSystem: FileSystem,
	private val directory: Path,
	private val cacheDirectory: Path,
	/** The UI's BCP 47 tag, which plugins' translations are chosen by and which their calls are told. */
	private val locale: String? = null,
	/** Where plugins' secret settings are kept; without one, commands see them empty. */
	private val secrets: SecretDatasource? = null,
	/** The app's whole heap, or what stands in for it; a plugin whose memory limit is larger is refused. */
	private val heapBytes: Long = hostHeapBytes,
) : PluginInstaller {
	private val packages = directory / PACKAGES_DIRECTORY
	private val stateFile = directory / STATE_FILE
	private val loadingMark = directory / LOADING_MARK

	private var registry: PluginRegistry? = null

	// Changes take turns, so each reads the state and the registry the last one left.
	private val changes = reentrantLock()

	// Whether each plugin load is marked on disk, as a guarded activate asks.
	private var guarded = false

	/** The enabled, readable plugins. Never throws an Exception: a plugin that cannot load is logged and skipped. */
	fun load(): List<WasmPlugin> = changes.withLock { readState().plugins.mapNotNull { (id, state) -> load(id, state) } }

	/**
	 * Adds the enabled plugins to [registry], and from now on applies every change to it. Never throws an
	 * Exception: a plugin that cannot load, or that the registry refuses, such as one adding a command
	 * another has, is logged and skipped.
	 *
	 * With [crashGuard], this and every later change marks on disk which plugin it is loading, so a
	 * process that dies loading one, as on an Error, leaves its id behind. The next guarded activation
	 * then turns that plugin off, noting why in [InstalledPlugin.turnedOffAfterCrash], and loads the rest.
	 * Pass false where another process may be loading at the same time, whose mark this would take for
	 * a crash.
	 */
	fun activate(registry: PluginRegistry, crashGuard: Boolean = true) = changes.withLock {
		this.registry = registry
		guarded = crashGuard
		val crashed = if (crashGuard) turnOffCrashed() else null
		readState().plugins.forEach { (id, state) ->
			if (id == crashed) return@forEach
			val plugin = load(id, state) ?: return@forEach
			try {
				registry.add(plugin)
			} catch (e: IllegalArgumentException) {
				Napier.e { "Runtime plugin '${plugin.id}' was not added: ${e.message}" }
			} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
				Napier.e(e) { "Runtime plugin '${plugin.id}' was not added" }
			}
		}
	}

	/** Turns off the plugin the loading mark names, if any is installed, and returns that id. */
	private fun turnOffCrashed(): String? {
		val id = try {
			if (!fileSystem.exists(loadingMark)) return null
			fileSystem.read(loadingMark) { readUtf8() }.trim()
		} catch (e: IOException) {
			Napier.e(e) { "Could not read the runtime plugins loading mark" }
			return null
		}
		val state = readState().plugins[id]
		if (state != null) {
			Napier.w { "Hammer closed while loading runtime plugin '$id', so it is turned off" }
			try {
				updateState { it + (id to state.copy(enabled = false, turnedOffAfterCrash = true)) }
			} catch (e: IOException) {
				// The mark stays, so the next launch tries again; this one still skips the plugin.
				Napier.e(e) { "Could not turn off runtime plugin '$id'" }
				return id
			}
		}
		setMark(null)
		return id
	}

	/** Records [id] as the plugin loading, or that none is, when null. */
	private fun setMark(id: String?) {
		try {
			if (id != null) fileSystem.write(loadingMark) { writeUtf8(id) } else fileSystem.delete(loadingMark, mustExist = false)
		} catch (e: IOException) {
			Napier.e(e) { "Could not update the runtime plugins loading mark" }
		}
	}

	private fun load(id: String, state: PluginState): WasmPlugin? {
		if (!state.enabled) return null
		// Cleared only on returning, so an Error leaves it behind.
		if (guarded) setMark(id)
		val plugin = try {
			val read = PluginPackage.read(fileSystem, packagePath(id)).localized(locale)
			if (read.manifest.id != id) throw PluginPackageException("Package id changed to '${read.manifest.id}'")
			heapRefusal(read.manifest)?.let { throw PluginPackageException(it) }
			read.toWasmPlugin(state.granted.toSet())
		} catch (e: PluginPackageException) {
			Napier.e { "Runtime plugin '$id' could not load: ${e.message}" }
			null
		} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
			// A malformed package can make the zip or TOML readers throw anything.
			Napier.e(e) { "Runtime plugin '$id' could not load" }
			null
		}
		if (guarded) setMark(null)
		return plugin
	}

	/** Everything installed, loadable or not, for Settings. */
	fun installed(): List<InstalledPlugin> = readState().plugins.map { (id, state) ->
		val plugin = readOrNull(id)
		InstalledPlugin(
			id = id,
			manifest = plugin?.localized(locale)?.manifest,
			enabled = state.enabled,
			granted = state.granted,
			size = fileSystem.metadataOrNull(packagePath(id))?.size,
			translations = plugin?.translations?.keys.orEmpty(),
			turnedOffAfterCrash = state.turnedOffAfterCrash,
			hostHeapMib = plugin?.manifest?.takeIf { heapRefusal(it) != null }?.let { heapBytes / MIB },
		)
	}

	private fun readOrNull(id: String): PluginPackage? = try {
		PluginPackage.read(fileSystem, packagePath(id))
	} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
		null
	}

	/** Reads and checks the package at [source] without installing it, for the permission prompt. */
	fun inspect(source: Path): PluginPackage = PluginPackage.read(fileSystem, source).localized(locale).also { plugin ->
		// Before instantiating, which could try to allocate the memory refused here.
		heapRefusal(plugin.manifest)?.let { throw PluginPackageException(it) }
		plugin.checkModule()
	}

	/**
	 * Why a plugin that may grow its memory past the app's whole heap cannot run here, or null when it fits. Such a
	 * plugin would fail partway through its first large call instead.
	 */
	private fun heapRefusal(manifest: PluginManifest): String? {
		val heapMib = heapBytes / MIB
		val needed = manifest.limits.memory
		return if (needed > heapMib) {
			"'${manifest.name}' needs up to $needed MB of memory, more than this device gives Hammer ($heapMib MB)"
		} else {
			null
		}
	}

	/**
	 * Installs, or replaces, the package at [source], enabled and granted every operation its manifest
	 * requests: the caller has shown them to the user. Pass the result of [inspect] as [inspected] to
	 * skip checking the package again. Refused, installing nothing, when the registry would refuse it.
	 */
	fun install(source: Path, inspected: PluginPackage = inspect(source)): PluginPackage = changes.withLock {
		val plugin = inspected
		val id = plugin.manifest.id
		val granted = plugin.manifest.permissions.operations
		registry?.let { live -> refused { live.validate(plugin.toWasmPlugin(granted.toSet())) } }
		// With no package here, any secrets were left by a deleted Hammer, as iOS's Keychain outlives the app. The
		// package tells, not the state, which reads as empty when it cannot be read.
		if (!fileSystem.exists(packagePath(id))) settingsDatasource().removeSecrets(id)

		fileSystem.createDirectories(packages)
		val staging = packages / "$id.$STAGING_EXTENSION"
		fileSystem.copy(source, staging)
		fileSystem.atomicMove(staging, packagePath(id))
		// A new version may keep different values under the same keys.
		cache(id).clear()
		val state = PluginState(enabled = true, granted = granted)
		updateState { it + (id to state) }
		registry?.let { live -> apply(live, id, state) }
		plugin
	}

	override fun summaries(): List<PluginSummary> = installed().map { it.summary() }

	override fun installFrom(path: String): PluginSummary {
		val source = path.toPath()
		if (!fileSystem.exists(source)) notFound("No file at $path")
		val plugin = try {
			install(source)
		} catch (e: PluginPackageException) {
			invalidInput(e.message.orEmpty())
		}
		return installed().first { it.id == plugin.manifest.id }.summary()
	}

	override fun remove(id: String): Boolean {
		if (id !in readState().plugins) return false
		uninstall(id)
		return true
	}

	private fun InstalledPlugin.summary() = PluginSummary(
		id = id,
		name = manifest?.name,
		version = manifest?.version,
		description = manifest?.description,
		enabled = enabled,
		operations = granted,
		http = manifest?.permissions?.http.orEmpty(),
		userHostSetting = manifest?.permissions?.userHosts?.setting,
		hammerServer = manifest?.permissions?.hammerServer.orEmpty(),
	)

	/** Throws [PluginPackageException], leaving the plugin disabled, when the registry refuses it. */
	fun setEnabled(id: String, enabled: Boolean): Unit = changes.withLock {
		val state = readState().plugins[id]?.copy(enabled = enabled, turnedOffAfterCrash = false) ?: return
		val live = registry
		if (enabled && live != null) {
			load(id, state)?.let { plugin -> refused { live.validate(plugin) } }
		}
		// After the guarded load, so a package that kills the process reading it is marked.
		if (enabled) readOrNull(id)?.manifest?.let(::heapRefusal)?.let { throw PluginPackageException(it) }
		updateState { it + (id to state) }
		live?.let { apply(it, id, state) }
	}

	/**
	 * Removes the package, its record, its cache, and its secrets. Its settings file stays, in case it is
	 * installed again.
	 */
	fun uninstall(id: String) = changes.withLock {
		// First, so when they cannot be removed the plugin stays listed, to uninstall again.
		settingsDatasource().removeSecrets(id)
		registry?.remove(id)
		updateState { it - id }
		fileSystem.delete(packagePath(id), mustExist = false)
		cache(id).clear()
	}

	/** Brings [live] in line with [id]'s [state]: its plugin added, replacing any before, or removed. */
	private fun apply(live: PluginRegistry, id: String, state: PluginState) {
		val plugin = load(id, state)
		if (plugin == null) live.remove(id) else refused { live.add(plugin) }
	}

	private inline fun refused(block: () -> Unit) {
		try {
			block()
		} catch (e: IllegalArgumentException) {
			throw PluginPackageException(e.message.orEmpty())
		}
	}

	private fun PluginPackage.toWasmPlugin(granted: Set<String>) = WasmPlugin(
		manifest = manifest,
		loadModule = ::readModule,
		declaredSettings = settings,
		granted = granted,
		savedSettings = { settingsDatasource().loadDeclared(manifest.id, settings) },
		cache = cache(manifest.id),
		readResource = ::readResource,
		locale = locale,
	)

	private fun cache(id: String) = PluginCache(fileSystem, cacheDirectory / id)

	private fun settingsDatasource() = PluginSettingsDatasource(fileSystem, toml, directory, secrets)

	private fun packagePath(id: String): Path = packages / "$id.${PluginPackage.EXTENSION}"

	/**
	 * The state, or none when it cannot be read. A file that fails to parse is moved aside to
	 * `_runtime-plugins.toml.unreadable[-<n>]` first, so the next change cannot write over its records.
	 */
	private fun readState(): StateFile = changes.withLock {
		try {
			if (!fileSystem.exists(stateFile)) return@withLock StateFile()
			val text = fileSystem.read(stateFile) { readUtf8() }
			requireShallowToml(text)
			toml.decodeFromString(StateFile.serializer(), text)
		} catch (e: IOException) {
			Napier.e(e) { "Could not read runtime plugin state" }
			StateFile()
		} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
			setAside(e)
			StateFile()
		}
	}

	private fun setAside(e: Exception) {
		try {
			val aside = generateSequence(1) { it + 1 }
				.map { n -> directory / (if (n == 1) "$STATE_FILE.$UNREADABLE" else "$STATE_FILE.$UNREADABLE-$n") }
				.first { !fileSystem.exists(it) }
			fileSystem.atomicMove(stateFile, aside)
			Napier.e(e) { "Could not read runtime plugin state; it is kept at $aside" }
		} catch (moveFailed: IOException) {
			Napier.e(e) { "Could not read runtime plugin state, nor move it aside: ${moveFailed.message}" }
		}
	}

	private fun updateState(transform: (Map<String, PluginState>) -> Map<String, PluginState>) {
		val updated = StateFile(transform(readState().plugins))
		fileSystem.createDirectories(directory)
		val staging = directory / "$STATE_FILE.tmp"
		fileSystem.write(staging) { writeUtf8(toml.encodeToString(StateFile.serializer(), updated)) }
		fileSystem.atomicMove(staging, stateFile)
	}

	@Serializable
	private class StateFile(val plugins: Map<String, PluginState> = emptyMap())

	@Serializable
	private data class PluginState(
		val enabled: Boolean,
		val granted: List<String> = emptyList(),
		val turnedOffAfterCrash: Boolean = false,
	)

	companion object {
		const val PACKAGES_DIRECTORY = "packages"

		// Plugin ids cannot start with an underscore, so no plugin's settings file can collide with this.
		const val STATE_FILE = "_runtime-plugins.toml"

		/** Holds the id of the plugin a guarded instance is loading, while it loads it. */
		private const val LOADING_MARK = "_runtime-plugins.loading"
		private const val UNREADABLE = "unreadable"
		private const val STAGING_EXTENSION = "partial"
		private const val MIB = 1024L * 1024
		private val toml = Toml { ignoreUnknownKeys = true }

		/** The app's runtime plugins, kept beside plugin settings files in the config directory. */
		fun inConfigDirectory(fileSystem: FileSystem, secrets: SecretDatasource?) = RuntimePlugins(
			fileSystem = fileSystem,
			directory = getConfigDirectory().toPath() / PluginSettingsDatasource.PLUGINS_DIRECTORY,
			cacheDirectory = getCacheDirectory().toPath() / PluginSettingsDatasource.PLUGINS_DIRECTORY,
			locale = DeviceLocaleResolver().getCurrentLocale().toLanguageTag().ifBlank { null },
			secrets = secrets,
		)
	}

	/** Makes these plugins available to Settings. */
	fun koinModule(): Module = module { single { this@RuntimePlugins } bind PluginInstaller::class }
}

/** [manifest] is null when the installed package can no longer be read. */
class InstalledPlugin(
	val id: String,
	val manifest: PluginManifest?,
	val enabled: Boolean,
	val granted: List<String>,
	/** The package's bytes, or null when it cannot be found. */
	val size: Long? = null,
	/** The language tags of the package's translations, as named in it. */
	val translations: Set<String> = emptySet(),
	/** Whether a guarded activation turned it off, since Hammer closed while loading it. */
	val turnedOffAfterCrash: Boolean = false,
	/** The app's whole heap, in MiB, when it is smaller than the plugin's memory limit, which keeps it from loading. */
	val hostHeapMib: Long? = null,
)
