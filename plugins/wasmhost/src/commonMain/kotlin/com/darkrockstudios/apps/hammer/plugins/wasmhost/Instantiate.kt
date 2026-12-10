package com.darkrockstudios.apps.hammer.plugins.wasmhost

import io.github.charlietap.chasm.config.RuntimeConfig
import io.github.charlietap.chasm.embedding.shapes.Module
import io.github.charlietap.chasm.embedding.shapes.Store
import okio.Path

/** Compiles a module to the platform's own code. */
fun interface ModuleCompiler {
	/** Compiling fixes the module's [config], so the store comes with the module. */
	fun compile(wasm: ByteArray, config: RuntimeConfig): CompiledLoad
}

sealed interface CompiledLoad {
	class Loaded(val module: Module, val store: Store) : CompiledLoad

	/**
	 * The compiler could not compile or load the module, which should run interpreted. A module that breaks
	 * the host's limits is not [unexpected]: the interpreter refuses it too, and says why.
	 */
	class Refused(val reason: String, val unexpected: Boolean = true) : CompiledLoad
}

/**
 * chasm's compiler for this platform, or null where chasm only interprets. With a [cacheDirectory],
 * compiled code is kept there and reused by later loads of the same module.
 */
internal expect fun platformCompiler(cacheDirectory: Path? = null): ModuleCompiler?

/** Whether this is compiled code failing to load, which a call may find only when it first reaches that code. */
internal expect fun Throwable.isCodeLoadFailure(): Boolean
