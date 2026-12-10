package com.darkrockstudios.apps.hammer.plugins.wasmhost

import io.github.charlietap.chasm.compiled.store
import io.github.charlietap.chasm.config.RuntimeConfig
import io.github.charlietap.chasm.embedding.error.ModuleError
import io.github.charlietap.chasm.embedding.shapes.ChasmResult
import io.github.charlietap.chasm.embedding.shapes.Module
import kotlinx.coroutines.runBlocking
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** One of chasm's compilers, with the runtime-compiled loader for what it writes. */
internal interface CompilerBackend {
	/** A refusal, or null once [jar] holds the module. */
	suspend fun compileToJar(wasm: ByteArray, jar: Path, className: String, config: RuntimeConfig): Refusal?

	fun loadJar(jar: Path, className: String): ChasmResult<Module, ModuleError>

	suspend fun compileInMemory(wasm: ByteArray, className: String, config: RuntimeConfig): ChasmResult<Module, Refusal>
}

/** Why a module was not compiled; [limits] when it breaks the host's limits, which the interpreter also refuses. */
internal class Refusal(val reason: String, val limits: Boolean = false)

/**
 * Compiles with [backend], keeping each module's code in [cacheDirectory] under a name taken from its bytes and
 * settings, so a later load of the same module skips compiling.
 */
internal class CachingCompiler(
	private val backend: CompilerBackend,
	private val cacheDirectory: Path?,
) : ModuleCompiler {

	override fun compile(wasm: ByteArray, config: RuntimeConfig): CompiledLoad = try {
		val key = cacheKey(wasm, config)
		val className = "$CLASS_PACKAGE.M$key"
		when (val loaded = runBlocking { load(wasm, key, className, config) }) {
			is ChasmResult.Success -> CompiledLoad.Loaded(loaded.result, store(loaded.result))
			is ChasmResult.Error -> CompiledLoad.Refused(loaded.error.reason, unexpected = !loaded.error.limits)
		}
	} catch (e: OutOfMemoryError) {
		CompiledLoad.Refused(e.toString())
	} catch (e: LinkageError) {
		CompiledLoad.Refused(e.toString())
	}

	private suspend fun load(wasm: ByteArray, key: String, className: String, config: RuntimeConfig): ChasmResult<Module, Refusal> {
		val directory = cacheDirectory ?: return backend.compileInMemory(wasm, className, config)
		return try {
			loadCached(wasm, directory.resolve("$key.jar"), className, config)
		} catch (_: IOException) {
			backend.compileInMemory(wasm, className, config)
		}
	}

	private suspend fun loadCached(wasm: ByteArray, jar: Path, className: String, config: RuntimeConfig): ChasmResult<Module, Refusal> {
		val directory = jar.parent
		if (Files.exists(jar)) {
			when (val cached = backend.loadJar(jar, className)) {
				is ChasmResult.Success -> return cached
				// Left by another chasm version, or damaged: compiled afresh below.
				is ChasmResult.Error -> Files.deleteIfExists(jar)
			}
		}
		Files.createDirectories(directory)
		backend.compileToJar(wasm, jar, className, config)?.let { return ChasmResult.Error(it) }
		return when (val compiled = backend.loadJar(jar, className)) {
			is ChasmResult.Success -> compiled
			is ChasmResult.Error -> ChasmResult.Error(Refusal(compiled.error.toString()))
		}
	}

	private fun cacheKey(wasm: ByteArray, config: RuntimeConfig): String =
		"${wasm.toByteString().sha256().hex()}|$config|$CHASM_BUILD".encodeUtf8().sha256().hex().take(KEY_CHARS)

	private companion object {
		const val CLASS_PACKAGE = "com.darkrockstudios.apps.hammer.plugins.compiled"
		const val KEY_CHARS = 32

		/** Changes with the chasm version, whose compiled code another version may not load. */
		const val CHASM_BUILD = "3.0.0-20261208.182016-2"
	}
}

internal actual fun Throwable.isCodeLoadFailure(): Boolean = this is LinkageError
